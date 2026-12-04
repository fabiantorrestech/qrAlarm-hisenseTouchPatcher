// qralarm-sync-server: a tiny relay for QRAlarm phone <-> Touch Lite sync.
//
// It stores signed messages and hands them to the other device (long polling). It can't read
// secrets or forge messages: devices sign everything with a key the server never sees. It also
// watches for missed alarms: if a device said an alarm would ring and it didn't report ringing,
// the server beeps and shows it on its status page.
//
// Usage: qralarm-sync-server [-addr :8787] [-data qralarm-sync.json] [-alert-cmd "..."]
package main

import (
	"context"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"html/template"
	"log"
	"net"
	"net/http"
	"os"
	"os/exec"
	"os/signal"
	"runtime"
	"sort"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"
)

const (
	maxBodyBytes      = 32 << 10
	maxGroups         = 32
	maxEventsPerGroup = 5000
	maxWaitSeconds    = 30
	ringEventMaxAge   = 48 * time.Hour
	sameRingWindow    = 3 * time.Minute
	missedGrace       = 90 * time.Second
	missedLookback    = 30 * time.Minute
)

// Envelope is what devices send. Body is the signed event JSON; the server only peeks at a few
// unsigned-irrelevant fields (type, ids, times) for pruning and the watchdog.
type Envelope struct {
	V     int    `json:"v"`
	Group string `json:"group"`
	Body  string `json:"body"`
	Sig   string `json:"sig"`
}

type StoredEvent struct {
	Seq        int64     `json:"seq"`
	Env        Envelope  `json:"env"`
	ReceivedAt time.Time `json:"receivedAt"`
}

// eventPeek holds the fields of an event body the server looks at.
type eventPeek struct {
	ID            string `json:"id"`
	DeviceID      string `json:"deviceId"`
	DeviceName    string `json:"deviceName"`
	Type          string `json:"type"`
	SyncID        string `json:"syncId"`
	RingStartedAt int64  `json:"ringStartedAt"`
	SentAt        int64  `json:"sentAt"`
	Schedule      []struct {
		SyncID string `json:"syncId"`
		At     int64  `json:"at"`
	} `json:"schedule"`
}

type Device struct {
	ID       string    `json:"id"`
	Name     string    `json:"name"`
	LastSeen time.Time `json:"lastSeen"`
	// Next rings this device announced: syncId -> epoch millis.
	Schedule map[string]int64 `json:"schedule"`
}

type Alert struct {
	At       time.Time `json:"at"`
	DeviceID string    `json:"deviceId"`
	Device   string    `json:"device"`
	SyncID   string    `json:"syncId"`
	DueAt    time.Time `json:"dueAt"`
}

type Group struct {
	Events  []StoredEvent      `json:"events"`
	Devices map[string]*Device `json:"devices"`
	// Rings reported: "deviceId|syncId" -> ring start times (epoch millis).
	Rings  map[string][]int64 `json:"rings"`
	Alerts []Alert            `json:"alerts"`
	// Alerts already raised: "deviceId|syncId|dueAt".
	Alerted map[string]bool `json:"alerted"`
}

type Store struct {
	mu      sync.Mutex
	NextSeq int64             `json:"nextSeq"`
	Groups  map[string]*Group `json:"groups"`
	changed chan struct{}     // closed and replaced on every new event (wakes long polls)
	dirty   bool
	path    string
}

func NewStore(path string) *Store {
	s := &Store{NextSeq: 1, Groups: map[string]*Group{}, changed: make(chan struct{}), path: path}
	if path == "" {
		return s
	}
	data, err := os.ReadFile(path)
	if err == nil {
		if err := json.Unmarshal(data, s); err != nil {
			log.Printf("ignoring unreadable %s: %v", path, err)
			s.NextSeq, s.Groups = 1, map[string]*Group{}
		}
	}
	for _, g := range s.Groups {
		g.ensureMaps()
	}
	return s
}

func (g *Group) ensureMaps() {
	if g.Devices == nil {
		g.Devices = map[string]*Device{}
	}
	if g.Rings == nil {
		g.Rings = map[string][]int64{}
	}
	if g.Alerted == nil {
		g.Alerted = map[string]bool{}
	}
}

var errFull = errors.New("too many groups")

