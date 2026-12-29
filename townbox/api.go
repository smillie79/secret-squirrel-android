package main

import (
	"bytes"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha1"
	"crypto/sha256"
	"crypto/x509"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"time"
)

// The same requests, answers and limits as the main relay (server.py), so the app needs no
// second language. One extra request, "wait", lets a phone ring without Google.
const (
	profileDays    = 90
	keepFor        = 7 * 24 * time.Hour
	maxBody        = 16384
	maxPackage     = 8192
	maxEnvelope    = 12288
	maxInboxRows   = 100
	maxInboxBytes  = 120000
	maxPerMailbox  = 1000
	maxPerSender   = 100
	maxKeys        = 5
	maxPeople      = 5000
	clockSkew      = 300
	filePart       = 192 * 1024
	fileMaxParts   = 110
	fileBody       = 300 * 1024
	filesPerDay    = 300 << 20
	keyTakesPerDay = 4
	longestWait    = 50 * time.Second
)

var (
	handleRe = regexp.MustCompile(`\A#[a-z0-9]{4,32}\z`)
	hex64Re  = regexp.MustCompile(`\A[0-9a-f]{64}\z`)
	hex32Re  = regexp.MustCompile(`\A[0-9a-f]{32}\z`)
	nonceRe  = regexp.MustCompile(`\A[0-9a-f]{16,64}\z`)
	timeRe   = regexp.MustCompile(`\A[0-9]{1,12}\z`)
	avatarRe = regexp.MustCompile(`\Ass_[a-z]{2,12}\z`)
	pushRe   = regexp.MustCompile(`\A[A-Za-z0-9_:.-]{20,1000}[A-Za-z0-9_:.-]*\z`)
	reserved = map[string]bool{}
	errBad   = errors.New("invalid_request")
)

func init() {
	for _, name := range strings.Split("secret squirrel,admin,administrator,support,moderator,mod,system,official,staff,help,helpdesk,security,safety,trust,verified,service,white rabbit,whiterabbit", ",") {
		reserved[name] = true
	}
}

type Box struct {
	store   *Store
	files   *Files
	maxMail int

	// pin is this box's key fingerprint. Phones sign it into every request, so a request made
	// to this box is no good to any other box or to the main relay.
	pin    string
	opened time.Time

	turnURLs   []string
	turnSecret string

	mu     sync.Mutex
	nonces map[string]int64
	rates  map[string]*rate
	daily  map[string]*rate
}

type rate struct {
	since int64
	n     int64
}

type answer map[string]any

func newBox(store *Store, files *Files, pin string) *Box {
	return &Box{pin: pin, opened: time.Now(), store: store, files: files, maxMail: 32 << 20, nonces: map[string]int64{}, rates: map[string]*rate{}, daily: map[string]*rate{}}
}

// allow counts [size] against a limit that starts again every [window] seconds.
func (b *Box) allow(in map[string]*rate, key string, size, limit, window int64) bool {
	now := int64(time.Since(b.opened).Seconds())
	b.mu.Lock()
	defer b.mu.Unlock()
	r := in[key]
	if r == nil || now-r.since >= window {
		if len(in) > 20000 {
			for k, old := range in {
				if now-old.since >= window {
					delete(in, k)
				}
			}
		}
		r = &rate{since: now}
		in[key] = r
	}
	if r.n+size > limit {
		return false
	}
	r.n += size
	return true
}

func (b *Box) forHere() string { return "ss-town-v1\n" + b.pin + "\n" }

func (b *Box) freshNonce(handle, nonce string, now int64) bool {
	b.mu.Lock()
	defer b.mu.Unlock()
	if len(b.nonces) > 50000 {
		for k, until := range b.nonces {
			if until < now {
				delete(b.nonces, k)
			}
		}
	}
	key := handle + " " + nonce
	if until, seen := b.nonces[key]; seen && until >= now {
		return false
	}
	b.nonces[key] = now + 2*clockSkew
	return true
}

