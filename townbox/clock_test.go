package main

import (
	"os"
	"path/filepath"
	"testing"
	"time"
)

const day = int64(86400)

func reopen(t *testing.T, folder string, savedAt int64) *Store {
	t.Helper()
	st, err := openStore(folder)
	if err != nil {
		t.Fatal(err)
	}
	st.begin, st.dirty = savedAt, true
	if err := st.Save(); err != nil {
		t.Fatal(err)
	}
	st, err = openStore(folder)
	if err != nil {
		t.Fatal(err)
	}
	return st
}

func near(a, b int64) bool { return a-b < 5 && b-a < 5 }

// A router with no battery wakes from a blackout in the past, or leaps ahead later.
func TestALostClockNeverLosesMessages(t *testing.T) {
	now := time.Now().Unix()
	for _, c := range []struct {
		name        string
		saved, want int64
	}{
		{"woke in the past: carry on from where it was", now + 40*day, now + 40*day},
		{"ordinary restart: catch up", now - 600, now},
		{"off for a month, or the clock leapt: count one day", now - 30*day, now - 29*day},
	} {
		st := reopen(t, t.TempDir(), c.saved)
		if !near(st.Now(), c.want) {
			t.Errorf("%s: off by %d s", c.name, st.Now()-c.want)
		}
		st.s.Mail["#mum1"] = []Envelope{{ID: "a", Expires: c.saved + 7*day}}
		if st.Tidy(st.Now()); len(st.s.Mail["#mum1"]) != 1 {
			t.Errorf("%s: a waiting message was thrown out", c.name)
		}
	}
	if st, _ := openStore(t.TempDir()); !near(st.Now(), now) {
		t.Error("a new box starts at the time the router has")
	}
}

func TestFilesGoByTheBoxesOwnClock(t *testing.T) {
	folder, at := t.TempDir(), int64(1_000_000_000)
	f, err := openFiles(folder, 1<<20, func() int64 { return at })
	if err != nil {
		t.Fatal(err)
	}
	f.put("ab", 0, "x", []byte("locked"))
	at += 6 * day
	if f.tidy(); f.get("ab", 0) == nil {
		t.Error("gone a day early")
	}
	at += 2 * day
	if f.tidy(); f.get("ab", 0) != nil {
		t.Error("kept too long")
	}
	if _, err := os.Stat(filepath.Join(folder, "ab")); !os.IsNotExist(err) {
		t.Error("left on the drive")
	}
}

// Makes a box folder whose clock is out, for the app's own tests.
func TestMakeABoxWithAWrongClock(t *testing.T) {
	folder := os.Getenv("WRONG_CLOCK_FOLDER")
	if folder == "" {
		t.Skip("only on request")
	}
	st := reopen(t, folder, time.Now().Unix()+40*day)
	st.dirty = true
	if err := st.Save(); err != nil {
		t.Fatal(err)
	}
}