// Add stores an envelope and returns its sequence number.
func (s *Store) Add(env Envelope, now time.Time) (int64, error) {
	var peek eventPeek
	if err := json.Unmarshal([]byte(env.Body), &peek); err != nil || peek.ID == "" || peek.Type == "" {
		return 0, errors.New("body is not a sync event")
	}

	s.mu.Lock()
	defer s.mu.Unlock()

	g := s.Groups[env.Group]
	if g == nil {
		if len(s.Groups) >= maxGroups {
			return 0, errFull
		}
		g = &Group{}
		g.ensureMaps()
		s.Groups[env.Group] = g
	}
	for _, e := range g.Events {
		if sameEventID(e, peek.ID) {
			return e.Seq, nil // retry of something we already have
		}
	}

	seq := s.NextSeq
	s.NextSeq++
	g.Events = append(g.Events, StoredEvent{Seq: seq, Env: env, ReceivedAt: now})

	if peek.DeviceID != "" {
		d := g.Devices[peek.DeviceID]
		if d == nil {
			d = &Device{ID: peek.DeviceID, Schedule: map[string]int64{}}
			g.Devices[peek.DeviceID] = d
		}
		d.LastSeen = now
		if peek.DeviceName != "" {
			d.Name = peek.DeviceName
		}
		switch peek.Type {
		case "schedule":
			d.Schedule = map[string]int64{}
			for _, r := range peek.Schedule {
				d.Schedule[r.SyncID] = r.At
			}
		case "ringing":
			key := peek.DeviceID + "|" + peek.SyncID
			g.Rings[key] = append(g.Rings[key], peek.RingStartedAt)
		}
	}

	g.prune(now)
	s.dirty = true
	close(s.changed)
	s.changed = make(chan struct{})
	return seq, nil
}

func sameEventID(e StoredEvent, id string) bool {
	// Cheap check before parsing: ids are UUIDs and appear verbatim in the body.
	if !strings.Contains(e.Env.Body, id) {
		return false
	}
	var p eventPeek
	return json.Unmarshal([]byte(e.Env.Body), &p) == nil && p.ID == id
}

// prune drops old ring traffic and superseded settings, keeping the store small.
func (g *Group) prune(now time.Time) {
	latestConfig := map[string]int64{} // syncId -> seq of the newest upsert/delete
	latestSchedule := map[string]int64{}
	var latestCodeSheet int64 = -1 // the shared code sheet (encrypted): only the newest matters
	peeks := make([]eventPeek, len(g.Events))
	for i, e := range g.Events {
		_ = json.Unmarshal([]byte(e.Env.Body), &peeks[i])
		switch peeks[i].Type {
		case "upsert", "delete":
			latestConfig[peeks[i].SyncID] = e.Seq
		case "schedule":
			latestSchedule[peeks[i].DeviceID] = e.Seq
		case "code_sheet":
			latestCodeSheet = e.Seq
		}
	}
	kept := g.Events[:0]
	for i, e := range g.Events {
		p := peeks[i]
		switch p.Type {
		case "upsert", "delete":
			if latestConfig[p.SyncID] != e.Seq {
				continue
			}
		case "schedule":
			if latestSchedule[p.DeviceID] != e.Seq {
				continue
			}
		case "code_sheet":
			if latestCodeSheet != e.Seq {
				continue
			}
		default:
			if now.Sub(e.ReceivedAt) > ringEventMaxAge {
				continue
			}
		}
		kept = append(kept, e)
	}
	if len(kept) > maxEventsPerGroup {
		kept = kept[len(kept)-maxEventsPerGroup:]
	}
	g.Events = kept

	cutoff := now.Add(-ringEventMaxAge).UnixMilli()
	for key, starts := range g.Rings {
		fresh := starts[:0]
		for _, t := range starts {
			if t >= cutoff {
				fresh = append(fresh, t)
			}
		}
		if len(fresh) == 0 {
			delete(g.Rings, key)
		} else {
			g.Rings[key] = fresh
		}
	}
	if len(g.Alerts) > 50 {
		g.Alerts = g.Alerts[len(g.Alerts)-50:]
	}
}

// After returns events with seq > after, the newest seq, and a channel closed on the next change.
func (s *Store) After(group string, after int64) ([]StoredEvent, int64, <-chan struct{}) {
	s.mu.Lock()
	defer s.mu.Unlock()
	var out []StoredEvent
	last := after
	if g := s.Groups[group]; g != nil {
		for _, e := range g.Events {
			if e.Seq > after {
				out = append(out, e)
			}
			if e.Seq > last {
				last = e.Seq
			}
		}
	}
	return out, last, s.changed
}