func reply(w http.ResponseWriter, status int, body any) {
	raw, _ := json.Marshal(body)
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("Content-Length", strconv.Itoa(len(raw)))
	w.WriteHeader(status)
	w.Write(raw)
}

func fail(w http.ResponseWriter, status int, why string) { reply(w, status, answer{"error": why}) }

func randomID() string {
	raw := make([]byte, 16)
	rand.Read(raw)
	return hex.EncodeToString(raw)
}

func verify(publicKey, fingerprint, signature string, message []byte) bool {
	der, err := base64.StdEncoding.Strict().DecodeString(publicKey)
	if err != nil {
		return false
	}
	sig, err := base64.StdEncoding.Strict().DecodeString(signature)
	if err != nil {
		return false
	}
	any, err := x509.ParsePKIXPublicKey(der)
	if err != nil {
		return false
	}
	key, ok := any.(*ecdsa.PublicKey)
	if !ok || key.Curve != elliptic.P256() {
		return false
	}
	again, err := x509.MarshalPKIXPublicKey(key)
	if err != nil {
		return false
	}
	sum := sha256.Sum256(again)
	if hex.EncodeToString(sum[:]) != fingerprint {
		return false
	}
	digest := sha256.Sum256(message)
	return ecdsa.VerifyASN1(key, digest[:], sig)
}

func (b *Box) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	path := strings.TrimPrefix(r.URL.Path, "/secret-squirrel/api")
	host, _, err := net.SplitHostPort(r.RemoteAddr)
	if err != nil {
		host = r.RemoteAddr
	}
	switch {
	case r.Method == http.MethodGet && (path == "/v1/health" || path == "/v1/relay/health"):
		reply(w, 200, answer{"ok": true, "service": "secret-squirrel-town", "v": 1})
	case r.Method == http.MethodGet && path == "/v1/search":
		if !b.allow(b.rates, "d"+host, 1, 60, 60) {
			fail(w, 429, "rate_limited")
			return
		}
		q := strings.TrimSpace(r.URL.Query().Get("q"))
		results := []map[string]any{}
		if len(q) >= 2 && len(q) <= 100 {
			b.store.mu.Lock()
			results = b.store.search(q, b.store.Now())
			b.store.mu.Unlock()
		}
		reply(w, 200, answer{"results": results})
	case r.Method == http.MethodPost && (path == "/v1/profile" || path == "/v1/unregister"):
		if !b.allow(b.rates, "d"+host, 1, 60, 60) {
			fail(w, 429, "rate_limited")
			return
		}
		raw, ok := readBody(r, 8192)
		if !ok {
			fail(w, 400, "invalid_json")
			return
		}
		if path == "/v1/profile" {
			b.register(w, raw)
		} else {
			b.unregister(w, raw)
		}
	case r.Method == http.MethodPost && strings.HasPrefix(path, "/v1/relay/"):
		b.relay(w, r, host, strings.TrimPrefix(path, "/v1/relay/"))
	default:
		fail(w, 404, "not_found")
	}
}

func readBody(r *http.Request, max int64) ([]byte, bool) {
	raw, err := io.ReadAll(io.LimitReader(r.Body, max+1))
	return raw, err == nil && len(raw) > 0 && int64(len(raw)) <= max
}

// strict reads exactly the fields expected: nothing missing, nothing extra.
func strict(raw []byte, into any, fields ...string) error {
	var have map[string]json.RawMessage
	if json.Unmarshal(raw, &have) != nil || len(have) != len(fields) {
		return errBad
	}
	for _, f := range fields {
		if v, ok := have[f]; !ok || string(v) == "null" {
			return errBad
		}
	}
	if len(fields) == 0 {
		return nil
	}
	if json.Unmarshal(raw, into) != nil {
		return errBad
	}
	return nil
}

