package main

import (
	"crypto/sha256"
	"crypto/subtle"
	"encoding/hex"
	"fmt"
	"os"
	"path/filepath"
	"sync"
	"time"
)

// Files keeps photos, voice notes and files. The phone that sent one locked it first, so
// these are scrambled bytes under a random name, with nothing about who they belong to.
// Off unless there is somewhere bigger than the router's own flash to put them.
type Files struct {
	folder string
	max    int64
	mu     sync.Mutex
	used   int64
	now    func() int64
}

func openFiles(folder string, max int64, now func() int64) (*Files, error) {
	if folder == "" {
		return nil, nil
	}
	if err := os.MkdirAll(folder, 0o700); err != nil {
		return nil, err
	}
	f := &Files{folder: folder, max: max, now: now}
	f.count()
	return f, nil
}

func (f *Files) count() {
	f.used = 0
	all, _ := filepath.Glob(filepath.Join(f.folder, "*", "*"))
	for _, name := range all {
		if info, err := os.Stat(name); err == nil {
			f.used += info.Size()
		}
	}
}

func (f *Files) put(id string, part int, dropHash string, data []byte) string {
	f.mu.Lock()
	defer f.mu.Unlock()
	if f.used+int64(len(data)) > f.max {
		return "full"
	}
	folder := filepath.Join(f.folder, id)
	if err := os.MkdirAll(folder, 0o700); err != nil {
		return "full"
	}
	marker := filepath.Join(folder, "drop")
	if have, err := os.ReadFile(marker); err == nil {
		if subtle.ConstantTimeCompare(have, []byte(dropHash)) != 1 {
			return "taken"
		}
	} else {
		if os.WriteFile(marker, []byte(dropHash), 0o600) != nil {
			return "full"
		}
		// Dated by the box's own time, which does not jump.
		stamp := time.Unix(f.now(), 0)
		os.Chtimes(marker, stamp, stamp)
	}
	name := filepath.Join(folder, fmt.Sprintf("%04d", part))
	if have, err := os.ReadFile(name); err == nil {
		if subtle.ConstantTimeCompare(have, data) == 1 {
			return "stored"
		}
		return "taken"
	}
	if os.WriteFile(name+".new", data, 0o600) != nil || os.Rename(name+".new", name) != nil {
		os.Remove(name + ".new")
		return "full"
	}
	f.used += int64(len(data))
	return "stored"
}

func (f *Files) old(info os.FileInfo) bool {
	return f.now()-info.ModTime().Unix() > int64(keepFor.Seconds())
}

func (f *Files) get(id string, part int) []byte {
	info, err := os.Stat(filepath.Join(f.folder, id, "drop"))
	if err != nil || f.old(info) {
		return nil
	}
	data, err := os.ReadFile(filepath.Join(f.folder, id, fmt.Sprintf("%04d", part)))
	if err != nil {
		return nil
	}
	return data
}

func (f *Files) drop(id, key string) {
	f.mu.Lock()
	defer f.mu.Unlock()
	folder := filepath.Join(f.folder, id)
	have, err := os.ReadFile(filepath.Join(folder, "drop"))
	sum := sha256.Sum256([]byte(key))
	if err != nil || subtle.ConstantTimeCompare(have, []byte(hex.EncodeToString(sum[:]))) != 1 {
		return
	}
	os.RemoveAll(folder)
	f.count()
}

func (f *Files) tidy() {
	f.mu.Lock()
	defer f.mu.Unlock()
	entries, _ := os.ReadDir(f.folder)
	for _, e := range entries {
		folder := filepath.Join(f.folder, e.Name())
		info, err := os.Stat(filepath.Join(folder, "drop"))
		if err != nil {
			info, err = os.Stat(folder)
		}
		if err == nil && f.old(info) {
			os.RemoveAll(folder)
		}
	}
	f.count()
}