// CheckMissed raises an alert for every announced ring a device didn't report ringing for.
func (s *Store) CheckMissed(now time.Time) []Alert {
	s.mu.Lock()
	defer s.mu.Unlock()
	var raised []Alert
	nowMs := now.UnixMilli()
	for _, g := range s.Groups {
		for _, d := range g.Devices {
			for syncID, at := range d.Schedule {
				if nowMs < at+missedGrace.Milliseconds() || nowMs > at+missedLookback.Milliseconds() {
					continue
				}
				key := d.ID + "|" + syncID + "|" + strconv.FormatInt(at, 10)
				if g.Alerted[key] || rangNear(g.Rings[d.ID+"|"+syncID], at) {
					continue
				}
				g.Alerted[key] = true
				alert := Alert{At: now, DeviceID: d.ID, Device: d.Name, SyncID: syncID, DueAt: time.UnixMilli(at)}
				g.Alerts = append(g.Alerts, alert)
				raised = append(raised, alert)
				s.dirty = true
			}
		}
		for key := range g.Alerted {
			parts := strings.Split(key, "|")
			if t, err := strconv.ParseInt(parts[len(parts)-1], 10, 64); err == nil &&
				nowMs-t > ringEventMaxAge.Milliseconds() {
				delete(g.Alerted, key)
			}
		}
	}
	return raised
}

func rangNear(starts []int64, at int64) bool {
	for _, t := range starts {
		d := t - at
		if d < 0 {
			d = -d
		}
		if d <= sameRingWindow.Milliseconds() {
			return true
		}
	}
	return false
}

func (s *Store) SaveIfDirty() {
	s.mu.Lock()
	if !s.dirty || s.path == "" {
		s.mu.Unlock()
		return
	}
	data, err := json.Marshal(s)
	s.dirty = false
	s.mu.Unlock()
	if err != nil {
		log.Printf("save: %v", err)
		return
	}
	tmp := s.path + ".tmp"
	if err := os.WriteFile(tmp, data, 0o600); err == nil {
		err = os.Rename(tmp, s.path)
		if err != nil {
			log.Printf("save: %v", err)
		}
	} else {
		log.Printf("save: %v", err)
	}
}

// ---------------------------------------------------------------- HTTP

type Server struct {
	store *Store
	now   func() time.Time
}

func (srv *Server) routes() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("/v1/groups/", srv.handleEvents)
	mux.HandleFunc("/healthz", func(w http.ResponseWriter, r *http.Request) { fmt.Fprintln(w, "ok") })
	mux.HandleFunc("/", srv.handleStatus)
	return mux
}

func (srv *Server) handleEvents(w http.ResponseWriter, r *http.Request) {
	// /v1/groups/{group}/events
	rest := strings.TrimPrefix(r.URL.Path, "/v1/groups/")
	group, tail, ok := strings.Cut(rest, "/")
	if !ok || tail != "events" || group == "" || len(group) > 64 {
		http.NotFound(w, r)
		return
	}
	switch r.Method {
	case http.MethodPost:
		var env Envelope
		if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, maxBodyBytes)).Decode(&env); err != nil {
			http.Error(w, "bad json", http.StatusBadRequest)
			return
		}
		if env.V != 1 || env.Group != group || env.Body == "" || env.Sig == "" {
			http.Error(w, "bad envelope", http.StatusBadRequest)
			return
		}
		seq, err := srv.store.Add(env, srv.now())
		if err != nil {
			http.Error(w, err.Error(), http.StatusBadRequest)
			return
		}
		writeJSON(w, map[string]int64{"seq": seq})

	case http.MethodGet:
		after, _ := strconv.ParseInt(r.URL.Query().Get("after"), 10, 64)
		wait, _ := strconv.Atoi(r.URL.Query().Get("wait"))
		if wait < 0 {
			wait = 0
		}
		if wait > maxWaitSeconds {
			wait = maxWaitSeconds
		}
		deadline := time.NewTimer(time.Duration(wait) * time.Second)
		defer deadline.Stop()
		for {
			events, last, changed := srv.store.After(group, after)
			if len(events) > 0 || wait == 0 {
				writeJSON(w, map[string]any{"events": nonNil(events), "last": last})
				return
			}
			select {
			case <-changed:
			case <-deadline.C:
				writeJSON(w, map[string]any{"events": []StoredEvent{}, "last": last})
				return
			case <-r.Context().Done():
				return
			}
		}
	default:
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
	}
}

func nonNil(events []StoredEvent) []StoredEvent {
	if events == nil {
		return []StoredEvent{}
	}
	return events
}

func writeJSON(w http.ResponseWriter, v any) {
	w.Header().Set("Content-Type", "application/json")
	_ = json.NewEncoder(w).Encode(v)
}