func blob(value string, max int) ([]byte, error) {
	raw, err := base64.StdEncoding.Strict().DecodeString(value)
	if err != nil || len(raw) == 0 || len(raw) > max || strings.ContainsAny(value, "\r\n") {
		return nil, errBad
	}
	return raw, nil
}

func (b *Box) relay(w http.ResponseWriter, r *http.Request, host, op string) {
	do, known := map[string]func(*http.Request, string, []byte, int64) (int, any, error){
		"keypackage_put": b.putKey, "keypackage_get": b.takeKey, "send": b.send, "inbox": b.inbox,
		"ack": b.ack, "block_sync": b.blocks, "push_register": b.push, "wait": b.wait,
		"file_put": b.putFile, "file_get": b.getFile, "file_drop": b.dropFile, "turn": b.turn,
	}[op]
	if !known {
		fail(w, 404, "not_found")
		return
	}
	limit, body := int64(600), int64(maxBody)
	if op == "file_put" || op == "file_get" {
		limit = 3000
	}
	if op == "file_put" {
		body = fileBody
	}
	if !b.allow(b.rates, op[:1]+host, 1, limit, 60) {
		fail(w, 429, "rate_limited")
		return
	}
	raw, ok := readBody(r, body)
	if !ok || !json.Valid(raw) || bytes.TrimSpace(raw)[0] != '{' {
		fail(w, 400, "invalid_json")
		return
	}
	now := b.store.Now()
	if at, _ := strconv.ParseInt(strings.TrimSpace(r.Header.Get("X-SS-Timestamp")), 10, 64); at < now-clockSkew || at > now+clockSkew {
		// A router has no battery to keep its clock going, so after a blackout with no
		// internet its time is wrong. The phone is told the box's time and tries again.
		fail(w, 409, "clock "+strconv.FormatInt(now, 10))
		return
	}
	handle, ok := b.whoIs(r, op, raw, now)
	if !ok {
		fail(w, 401, "unauthorized")
		return
	}
	status, result, err := do(r, handle, raw, now)
	if err != nil {
		fail(w, 400, "invalid_request")
		return
	}
	reply(w, status, result)
}

func (b *Box) whoIs(r *http.Request, op string, raw []byte, now int64) (string, bool) {
	get := func(name string) string { return strings.TrimSpace(r.Header.Get(name)) }
	handle, stamp, nonce := strings.ToLower(get("X-SS-Handle")), get("X-SS-Timestamp"), strings.ToLower(get("X-SS-Nonce"))
	if !handleRe.MatchString(handle) || !nonceRe.MatchString(nonce) || !timeRe.MatchString(stamp) {
		return "", false
	}
	b.store.mu.Lock()
	p := b.store.profile(handle, now)
	var key, fingerprint string
	if p != nil {
		key, fingerprint = p.PublicKey, p.Fingerprint
	}
	b.store.mu.Unlock()
	if p == nil {
		return "", false
	}
	message := b.forHere() + fmt.Sprintf("ss-relay-v1\n%s\n%s\n%s\n%s\n%s", op, handle, stamp, nonce, raw)
	if !verify(key, fingerprint, get("X-SS-Signature"), []byte(message)) || !b.freshNonce(handle, nonce, now) {
		return "", false
	}
	return handle, true
}

// --- people

