package main

import (
	"encoding/gob"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"time"
)

// Everything the box knows. It lives in memory, and is written to storage now and then:
// constant small writes would wear out a router's flash.

type Profile struct {
	PublicKey, Fingerprint, DisplayName, Avatar, PublicSignature string
	DiscoverName                                                 bool
	Expires                                                      int64
}

type Envelope struct {
	ID, Sender, SenderFingerprint, Kind, Ciphertext string
	Created, Expires                                int64
}

type KeyPackage struct {
	Fingerprint, Package string
	Created, Expires     int64
}

type state struct {
	Profiles   map[string]*Profile
	Identities map[string]string // handle -> message key fingerprint
	Keys       map[string][]KeyPackage
	Mail       map[string][]Envelope
	Blocks     map[string][]string
	Clock      int64 // the box's own time when this was written
}

type Store struct {
	mu        sync.Mutex
	s         state
	path      string
	dirty     bool
	mailBytes int

	marks   map[string]int64
	waiting map[string][]chan struct{}
	started int64

	begin int64
	since time.Time
}

// Now is the box's own time. A router has no battery for its clock: after a blackout it can
// wake up in the past, then leap ahead when the internet returns. So this never follows the
// system clock while running, never goes back, and counts at most a day for time spent off.
// Nobody's messages run out early because a clock jumped. Phones adjust to it.
func (st *Store) Now() int64 { return st.begin + int64(time.Since(st.since).Seconds()) }

func (st *Store) setClock(system int64) {
	st.begin, st.since = system, time.Now()
	if st.s.Clock > 0 {
		st.begin = min(max(system, st.s.Clock), st.s.Clock+86400)
	}
}

func newState() state {
	return state{map[string]*Profile{}, map[string]string{}, map[string][]KeyPackage{}, map[string][]Envelope{}, map[string][]string{}, 0}
}

func openStore(folder string) (*Store, error) {
	st := &Store{
		s: newState(), path: filepath.Join(folder, "town.db"),
		marks: map[string]int64{}, waiting: map[string][]chan struct{}{}, started: time.Now().UnixMilli(),
	}
	f, err := os.Open(st.path)
	if os.IsNotExist(err) {
		st.setClock(time.Now().Unix())
		return st, nil
	}
	if err != nil {
		return nil, err
	}
	defer f.Close()
	loaded := newState()
	if err := gob.NewDecoder(f).Decode(&loaded); err != nil {
		return nil, err
	}
	st.s = loaded
	st.setClock(time.Now().Unix())
	for _, mail := range st.s.Mail {
		for _, e := range mail {
			st.mailBytes += len(e.Ciphertext)
		}
	}
	return st, nil
}

// Save writes everything out if anything changed. The old copy stays until the new one is
// safely down, so a power cut never leaves half a file.
func (st *Store) Save() error {
	st.mu.Lock()
	defer st.mu.Unlock()
	if !st.dirty && st.Now()-st.s.Clock < 6*3600 {
		return nil
	}
	st.s.Clock = st.Now()
	part := st.path + ".new"
	f, err := os.OpenFile(part, os.O_CREATE|os.O_WRONLY|os.O_TRUNC, 0o600)
	if err != nil {
		return err
	}
	err = gob.NewEncoder(f).Encode(&st.s)
	if err == nil {
		err = f.Sync()
	}
	if closed := f.Close(); err == nil {
		err = closed
	}
	if err == nil {
		err = os.Rename(part, st.path)
	}
	if err != nil {
		os.Remove(part)
		return err
	}
	st.dirty = false
	return nil
}

func (st *Store) profile(handle string, now int64) *Profile {
	p := st.s.Profiles[handle]
	if p == nil || p.Expires <= now {
		return nil
	}
	return p
}

func (st *Store) forget(handle string) {
	delete(st.s.Profiles, handle)
	delete(st.s.Identities, handle)
	delete(st.s.Keys, handle)
	delete(st.s.Blocks, handle)
	st.dropMail(handle, func(Envelope) bool { return true })
	for to := range st.s.Mail {
		st.dropMail(to, func(e Envelope) bool { return e.Sender == handle })
	}
	for who, blocked := range st.s.Blocks {
		kept := blocked[:0]
		for _, b := range blocked {
			if b != handle {
				kept = append(kept, b)
			}
		}
		st.s.Blocks[who] = kept
	}
}

func (st *Store) dropMail(handle string, gone func(Envelope) bool) int {
	mail, kept, dropped := st.s.Mail[handle], []Envelope{}, 0
	for _, e := range mail {
		if gone(e) {
			st.mailBytes -= len(e.Ciphertext)
			dropped++
		} else {
			kept = append(kept, e)
		}
	}
	if dropped == 0 {
		return 0
	}
	if len(kept) == 0 {
		delete(st.s.Mail, handle)
	} else {
		st.s.Mail[handle] = kept
	}
	st.dirty = true
	return dropped
}