var statusPage = template.Must(template.New("status").Funcs(template.FuncMap{
	"short": func(s string) string {
		if len(s) > 6 {
			return s[:6]
		}
		return s
	},
	"ms": func(ms int64) string { return time.UnixMilli(ms).Format("Mon 15:04") },
	"ago": func(t time.Time) string {
		if t.IsZero() {
			return "never"
		}
		return time.Since(t).Round(time.Second).String() + " ago"
	},
}).Parse(`<!doctype html><html><head><meta charset="utf-8"><meta http-equiv="refresh" content="30">
<meta name="viewport" content="width=device-width,initial-scale=1"><title>QRAlarm sync</title>
<style>body{font-family:system-ui,sans-serif;max-width:46rem;margin:2rem auto;padding:0 1rem}
.alert{background:#fee;border:2px solid #c00;padding:.5rem 1rem;margin:.5rem 0}td,th{padding:.2rem .6rem;text-align:left}</style>
</head><body><h1>QRAlarm sync server</h1>
{{if not .Groups}}<p>No devices yet. Enter <b>{{.URL}}</b> as the home server in the app (Menu → Device setup → Sync).</p>{{end}}
{{range $id, $g := .Groups}}<h2>Group {{short $id}}</h2>
{{range $g.Alerts}}<div class="alert">⚠ <b>{{.Device}}</b> didn't ring for an alarm due {{.DueAt.Format "Mon 15:04"}} (noticed {{.At.Format "15:04"}})</div>{{end}}
<table><tr><th>Device</th><th>Last seen</th><th>Next rings</th></tr>
{{range $g.Devices}}<tr><td>{{.Name}}</td><td>{{ago .LastSeen}}</td><td>{{range $s, $at := .Schedule}}{{ms $at}} {{end}}</td></tr>{{end}}
</table><p>{{len $g.Events}} stored messages.</p>{{end}}
</body></html>`))

func (srv *Server) handleStatus(w http.ResponseWriter, r *http.Request) {
	if r.URL.Path != "/" {
		http.NotFound(w, r)
		return
	}
	srv.store.mu.Lock()
	defer srv.store.mu.Unlock()
	w.Header().Set("Content-Type", "text/html; charset=utf-8")
	_ = statusPage.Execute(w, map[string]any{"Groups": srv.store.Groups, "URL": "http://" + r.Host})
}

// ---------------------------------------------------------------- main

func lanURLs(port string) []string {
	var urls []string
	addrs, _ := net.InterfaceAddrs()
	for _, a := range addrs {
		ipnet, ok := a.(*net.IPNet)
		if !ok || ipnet.IP.IsLoopback() || ipnet.IP.To4() == nil {
			continue
		}
		urls = append(urls, "http://"+ipnet.IP.String()+":"+port)
	}
	sort.Strings(urls)
	return urls
}

func raiseAlert(a Alert, alertCmd string) {
	log.Printf("MISSED ALARM: %q didn't report ringing for the alarm due %s", a.Device, a.DueAt.Format("Mon 15:04"))
	fmt.Print(strings.Repeat("\a", 5))
	if alertCmd == "" {
		return
	}
	var cmd *exec.Cmd
	if runtime.GOOS == "windows" {
		cmd = exec.Command("cmd", "/C", alertCmd)
	} else {
		cmd = exec.Command("sh", "-c", alertCmd)
	}
	cmd.Env = append(os.Environ(), "QRALARM_DEVICE="+a.Device, "QRALARM_DUE="+a.DueAt.Format(time.RFC3339))
	if err := cmd.Start(); err != nil {
		log.Printf("alert command: %v", err)
		return
	}
	go func() { _ = cmd.Wait() }()
}

func main() {
	addr := flag.String("addr", ":8787", "listen address")
	dataPath := flag.String("data", "qralarm-sync.json", "where messages are kept between restarts (empty = memory only)")
	alertCmd := flag.String("alert-cmd", "", "command run when a device misses an alarm (e.g. play a sound)")
	flag.Parse()

	store := NewStore(*dataPath)
	srv := &Server{store: store, now: time.Now}
	httpServer := &http.Server{
		Addr:              *addr,
		Handler:           srv.routes(),
		ReadHeaderTimeout: 10 * time.Second,
		WriteTimeout:      (maxWaitSeconds + 15) * time.Second,
	}

	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()

	go func() {
		ticker := time.NewTicker(15 * time.Second)
		defer ticker.Stop()
		for {
			select {
			case <-ctx.Done():
				return
			case now := <-ticker.C:
				for _, a := range store.CheckMissed(now) {
					raiseAlert(a, *alertCmd)
				}
				store.SaveIfDirty()
			}
		}
	}()

	_, port, _ := net.SplitHostPort(*addr)
	log.Printf("QRAlarm sync server listening on %s", *addr)
	for _, u := range lanURLs(port) {
		log.Printf("  enter this as the home server in the app: %s", u)
	}

	go func() {
		<-ctx.Done()
		shutdown, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		_ = httpServer.Shutdown(shutdown)
	}()
	if err := httpServer.ListenAndServe(); err != nil && !errors.Is(err, http.ErrServerClosed) {
		log.Fatal(err)
	}
	store.SaveIfDirty()
}