func (b *Box) register(w http.ResponseWriter, raw []byte) {
	var in struct {
		Handle          *string `json:"handle"`
		DisplayName     *string `json:"display_name"`
		Fingerprint     *string `json:"fingerprint"`
		PublicKey       *string `json:"public_key"`
		Signature       *string `json:"signature"`
		Phone           *string `json:"phone"`
		Email           *string `json:"email"`
		Avatar          *string `json:"avatar"`
		DiscoverName    *bool   `json:"discover_name"`
		DiscoverPhone   *bool   `json:"discover_phone"`
		DiscoverEmail   *bool   `json:"discover_email"`
		PublicSignature string  `json:"public_signature"`
	}
	if json.Unmarshal(raw, &in) != nil || in.DiscoverName == nil || in.DiscoverPhone == nil || in.DiscoverEmail == nil {
		fail(w, 400, "invalid_field")
		return
	}
	for _, s := range []*string{in.Handle, in.DisplayName, in.Fingerprint, in.PublicKey, in.Signature, in.Phone, in.Email, in.Avatar} {
		if s == nil {
			fail(w, 400, "invalid_field")
			return
		}
	}
	handle, name := strings.ToLower(strings.TrimSpace(*in.Handle)), strings.TrimSpace(*in.DisplayName)
	fingerprint, key := strings.ToLower(strings.TrimSpace(*in.Fingerprint)), strings.TrimSpace(*in.PublicKey)
	if !handleRe.MatchString(handle) {
		fail(w, 400, "invalid_handle")
		return
	}
	if !hex64Re.MatchString(fingerprint) {
		fail(w, 400, "invalid_identity")
		return
	}
	if len([]rune(name)) > 40 || reserved[strings.Join(strings.Fields(strings.ToLower(name)), " ")] {
		fail(w, 400, "invalid_display_name")
		return
	}
	avatar := strings.TrimSpace(*in.Avatar)
	if !avatarRe.MatchString(avatar) {
		avatar = ""
	}
	bit := func(v *bool) string {
		if *v {
			return "1"
		}
		return "0"
	}
	message := strings.Join([]string{"ss-profile-v1", handle, *in.DisplayName, fingerprint, key,
		bit(in.DiscoverName), bit(in.DiscoverPhone), bit(in.DiscoverEmail), *in.Phone, *in.Email, *in.Avatar}, "\n")
	if !verify(key, fingerprint, strings.TrimSpace(*in.Signature), []byte(b.forHere()+message)) {
		fail(w, 401, "bad_signature")
		return
	}
	if !*in.DiscoverName {
		name = ""
	}
	card := strings.TrimSpace(in.PublicSignature)
	if card != "" && !verify(key, fingerprint, card, []byte(strings.Join([]string{"ss-card-v1", handle, name, fingerprint, key, avatar}, "\n"))) {
		fail(w, 401, "bad_public_signature")
		return
	}
	now := b.store.Now()
	st := b.store
	st.mu.Lock()
	defer st.mu.Unlock()
	old := st.profile(handle, now)
	if old != nil && old.PublicKey != key {
		fail(w, 409, "handle_taken")
		return
	}
	if old == nil && len(st.s.Profiles) >= maxPeople {
		fail(w, 507, "town_full")
		return
	}
	if old == nil {
		// Nothing left behind by whoever had this name before may reach its new owner.
		st.forget(handle)
	}
	expires := now + profileDays*86400
	// Phone numbers and email addresses are never kept on a town box.
	st.s.Profiles[handle] = &Profile{PublicKey: key, Fingerprint: fingerprint, DisplayName: name, Avatar: avatar, PublicSignature: card, DiscoverName: *in.DiscoverName, Expires: expires}
	st.dirty = true
	reply(w, 200, answer{"ok": true, "handle": handle, "updated_at": now, "expires_at": expires})
}

func (b *Box) unregister(w http.ResponseWriter, raw []byte) {
	var in struct {
		Handle      string `json:"handle"`
		Fingerprint string `json:"fingerprint"`
		PublicKey   string `json:"public_key"`
		Signature   string `json:"signature"`
	}
	if json.Unmarshal(raw, &in) != nil {
		fail(w, 400, "invalid_field")
		return
	}
	handle, fingerprint, key := strings.ToLower(strings.TrimSpace(in.Handle)), strings.ToLower(strings.TrimSpace(in.Fingerprint)), strings.TrimSpace(in.PublicKey)
	parts := []string{"ss-unregister-v2", fingerprint, key}
	if handle != "" {
		parts = []string{"ss-unregister-v1", handle, fingerprint, key}
	}
	if !verify(key, fingerprint, strings.TrimSpace(in.Signature), []byte(strings.Join(parts, "\n"))) {
		fail(w, 401, "bad_signature")
		return
	}
	st, deleted := b.store, 0
	st.mu.Lock()
	defer st.mu.Unlock()
	for h, p := range st.s.Profiles {
		if p.PublicKey == key && (handle == "" || h == handle) {
			st.forget(h)
			st.dirty = true
			deleted++
		}
	}
	reply(w, 200, answer{"ok": true, "deleted": deleted})
}

