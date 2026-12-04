package main

import (
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"
)

func env(group, body string) Envelope { return Envelope{V: 1, Group: group, Body: body, Sig: "x"} }

func body(id, typ, device, syncID string, extra string) string {
	return fmt.Sprintf(`{"id":%q,"type":%q,"deviceId":%q,"deviceName":"Test %s","syncId":%q,"sentAt":1%s}`,
		id, typ, device, device, syncID, extra)
}

func TestAddDedupesAndOrders(t *testing.T) {
	s := NewStore("")
	now := time.Now()
	a, _ := s.Add(env("g", body("e1", "dismissed", "phone", "a", "")), now)
	b, _ := s.Add(env("g", body("e1", "dismissed", "phone", "a", "")), now)
	c, _ := s.Add(env("g", body("e2", "dismissed", "phone", "a", "")), now)
	if a != b || c <= a {
		t.Fatalf("seq a=%d b=%d c=%d", a, b, c)
	}
	events, last, _ := s.After("g", 0)
	if len(events) != 2 || last != c {
		t.Fatalf("got %d events, last %d", len(events), last)
	}
	if _, err := s.Add(env("g", `not json`), now); err == nil {
		t.Fatal("accepted junk")
	}
}

func TestPruneKeepsLatestSettingsOnly(t *testing.T) {
	s := NewStore("")
	now := time.Now()
	s.Add(env("g", body("u1", "upsert", "phone", "a", "")), now)
	s.Add(env("g", body("u2", "upsert", "phone", "a", "")), now)
	s.Add(env("g", body("u3", "upsert", "phone", "b", "")), now)
	old := now.Add(-ringEventMaxAge - time.Hour)
	s.Groups["g"].Events = append(s.Groups["g"].Events, StoredEvent{Seq: 99, Env: env("g", body("r1", "dismissed", "phone", "a", "")), ReceivedAt: old})
	s.Add(env("g", body("u4", "upsert", "touch", "c", "")), now)

	var ids []string
	for _, e := range s.Groups["g"].Events {
		var p eventPeek
		json.Unmarshal([]byte(e.Env.Body), &p)
		ids = append(ids, p.ID)
	}
	if strings.Join(ids, ",") != "u2,u3,u4" {
		t.Fatalf("kept %v", ids)
	}
}

func TestLongPollWakesOnNewEvent(t *testing.T) {
	s := NewStore("")
	srv := httptest.NewServer((&Server{store: s, now: time.Now}).routes())
	defer srv.Close()

	done := make(chan int, 1)
	go func() {
		resp, err := http.Get(srv.URL + "/v1/groups/g/events?after=0&wait=10")
		if err != nil {
			done <- -1
			return
		}
		defer resp.Body.Close()
		var out struct{ Events []StoredEvent }
		json.NewDecoder(resp.Body).Decode(&out)
		done <- len(out.Events)
	}()

	time.Sleep(200 * time.Millisecond)
	start := time.Now()
	payload, _ := json.Marshal(env("g", body("e1", "dismissed", "phone", "a", "")))
	resp, err := http.Post(srv.URL+"/v1/groups/g/events", "application/json", strings.NewReader(string(payload)))
	if err != nil || resp.StatusCode != 200 {
		t.Fatalf("post: %v %v", err, resp)
	}
	select {
	case n := <-done:
		if n != 1 {
			t.Fatalf("long poll got %d events", n)
		}
		if time.Since(start) > time.Second {
			t.Fatal("long poll was slow")
		}
	case <-time.After(5 * time.Second):
		t.Fatal("long poll never returned")
	}
}

func TestRejectsWrongGroupInPath(t *testing.T) {
	srv := httptest.NewServer((&Server{store: NewStore(""), now: time.Now}).routes())
	defer srv.Close()
	payload, _ := json.Marshal(env("other", body("e1", "dismissed", "phone", "a", "")))
	resp, _ := http.Post(srv.URL+"/v1/groups/g/events", "application/json", strings.NewReader(string(payload)))
	if resp.StatusCode != http.StatusBadRequest {
		t.Fatalf("status %d", resp.StatusCode)
	}
}

func TestMissedAlarmWatchdog(t *testing.T) {
	s := NewStore("")
	due := time.Date(2026, 12, 4, 7, 0, 0, 0, time.Local)
	sched := fmt.Sprintf(`{"id":"s1","type":"schedule","deviceId":"touch","deviceName":"Touch","sentAt":1,"schedule":[{"syncId":"a","at":%d},{"syncId":"b","at":%d}]}`,
		due.UnixMilli(), due.UnixMilli())
	s.Add(env("g", sched), due.Add(-time.Hour))
	// Alarm "a" rang (20 s late); alarm "b" never did.
	ring := fmt.Sprintf(`{"id":"r1","type":"ringing","deviceId":"touch","syncId":"a","ringStartedAt":%d,"sentAt":1}`,
		due.Add(20*time.Second).UnixMilli())
	s.Add(env("g", ring), due.Add(20*time.Second))

	if got := s.CheckMissed(due.Add(30 * time.Second)); len(got) != 0 {
		t.Fatalf("alerted too early: %v", got)
	}
	got := s.CheckMissed(due.Add(2 * time.Minute))
	if len(got) != 1 || got[0].SyncID != "b" {
		t.Fatalf("alerts: %+v", got)
	}
	if again := s.CheckMissed(due.Add(3 * time.Minute)); len(again) != 0 {
		t.Fatal("alerted twice")
	}
}