// Tidy lets go of everything past its time.
func (st *Store) Tidy(now int64) {
	st.mu.Lock()
	defer st.mu.Unlock()
	for handle, p := range st.s.Profiles {
		if p.Expires <= now {
			st.forget(handle)
			st.dirty = true
		}
	}
	for to := range st.s.Mail {
		st.dropMail(to, func(e Envelope) bool { return e.Expires <= now })
	}
	for handle := range st.s.Keys {
		st.s.Keys[handle] = liveKeys(st.s.Keys[handle], now)
	}
}

func liveKeys(keys []KeyPackage, now int64) []KeyPackage {
	kept := []KeyPackage{}
	for _, k := range keys {
		if k.Expires > now {
			kept = append(kept, k)
		}
	}
	return kept
}

// inbox hands out everyone's oldest message before anyone's second, so one person's pile
// cannot hide another person's message. Then in the order they were sent.
func (st *Store) inbox(handle string, now int64) []Envelope {
	type ranked struct {
		turn, place int
	}
	mail := st.s.Mail[handle]
	turns, order := map[string]int{}, []ranked{}
	for i, e := range mail {
		if e.Expires <= now {
			continue
		}
		order = append(order, ranked{turns[e.Sender], i})
		turns[e.Sender]++
	}
	sort.SliceStable(order, func(a, b int) bool { return order[a].turn < order[b].turn })
	picked, size := []int{}, 0
	for _, r := range order {
		size += len(mail[r.place].Ciphertext) + 512
		if len(picked) == maxInboxRows || size > maxInboxBytes {
			break
		}
		picked = append(picked, r.place)
	}
	sort.Ints(picked)
	out := make([]Envelope, 0, len(picked))
	for _, i := range picked {
		out = append(out, mail[i])
	}
	return out
}

// --- waiting for something to happen

func (st *Store) mark(handle string) int64 {
	if m, ok := st.marks[handle]; ok {
		return m
	}
	return st.started
}

func (st *Store) ring(handle string) {
	st.marks[handle] = st.mark(handle) + 1
	for _, c := range st.waiting[handle] {
		close(c)
	}
	delete(st.waiting, handle)
}

// wait returns the new mark once anything has arrived since [seen], or when time is up.
func (st *Store) wait(handle string, seen int64, limit time.Duration, gone <-chan struct{}) int64 {
	st.mu.Lock()
	if m := st.mark(handle); m != seen {
		st.mu.Unlock()
		return m
	}
	if len(st.waiting[handle]) >= 4 {
		// A phone that keeps reconnecting: let the oldest one go.
		close(st.waiting[handle][0])
		st.waiting[handle] = st.waiting[handle][1:]
	}
	c := make(chan struct{})
	st.waiting[handle] = append(st.waiting[handle], c)
	st.mu.Unlock()
	timer := time.NewTimer(limit)
	defer timer.Stop()
	select {
	case <-c:
	case <-timer.C:
	case <-gone:
	}
	st.mu.Lock()
	defer st.mu.Unlock()
	list := st.waiting[handle]
	for i := range list {
		if list[i] == c {
			st.waiting[handle] = append(list[:i:i], list[i+1:]...)
			break
		}
	}
	if len(st.waiting[handle]) == 0 {
		delete(st.waiting, handle)
	}
	return st.mark(handle)
}

func (st *Store) search(q string, now int64) []map[string]any {
	out := []map[string]any{}
	add := func(handle string, p *Profile, how string) {
		out = append(out, map[string]any{
			"handle": handle, "display_name": p.DisplayName, "fingerprint": p.Fingerprint, "avatar": p.Avatar,
			"public_key": p.PublicKey, "public_signature": p.PublicSignature, "match": how,
		})
	}
	low := strings.ToLower(q)
	if !strings.HasPrefix(q, "#") {
		names := []string{}
		for handle, p := range st.s.Profiles {
			if p.Expires > now && p.DiscoverName && p.DisplayName != "" && strings.Contains(strings.ToLower(p.DisplayName), low) {
				names = append(names, handle)
			}
		}
		sort.Slice(names, func(a, b int) bool {
			x, y := strings.ToLower(st.s.Profiles[names[a]].DisplayName), strings.ToLower(st.s.Profiles[names[b]].DisplayName)
			if (x == low) != (y == low) {
				return x == low
			}
			if x != y {
				return x < y
			}
			return names[a] < names[b]
		})
		for _, handle := range names {
			if len(out) == 20 {
				break
			}
			add(handle, st.s.Profiles[handle], "name")
		}
		low = "#" + low
	}
	if len(out) == 0 {
		if p := st.profile(low, now); p != nil {
			add(low, p, "handle")
		}
	}
	return out
}