// --- messages

func (b *Box) putKey(_ *http.Request, handle string, raw []byte, now int64) (int, any, error) {
	var in struct {
		Fingerprint string `json:"mls_fingerprint"`
		Package     string `json:"key_package_b64"`
	}
	if err := strict(raw, &in, "mls_fingerprint", "key_package_b64"); err != nil {
		return 0, nil, err
	}
	in.Fingerprint = strings.ToLower(in.Fingerprint)
	if _, err := blob(in.Package, maxPackage); err != nil || !hex64Re.MatchString(in.Fingerprint) {
		return 0, nil, errBad
	}
	st, expires := b.store, now+int64(keepFor.Seconds())
	st.mu.Lock()
	defer st.mu.Unlock()
	st.s.Identities[handle] = in.Fingerprint
	keys := liveKeys(st.s.Keys[handle], now)
	for _, k := range keys {
		if k.Package == in.Package {
			return 200, answer{"ok": true, "expires_at": k.Expires}, nil
		}
	}
	keys = append(keys, KeyPackage{in.Fingerprint, in.Package, now, expires})
	if len(keys) > maxKeys {
		keys = keys[len(keys)-maxKeys:]
	}
	st.s.Keys[handle] = keys
	st.dirty = true
	return 200, answer{"ok": true, "expires_at": expires}, nil
}

func (b *Box) takeKey(_ *http.Request, handle string, raw []byte, now int64) (int, any, error) {
	var in struct {
		Handle string `json:"handle"`
	}
	if err := strict(raw, &in, "handle"); err != nil {
		return 0, nil, err
	}
	peer := strings.ToLower(strings.TrimSpace(in.Handle))
	if !handleRe.MatchString(peer) || peer == handle {
		return 0, nil, errBad
	}
	st := b.store
	st.mu.Lock()
	defer st.mu.Unlock()
	keys := liveKeys(st.s.Keys[peer], now)
	if len(keys) == 0 {
		return 404, answer{"error": "key_package_unavailable"}, nil
	}
	// Only a key handed over counts, so asking while somebody is away costs nothing.
	if !b.allow(b.daily, "key "+handle+" "+peer, 1, keyTakesPerDay, 86400) {
		return 429, answer{"error": "rate_limited"}, nil
	}
	st.s.Keys[peer] = keys[1:]
	st.dirty = true
	return 200, answer{"ok": true, "handle": peer, "mls_fingerprint": keys[0].Fingerprint, "key_package_b64": keys[0].Package}, nil
}

func (b *Box) send(_ *http.Request, handle string, raw []byte, now int64) (int, any, error) {
	var in struct {
		To         string `json:"to"`
		Kind       string `json:"kind"`
		Ciphertext string `json:"ciphertext_b64"`
	}
	if err := strict(raw, &in, "to", "kind", "ciphertext_b64"); err != nil {
		return 0, nil, err
	}
	to := strings.ToLower(strings.TrimSpace(in.To))
	kinds := map[string]bool{"welcome": true, "application": true, "commit": true, "proposal": true}
	if _, err := blob(in.Ciphertext, maxEnvelope); err != nil || !handleRe.MatchString(to) || to == handle || !kinds[in.Kind] {
		return 0, nil, errBad
	}
	st, expires := b.store, now+int64(keepFor.Seconds())
	st.mu.Lock()
	defer st.mu.Unlock()
	if st.profile(to, now) == nil {
		return 404, answer{"error": "recipient_unavailable"}, nil
	}
	fingerprint := st.s.Identities[handle]
	if fingerprint == "" {
		return 409, answer{"error": "not_registered"}, nil
	}
	for _, blocked := range st.s.Blocks[to] {
		if blocked == handle {
			return 200, answer{"ok": true, "id": randomID(), "expires_at": expires, "filtered": true}, nil
		}
	}
	fromSender := 0
	for _, e := range st.s.Mail[to] {
		if e.Sender == handle {
			fromSender++
		}
	}
	if fromSender >= maxPerSender || len(st.s.Mail[to]) >= maxPerMailbox || st.mailBytes+len(in.Ciphertext) > b.maxMail {
		return 429, answer{"error": "mailbox_full"}, nil
	}
	e := Envelope{randomID(), handle, fingerprint, in.Kind, in.Ciphertext, now, expires}
	st.s.Mail[to] = append(st.s.Mail[to], e)
	st.mailBytes += len(in.Ciphertext)
	st.dirty = true
	st.ring(to)
	return 200, answer{"ok": true, "id": e.ID, "expires_at": expires}, nil
}

func (b *Box) inbox(_ *http.Request, handle string, raw []byte, now int64) (int, any, error) {
	if err := strict(raw, nil); err != nil {
		return 0, nil, err
	}
	b.store.mu.Lock()
	defer b.store.mu.Unlock()
	list := []answer{}
	for _, e := range b.store.inbox(handle, now) {
		list = append(list, answer{"id": e.ID, "sender": e.Sender, "sender_mls_fingerprint": e.SenderFingerprint, "kind": e.Kind, "ciphertext_b64": e.Ciphertext, "created_at": e.Created})
	}
	return 200, answer{"ok": true, "envelopes": list, "keys_waiting": len(liveKeys(b.store.s.Keys[handle], now)), "mark": b.store.mark(handle)}, nil
}

func (b *Box) ack(_ *http.Request, handle string, raw []byte, _ int64) (int, any, error) {
	var in struct {
		ID string `json:"id"`
	}
	if err := strict(raw, &in, "id"); err != nil || !hex32Re.MatchString(in.ID) {
		return 0, nil, errBad
	}
	b.store.mu.Lock()
	defer b.store.mu.Unlock()
	return 200, answer{"ok": true, "acked": b.store.dropMail(handle, func(e Envelope) bool { return e.ID == in.ID }) > 0}, nil
}

func (b *Box) blocks(_ *http.Request, handle string, raw []byte, _ int64) (int, any, error) {
	var in struct {
		Blocked []string `json:"blocked"`
	}
	if err := strict(raw, &in, "blocked"); err != nil || len(in.Blocked) > 500 {
		return 0, nil, errBad
	}
	list, seen := []string{}, map[string]bool{}
	for _, item := range in.Blocked {
		peer := strings.ToLower(strings.TrimSpace(item))
		if !handleRe.MatchString(peer) || peer == handle {
			return 0, nil, errBad
		}
		if !seen[peer] {
			seen[peer] = true
			list = append(list, peer)
		}
	}
	b.store.mu.Lock()
	defer b.store.mu.Unlock()
	if strings.Join(b.store.s.Blocks[handle], " ") != strings.Join(list, " ") {
		b.store.s.Blocks[handle] = list
		b.store.dirty = true
	}
	return 200, answer{"ok": true, "blocked": list}, nil
}

// push is accepted and forgotten: a town box has no way to reach Google, and no need to.
func (b *Box) push(_ *http.Request, _ string, raw []byte, now int64) (int, any, error) {
	var in struct {
		Token string `json:"push_token"`
	}
	if err := strict(raw, &in, "push_token"); err != nil || !pushRe.MatchString(in.Token) {
		return 0, nil, errBad
	}
	return 200, answer{"ok": true, "expires_at": now}, nil
}

func (b *Box) wait(r *http.Request, handle string, raw []byte, _ int64) (int, any, error) {
	var in struct {
		Mark int64 `json:"mark"`
	}
	if err := strict(raw, &in, "mark"); err != nil {
		return 0, nil, err
	}
	return 200, answer{"ok": true, "mark": b.store.wait(handle, in.Mark, longestWait, r.Context().Done())}, nil
}

// --- files and calls

func (b *Box) putFile(_ *http.Request, handle string, raw []byte, _ int64) (int, any, error) {
	var in struct {
		ID       string `json:"id"`
		Part     int    `json:"part"`
		DropHash string `json:"drop_hash"`
		Data     string `json:"data_b64"`
	}
	if err := strict(raw, &in, "id", "part", "drop_hash", "data_b64"); err != nil {
		return 0, nil, err
	}
	data, err := blob(in.Data, filePart)
	if err != nil || !hex32Re.MatchString(in.ID) || !hex64Re.MatchString(in.DropHash) || in.Part < 0 || in.Part >= fileMaxParts {
		return 0, nil, errBad
	}
	if b.files == nil {
		return 507, answer{"error": "no_room"}, nil
	}
	if !b.allow(b.daily, "file "+handle, int64(len(data)), filesPerDay, 86400) {
		return 429, answer{"error": "file_limit"}, nil
	}
	switch b.files.put(in.ID, in.Part, in.DropHash, data) {
	case "stored":
		return 200, answer{"ok": true, "copies": 1}, nil
	case "taken":
		return 409, answer{"error": "file_exists"}, nil
	default:
		return 507, answer{"error": "no_room"}, nil
	}
}

func (b *Box) getFile(_ *http.Request, _ string, raw []byte, _ int64) (int, any, error) {
	var in struct {
		ID   string `json:"id"`
		Part int    `json:"part"`
	}
	if err := strict(raw, &in, "id", "part"); err != nil || !hex32Re.MatchString(in.ID) || in.Part < 0 || in.Part >= fileMaxParts {
		return 0, nil, errBad
	}
	if b.files != nil {
		if data := b.files.get(in.ID, in.Part); data != nil {
			return 200, answer{"ok": true, "data_b64": base64.StdEncoding.EncodeToString(data)}, nil
		}
	}
	return 404, answer{"error": "file_unavailable"}, nil
}

func (b *Box) dropFile(_ *http.Request, _ string, raw []byte, _ int64) (int, any, error) {
	var in struct {
		ID  string `json:"id"`
		Key string `json:"drop_key"`
	}
	if err := strict(raw, &in, "id", "drop_key"); err != nil || !hex32Re.MatchString(in.ID) || !hex32Re.MatchString(in.Key) {
		return 0, nil, errBad
	}
	if b.files != nil {
		b.files.drop(in.ID, in.Key)
	}
	return 200, answer{"ok": true}, nil
}

func (b *Box) turn(_ *http.Request, _ string, raw []byte, _ int64) (int, any, error) {
	if err := strict(raw, nil); err != nil {
		return 0, nil, err
	}
	if len(b.turnURLs) == 0 || b.turnSecret == "" {
		return 200, answer{"ok": true, "urls": []string{}, "username": "", "credential": "", "ttl": 0}, nil
	}
	const ttl = 4 * 3600
	// The call relay goes by the router's clock, right or wrong, so this does too.
	name := fmt.Sprintf("%d:%s", time.Now().Unix()+ttl, randomID()[:16])
	mac := hmac.New(sha1.New, []byte(b.turnSecret))
	mac.Write([]byte(name))
	return 200, answer{"ok": true, "urls": b.turnURLs, "username": name, "credential": base64.StdEncoding.EncodeToString(mac.Sum(nil)), "ttl": ttl}, nil
}
