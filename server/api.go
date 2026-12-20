package main

import (
	"bytes"
	"context"
	"crypto/sha256"
	"embed"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"io/fs"
	"log"
	"net/http"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/coder/websocket"
)

//go:embed static
var staticFS embed.FS

// Version is the server version reported by /api/health.
const Version = "1.9.0"

const maxMemoryBytes = 64 << 20

// Server wires the HTTP API, WebSockets, dashboard and AI gateway.
type Server struct {
	cfg     Config
	db      *Store
	hub     *Hub
	kb      *KB
	tg      Messenger
	world   *World
	loc     *time.Location
	emb     *Bodies
	embOnce sync.Once
	httpc   *http.Client
}

func writeJSON(w http.ResponseWriter, code int, v any) {
	w.Header().Set("content-type", "application/json; charset=utf-8")
	w.WriteHeader(code)
	_ = json.NewEncoder(w).Encode(v)
}

func fail(w http.ResponseWriter, code int, msg string) {
	writeJSON(w, code, map[string]any{"detail": msg})
}

func (s *Server) tokenOK(tok string) bool {
	_, ok := s.resolveToken(tok)
	return ok
}

// bearer reads the token from the Authorization header. Tokens in URLs are not accepted, because proxies,
// tunnels and browsers write URLs to logs and history.
func bearer(r *http.Request) string {
	if h := r.Header.Get("authorization"); len(h) > 7 && strings.EqualFold(h[:7], "bearer ") {
		return strings.TrimSpace(h[7:])
	}
	return ""
}

// wsToken also accepts a token offered as the WebSocket subprotocol "bearer.<token>", because browsers cannot
// set headers on a WebSocket; the dashboard offers ["huzro", "bearer.<token>"] and the server selects "huzro".
func wsToken(r *http.Request) string {
	if t := bearer(r); t != "" {
		return t
	}
	for _, p := range strings.Split(r.Header.Get("sec-websocket-protocol"), ",") {
		if p = strings.TrimSpace(p); strings.HasPrefix(p, "bearer.") {
			return strings.TrimPrefix(p, "bearer.")
		}
	}
	return ""
}

// authenticate resolves a token for a request, limiting failed attempts to 30 per minute per client.
func (s *Server) authenticate(w http.ResponseWriter, r *http.Request, tok string) (Account, bool) {
	ip := s.clientIP(r)
	if guard.count("authfail:"+ip, time.Minute) >= 30 {
		w.Header().Set("retry-after", "60")
		fail(w, 429, "too many failed attempts; try again in a minute")
		return Account{}, false
	}
	acct, ok := s.resolveToken(tok)
	if !ok {
		guard.allow("authfail:"+ip, 1<<30, time.Minute)
		time.Sleep(150 * time.Millisecond)
		fail(w, 401, "wrong token")
		return Account{}, false
	}
	return acct, true
}

// auth accepts the owner token or a buyer token and puts the account on the request.
func (s *Server) auth(next http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		acct, ok := s.authenticate(w, r, bearer(r))
		if !ok {
			return
		}
		if acct.Scope != "" && !scopeAllows(acct.Scope, r) {
			fail(w, 403, "this device may not do that (role: "+acct.Scope+")")
			return
		}
		if acct.Scope != "" && !s.deviceProof(w, r, acct) {
			return
		}
		next(w, withAccount(r, acct))
	}
}

// ownerOnly is auth plus "must be the owner" (admin and Digital World management).
func (s *Server) ownerOnly(next http.HandlerFunc) http.HandlerFunc {
	return s.auth(func(w http.ResponseWriter, r *http.Request) {
		if !acctOf(r).Owner() {
			fail(w, 403, "owner only")
			return
		}
		next(w, r)
	})
}

func readJSON(r *http.Request, limit int64, v any) error {
	dec := json.NewDecoder(io.LimitReader(r.Body, limit))
	dec.UseNumber()
	return dec.Decode(v)
}

func intParam(r *http.Request, key string, def, max int) int {
	n, err := strconv.Atoi(r.URL.Query().Get(key))
	if err != nil || n <= 0 {
		n = def
	}
	if n > max {
		n = max
	}
	return n
}

func pathID(r *http.Request, key string) (int64, bool) {
	n, err := strconv.ParseInt(r.PathValue(key), 10, 64)
	return n, err == nil
}

// Routes builds the HTTP handler. Every /api/... route is also reachable as /api/v1/...,
// so future versions can add /api/v2 without breaking phones that already use v1.
func (s *Server) Routes() http.Handler {
	m := http.NewServeMux()
	a, o := s.auth, s.ownerOnly

	static, _ := fs.Sub(staticFS, "static")
	m.Handle("GET /static/", http.StripPrefix("/static/", http.FileServerFS(static)))
	m.HandleFunc("GET /{$}", func(w http.ResponseWriter, r *http.Request) {
		b, _ := staticFS.ReadFile("static/index.html")
		w.Header().Set("content-type", "text/html; charset=utf-8")
		w.Header().Set("x-frame-options", "DENY")
		w.Header().Set("referrer-policy", "no-referrer")
		_, _ = w.Write(b)
	})
	m.HandleFunc("GET /healthz", func(w http.ResponseWriter, r *http.Request) { writeJSON(w, 200, map[string]any{"ok": true}) })

	m.HandleFunc("GET /api/health", a(func(w http.ResponseWriter, r *http.Request) {
		writeJSON(w, 200, map[string]any{"ok": true, "version": Version, "server": "huzro", "api": "v1",
			"devices": s.hub.Online(acctOf(r).ID), "brain": s.cfg.BrainMode, "telegram": s.tg != nil})
	}))

	// phones
	m.HandleFunc("GET /api/devices", a(func(w http.ResponseWriter, r *http.Request) {
		rows, _ := s.db.Query(`SELECT * FROM devices WHERE account_id=? ORDER BY last_seen DESC`, acctOf(r).ID)
		out := []map[string]any{}
		for _, d := range rows {
			key := str(d["name"])
			st := s.hub.Status(key)
			if st == nil {
				_ = json.Unmarshal([]byte(str(d["status"])), &st)
			}
			out = append(out, map[string]any{"name": devName(key), "online": s.hub.IsOnline(key), "last_seen": d["last_seen"], "status": orEmpty(st)})
		}
		writeJSON(w, 200, out)
	}))
	m.HandleFunc("POST /api/devices/{name}/command", a(func(w http.ResponseWriter, r *http.Request) {
		var c struct {
			Type  string `json:"type"`
			On    *bool  `json:"on"`
			Name  string `json:"name"`
			Input string `json:"input"`
		}
		if readJSON(r, 1<<16, &c) != nil {
			fail(w, 400, "bad body")
			return
		}
		switch c.Type {
		case "stop", "pause", "resume", "record", "autopilot", "learn", "skill":
		default:
			fail(w, 400, "unknown command")
			return
		}
		msg := map[string]any{"type": c.Type}
		if c.On != nil {
			msg["on"] = *c.On
		}
		if c.Type == "skill" {
			msg["name"], msg["input"] = c.Name, c.Input
		}
		writeJSON(w, 200, map[string]any{"sent": s.hub.Send(devKey(acctOf(r).ID, r.PathValue("name")), msg)})
	}))
	m.HandleFunc("POST /api/devices/{name}/screenshot", a(func(w http.ResponseWriter, r *http.Request) {
		b64 := s.hub.RequestScreenshot(devKey(acctOf(r).ID, r.PathValue("name")), 15*time.Second)
		if b64 == "" {
			fail(w, 504, "phone did not respond / offline")
			return
		}
		writeJSON(w, 200, map[string]any{"b64": b64})
	}))

	// tasks
	m.HandleFunc("GET /api/tasks", a(func(w http.ResponseWriter, r *http.Request) {
		rows, _ := s.db.Query(`SELECT * FROM tasks WHERE account_id=? ORDER BY id DESC LIMIT ?`, acctOf(r).ID, intParam(r, "limit", 50, 500))
		writeJSON(w, 200, plainDevices(rows))
	}))
	m.HandleFunc("POST /api/tasks", a(func(w http.ResponseWriter, r *http.Request) {
		var t struct{ Goal, Device string }
		if readJSON(r, 1<<16, &t) != nil || strings.TrimSpace(t.Goal) == "" {
			fail(w, 400, "goal is empty")
			return
		}
		id := s.hub.CreateTask(acctOf(r).ID, strings.TrimSpace(t.Goal), t.Device, "dashboard")
		writeJSON(w, 200, orEmpty(plainDevice(s.db.One(`SELECT * FROM tasks WHERE id=?`, id))))
	}))
	m.HandleFunc("GET /api/tasks/{id}", a(func(w http.ResponseWriter, r *http.Request) {
		id, _ := pathID(r, "id")
		row := s.db.One(`SELECT * FROM tasks WHERE id=? AND account_id=?`, id, acctOf(r).ID)
		if row == nil {
			fail(w, 404, "not found")
			return
		}
		writeJSON(w, 200, plainDevice(row))
	}))

	// schedules
	m.HandleFunc("GET /api/schedules", a(func(w http.ResponseWriter, r *http.Request) {
		rows, _ := s.db.Query(`SELECT * FROM schedules WHERE account_id=? ORDER BY id`, acctOf(r).ID)
		writeJSON(w, 200, rows)
	}))
	m.HandleFunc("POST /api/schedules", a(func(w http.ResponseWriter, r *http.Request) {
		sc := struct {
			Goal        string  `json:"goal"`
			Kind        string  `json:"kind"`
			Time        string  `json:"time"`
			Days        string  `json:"days"`
			RunAt       float64 `json:"run_at"`
			IntervalMin int     `json:"interval_min"`
			Device      string  `json:"device"`
			Enabled     *bool   `json:"enabled"`
		}{Kind: "daily"}
		if readJSON(r, 1<<16, &sc) != nil || strings.TrimSpace(sc.Goal) == "" {
			fail(w, 400, "bad schedule")
			return
		}
		if sc.Kind != "daily" && sc.Kind != "once" && sc.Kind != "interval" {
			fail(w, 400, "kind must be daily/once/interval")
			return
		}
		en := 1
		if sc.Enabled != nil && !*sc.Enabled {
			en = 0
		}
		id, _ := s.db.Exec(`INSERT INTO schedules(device,goal,kind,time,days,run_at,interval_min,enabled,account_id) VALUES(?,?,?,?,?,?,?,?,?)`,
			strings.ReplaceAll(sc.Device, "/", ""), sc.Goal, sc.Kind, sc.Time, sc.Days, sc.RunAt, sc.IntervalMin, en, acctOf(r).ID)
		writeJSON(w, 200, orEmpty(s.db.One(`SELECT * FROM schedules WHERE id=?`, id)))
	}))
	m.HandleFunc("PATCH /api/schedules/{id}", a(func(w http.ResponseWriter, r *http.Request) {
		id, _ := pathID(r, "id")
		var b struct {
			Enabled *bool `json:"enabled"`
		}
		_ = readJSON(r, 1<<12, &b)
		if b.Enabled != nil {
			v := 0
			if *b.Enabled {
				v = 1
			}
			_, _ = s.db.Exec(`UPDATE schedules SET enabled=? WHERE id=? AND account_id=?`, v, id, acctOf(r).ID)
		}
		writeJSON(w, 200, orEmpty(s.db.One(`SELECT * FROM schedules WHERE id=? AND account_id=?`, id, acctOf(r).ID)))
	}))
	m.HandleFunc("DELETE /api/schedules/{id}", a(func(w http.ResponseWriter, r *http.Request) {
		id, _ := pathID(r, "id")
		_, _ = s.db.Exec(`DELETE FROM schedules WHERE id=? AND account_id=?`, id, acctOf(r).ID)
		writeJSON(w, 200, map[string]any{"deleted": id})
	}))

	// approvals & questions
	m.HandleFunc("GET /api/approvals", a(func(w http.ResponseWriter, r *http.Request) { writeJSON(w, 200, s.hub.Approvals(acctOf(r).ID)) }))
	m.HandleFunc("GET /api/approvals/recent", a(func(w http.ResponseWriter, r *http.Request) { writeJSON(w, 200, s.hub.Recent(acctOf(r).ID)) }))
	m.HandleFunc("POST /api/approvals/{id}", a(func(w http.ResponseWriter, r *http.Request) {
		var b struct {
			Ok   *bool
			Hash string
			Text string
		}
		if readJSON(r, 1<<14, &b) != nil || b.Ok == nil {
			fail(w, 400, "send {\"ok\": true|false, \"hash\": \"…\"} (and \"text\" for an edited reply)")
			return
		}
		acct := acctOf(r)
		// A device must send back the hash of what it showed, so an approval cannot be applied to changed content.
		if acct.Scope != "" && b.Hash == "" {
			fail(w, 400, "hash required")
			return
		}
		sent, err := s.hub.AnswerApprovalHash(acct.ID, r.PathValue("id"), *b.Ok, b.Hash, b.Text)
		if err == nil {
			by := "dashboard"
			if acct.Scope != "" {
				by = "phone"
			}
			s.hub.RecentBy(acct.ID, r.PathValue("id"), by)
		}
		if errors.Is(err, errNotEditable) {
			fail(w, 400, err.Error())
			return
		}
		if errors.Is(err, errNoApproval) {
			fail(w, 404, err.Error())
			return
		}
		if err != nil {
			fail(w, 409, err.Error())
			return
		}
		writeJSON(w, 200, map[string]any{"sent": sent})
	}))
	m.HandleFunc("GET /api/questions", a(func(w http.ResponseWriter, r *http.Request) { writeJSON(w, 200, s.hub.Questions(acctOf(r).ID)) }))
	m.HandleFunc("POST /api/questions/{device}", a(func(w http.ResponseWriter, r *http.Request) {
		var b struct{ Text string }
		_ = readJSON(r, 1<<16, &b)
		writeJSON(w, 200, map[string]any{"sent": s.hub.AnswerQuestion(devKey(acctOf(r).ID, r.PathValue("device")), b.Text)})
	}))

	// logs & reports
	m.HandleFunc("GET /api/events", a(func(w http.ResponseWriter, r *http.Request) {
		q := r.URL.Query()
		sqlq, args := "SELECT * FROM events WHERE account_id=?", []any{acctOf(r).ID}
		if day := q.Get("day"); day != "" {
			t, err := time.ParseInLocation("2006-01-02", day, s.loc)
			if err != nil {
				fail(w, 400, "day must be YYYY-MM-DD")
				return
			}
			start := float64(t.Unix())
			sqlq += " AND at>=? AND at<?"
			args = append(args, start, start+86400)
		}
		if v := q.Get("src"); v != "" {
			sqlq += " AND src=?"
			args = append(args, v)
		}
		if v := q.Get("device"); v != "" {
			sqlq += " AND device=?"
			args = append(args, devKey(acctOf(r).ID, v))
		}
		if v := q.Get("q"); v != "" {
			like := "%" + v + "%"
			sqlq += " AND (label LIKE ? OR text LIKE ? OR pkg LIKE ? OR meta LIKE ?)"
			args = append(args, like, like, like, like)
		}
		sqlq += " ORDER BY at DESC LIMIT ?"
		args = append(args, intParam(r, "limit", 300, 2000))
		rows, _ := s.db.Query(sqlq, args...)
		writeJSON(w, 200, plainDevices(rows))
	}))
	m.HandleFunc("GET /api/reports", a(func(w http.ResponseWriter, r *http.Request) {
		rows, _ := s.db.Query(`SELECT * FROM reports WHERE account_id=? ORDER BY id DESC LIMIT ?`, acctOf(r).ID, intParam(r, "limit", 100, 1000))
		writeJSON(w, 200, plainDevices(rows))
	}))
	m.HandleFunc("GET /api/analytics/summary", a(func(w http.ResponseWriter, r *http.Request) {
		week, ac := now()-7*86400, acctOf(r).ID
		group := func(q string, key string, args ...any) map[string]any {
			out := map[string]any{}
			rows, _ := s.db.Query(q, args...)
			for _, x := range rows {
				out[str(x[key])] = x["n"]
			}
			return out
		}
		rep := s.db.One(`SELECT COUNT(*) n FROM reports WHERE at>=? AND account_id=?`, week, ac)
		writeJSON(w, 200, map[string]any{
			"tasks":            group(`SELECT status, COUNT(*) n FROM tasks WHERE account_id=? GROUP BY status`, "status", ac),
			"events_7d":        group(`SELECT kind, COUNT(*) n FROM events WHERE at>=? AND account_id=? GROUP BY kind`, "kind", week, ac),
			"events_by_src_7d": group(`SELECT src, COUNT(*) n FROM events WHERE at>=? AND account_id=? GROUP BY src`, "src", week, ac),
			"reports_7d":       rep["n"],
			"devices_online":   len(s.hub.Online(ac)),
		})
	}))

	// knowledge base
	m.HandleFunc("POST /api/kb/upload", a(func(w http.ResponseWriter, r *http.Request) {
		r.Body = http.MaxBytesReader(w, r.Body, 21<<20)
		if err := r.ParseMultipartForm(8 << 20); err != nil {
			fail(w, 413, "max 20 MB")
			return
		}
		f, hdr, err := r.FormFile("file")
		if err != nil {
			fail(w, 400, "file missing")
			return
		}
		defer f.Close()
		data, err := io.ReadAll(io.LimitReader(f, 20<<20+1))
		if err != nil || len(data) > 20<<20 {
			fail(w, 413, "max 20 MB")
			return
		}
		name := hdr.Filename
		if name == "" {
			name = "document.txt"
		}
		ac := acctOf(r).ID
		if ac != ownerID {
			if n := len(s.kb.Docs(ac)); n >= maxKBDocs {
				fail(w, 413, fmt.Sprintf("this account already has %d knowledge-base documents", n))
				return
			}
		}
		if s.overQuota(ac, len(data)) {
			fail(w, 413, "storage quota of this account is full")
			return
		}
		writeJSON(w, 200, s.kb.Add(ac, name, data))
	}))
	m.HandleFunc("GET /api/kb", a(func(w http.ResponseWriter, r *http.Request) { writeJSON(w, 200, s.kb.Docs(acctOf(r).ID)) }))
	m.HandleFunc("DELETE /api/kb/{id}", a(func(w http.ResponseWriter, r *http.Request) {
		id, _ := pathID(r, "id")
		s.kb.Delete(acctOf(r).ID, id)
		writeJSON(w, 200, map[string]any{"deleted": id})
	}))
	m.HandleFunc("POST /api/kb/search", a(func(w http.ResponseWriter, r *http.Request) {
		b := struct {
			Q string `json:"q"`
			K int    `json:"k"`
		}{K: 3}
		_ = readJSON(r, 1<<16, &b)
		if b.K < 1 {
			b.K = 1
		}
		if b.K > 10 {
			b.K = 10
		}
		writeJSON(w, 200, map[string]any{"results": s.kb.Search(acctOf(r).ID, b.Q, b.K)})
	}))

	// Legacy anchors: the phone publishes the hash of its newest signed identity record here, so that a vault
	// rolled back on the phone can be detected. Append-only: versions must increase.
	m.HandleFunc("POST /api/legacy/anchor", a(func(w http.ResponseWriter, r *http.Request) {
		var b struct {
			Version int    `json:"version"`
			Hash    string `json:"hash"`
		}
		if err := readJSON(r, 1<<12, &b); err != nil || b.Version < 1 || len(b.Hash) != 64 || strings.Trim(b.Hash, "0123456789abcdef") != "" {
			fail(w, 400, "version and a 64-character hex hash are required")
			return
		}
		ac := acctOf(r).ID
		if last := s.db.One(`SELECT version FROM legacy_anchors WHERE account_id=? ORDER BY version DESC LIMIT 1`, ac); last != nil {
			if v, _ := num(last["version"]); int(v) >= b.Version {
				fail(w, 409, fmt.Sprintf("anchor v%d already recorded; versions only go forward", int(v)))
				return
			}
		}
		_, _ = s.db.Exec(`INSERT INTO legacy_anchors(account_id,version,hash,at) VALUES(?,?,?,?)`, ac, b.Version, b.Hash, now())
		writeJSON(w, 200, map[string]any{"ok": true})
	}))
	m.HandleFunc("GET /api/legacy/anchor", a(func(w http.ResponseWriter, r *http.Request) {
		row := s.db.One(`SELECT version, hash, at FROM legacy_anchors WHERE account_id=? ORDER BY version DESC LIMIT 1`, acctOf(r).ID)
		if row == nil {
			fail(w, 404, "no anchor yet")
			return
		}
		writeJSON(w, 200, row)
	}))

	// memory stored on the server ("store memory in the AI")
	m.HandleFunc("POST /api/memory/push", a(s.memoryPush))
	m.HandleFunc("GET /api/memory/pull", a(func(w http.ResponseWriter, r *http.Request) {
		row := s.db.One(`SELECT body FROM memory_snapshots WHERE account_id=? ORDER BY id DESC LIMIT 1`, acctOf(r).ID)
		if row == nil {
			fail(w, 404, "no memory stored yet")
			return
		}
		plain, err := s.openMemory(str(row["body"]))
		if err != nil {
			fail(w, 500, "stored memory could not be decrypted")
			return
		}
		w.Header().Set("content-type", "application/json; charset=utf-8")
		_, _ = io.WriteString(w, plain)
	}))
	m.HandleFunc("GET /api/memory/history", a(func(w http.ResponseWriter, r *http.Request) {
		rows, _ := s.db.Query(`SELECT id, device, at, bytes, sha256 FROM memory_snapshots WHERE account_id=? ORDER BY id DESC LIMIT 30`, acctOf(r).ID)
		writeJSON(w, 200, plainDevices(rows))
	}))

	// AI gateway (OpenAI-compatible). Buyers use it only when MEMBER_AI=on, because it spends the owner's AI quota.
	ai := func(h http.HandlerFunc) http.HandlerFunc {
		return a(func(w http.ResponseWriter, r *http.Request) {
			if !acctOf(r).Owner() && !s.cfg.MemberAI {
				fail(w, 503, "AI brain on this server is not shared with buyers")
				return
			}
			if !s.memberAIAllowed(acctOf(r).ID) {
				fail(w, 429, "daily AI limit of this account reached")
				return
			}
			h(w, r)
		})
	}
	m.HandleFunc("GET /v1/models", ai(s.models))
	m.HandleFunc("POST /v1/chat/completions", ai(s.chat))

	s.worldRoutes(m, a, o)
	s.accountRoutes(m, a, o)
	s.sessionRoutes(m, a)
	s.policyRoutes(m, a)
	for _, f := range extraRoutes {
		f(s, m, a, o)
	}
	s.embodimentRoutes(m, a)
	s.waitlistRoutes(m, o)
	s.residentChatRoutes(m)

	// WebSockets

	m.HandleFunc("GET /ws/device", s.wsDevice)
	m.HandleFunc("GET /ws/dashboard", s.wsDashboard)

	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if strings.HasPrefix(r.URL.Path, "/api/v1/") {
			r.URL.Path = "/api/" + strings.TrimPrefix(r.URL.Path, "/api/v1/")
		}
		w.Header().Set("x-content-type-options", "nosniff")
		w.Header().Set("x-frame-options", "DENY")
		w.Header().Set("referrer-policy", "no-referrer")
		// Script and connections stay on this origin, so injected script cannot send a token elsewhere.
		w.Header().Set("content-security-policy", "default-src 'self'; script-src 'self' 'unsafe-inline'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; connect-src 'self'; font-src 'self'; object-src 'none'; base-uri 'none'; frame-ancestors 'none'; form-action 'self'")
		m.ServeHTTP(w, r)
	})
}

func (s *Server) memoryPush(w http.ResponseWriter, r *http.Request) {
	body, err := io.ReadAll(io.LimitReader(r.Body, maxMemoryBytes+1))
	if err != nil {
		fail(w, 400, "read failed")
		return
	}
	if len(body) > maxMemoryBytes {
		fail(w, 413, "memory export is larger than 64 MB")
		return
	}
	if !json.Valid(body) {
		fail(w, 400, "memory export must be JSON")
		return
	}
	sum := sha256.Sum256(body)
	h := hex.EncodeToString(sum[:])
	ac := acctOf(r).ID
	if last := s.db.One(`SELECT sha256 FROM memory_snapshots WHERE account_id=? ORDER BY id DESC LIMIT 1`, ac); last != nil && str(last["sha256"]) == h {
		writeJSON(w, 200, map[string]any{"ok": true, "unchanged": true, "sha256": h})
		return
	}
	if s.overQuota(ac, len(body)) {
		fail(w, 413, "storage quota of this account is full")
		return
	}
	stored, err := s.sealMemory(body)
	if err != nil {
		fail(w, 500, "could not store memory")
		return
	}
	device := devKey(ac, strings.ReplaceAll(r.URL.Query().Get("device"), "/", ""))
	id, err := s.db.Exec(`INSERT INTO memory_snapshots(device,at,bytes,sha256,body,account_id) VALUES(?,?,?,?,?,?)`, device, now(), len(body), h, stored, ac)
	if err != nil {
		fail(w, 500, "could not store memory")
		return
	}
	// keep the 30 most recent snapshots of this account
	_, _ = s.db.Exec(`DELETE FROM memory_snapshots WHERE account_id=? AND id NOT IN (SELECT id FROM memory_snapshots WHERE account_id=? ORDER BY id DESC LIMIT 30)`, ac, ac)
	if s.world != nil && ac == ownerID {
		s.world.OwnerPreserved(int64(len(body)))
	}
	writeJSON(w, 200, map[string]any{"ok": true, "id": id, "bytes": len(body), "sha256": h})
}

func hasImage(body map[string]any) bool {
	msgs, _ := body["messages"].([]any)
	for _, m := range msgs {
		mm, _ := m.(map[string]any)
		parts, _ := mm["content"].([]any)
		for _, p := range parts {
			if pm, _ := p.(map[string]any); pm != nil && str(pm["type"]) == "image_url" {
				return true
			}
		}
	}
	return false
}

func (s *Server) models(w http.ResponseWriter, r *http.Request) {
	names := []string{"auto"}
	get := func(url, key string) map[string]any {
		ctx, cancel := context.WithTimeout(r.Context(), 15*time.Second)
		defer cancel()
		req, _ := http.NewRequestWithContext(ctx, "GET", url, nil)
		if key != "" {
			req.Header.Set("authorization", "Bearer "+key)
		}
		resp, err := s.httpc.Do(req)
		if err != nil {
			return nil
		}
		defer resp.Body.Close()
		var out map[string]any
		_ = json.NewDecoder(io.LimitReader(resp.Body, 4<<20)).Decode(&out)
		return out
	}
	switch s.cfg.BrainMode {
	case "ollama":
		if o := get(strings.TrimRight(s.cfg.OllamaURL, "/")+"/api/tags", ""); o != nil {
			ms, _ := o["models"].([]any)
			for _, m := range ms {
				if mm, _ := m.(map[string]any); mm != nil {
					names = append(names, str(mm["name"]))
				}
			}
		}
	case "upstream":
		if s.cfg.UpstreamURL != "" {
			if o := get(s.cfg.UpstreamURL+"/models", s.cfg.UpstreamKey); o != nil {
				ms, _ := o["data"].([]any)
				for _, m := range ms {
					if mm, _ := m.(map[string]any); mm != nil {
						names = append(names, str(mm["id"]))
					}
				}
			}
		}
	}
	data := []map[string]any{}
	for _, n := range names {
		data = append(data, map[string]any{"id": n, "object": "model"})
	}
	writeJSON(w, 200, map[string]any{"object": "list", "data": data})
}

func (s *Server) chat(w http.ResponseWriter, r *http.Request) {
	var body map[string]any
	if err := readJSON(r, 32<<20, &body); err != nil {
		fail(w, 400, "bad JSON")
		return
	}
	model := str(body["model"])
	auto := model == "" || model == "auto" || !acctOf(r).Owner() // buyers always get the owner's configured model
	var url, key string
	switch {
	case s.cfg.BrainMode == "ollama":
		if auto {
			if hasImage(body) {
				body["model"] = s.cfg.VisionModel
			} else {
				body["model"] = s.cfg.DefaultModel
			}
		}
		url = strings.TrimRight(s.cfg.OllamaURL, "/") + "/v1/chat/completions"
	case s.cfg.BrainMode == "upstream" && s.cfg.UpstreamURL != "":
		if auto {
			body["model"] = s.cfg.UpstreamModel
		}
		url, key = s.cfg.UpstreamURL+"/chat/completions", s.cfg.UpstreamKey
	default:
		fail(w, 503, "AI brain on the server is off (BRAIN_MODE=off)")
		return
	}
	body["stream"] = false
	b, _ := json.Marshal(body)
	ctx, cancel := context.WithTimeout(r.Context(), 15*time.Minute)
	defer cancel()
	req, _ := http.NewRequestWithContext(ctx, "POST", url, bytes.NewReader(b))
	req.Header.Set("content-type", "application/json")
	if key != "" {
		req.Header.Set("authorization", "Bearer "+key)
	}
	resp, err := s.httpc.Do(req)
	if err != nil {
		log.Printf("ai gateway: %v", err)
		fail(w, 502, "AI brain unreachable")
		return
	}
	defer resp.Body.Close()
	w.Header().Set("content-type", "application/json")
	w.WriteHeader(resp.StatusCode)
	_, _ = io.Copy(w, io.LimitReader(resp.Body, 64<<20))
}

func (s *Server) accept(w http.ResponseWriter, r *http.Request) (*conn, Account, bool) {
	acct, ok := s.authenticate(w, r, wsToken(r))
	if !ok {
		return nil, Account{}, false
	}
	ws, err := websocket.Accept(w, r, &websocket.AcceptOptions{CompressionMode: websocket.CompressionDisabled, Subprotocols: []string{"huzro"}})
	if err != nil {
		return nil, Account{}, false
	}
	ws.SetReadLimit(32 << 20) // screenshots arrive as base64
	return &conn{ws: ws}, acct, true
}

// keepAlive pings so idle mobile connections are not dropped by NAT or proxies.
func keepAlive(ctx context.Context, c *conn) {
	t := time.NewTicker(25 * time.Second)
	defer t.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-t.C:
			pctx, cancel := context.WithTimeout(ctx, 15*time.Second)
			err := c.ws.Ping(pctx)
			cancel()
			if err != nil {
				c.ws.Close(websocket.StatusGoingAway, "ping timeout")
				return
			}
		}
	}
}

func (s *Server) wsDevice(w http.ResponseWriter, r *http.Request) {
	c, acct, ok := s.accept(w, r)
	if !ok {
		return
	}
	if acct.Scope != "" && acct.Scope != ScopeAdmin {
		_ = c.ws.Close(websocket.StatusPolicyViolation, "a viewer or approver cannot connect as a working device")
		return
	}
	// "/" is reserved for account prefixes, so a phone name can never reach another account
	name := strings.TrimSpace(strings.ReplaceAll(r.URL.Query().Get("name"), "/", "-"))
	if name == "" {
		name = "Phone"
	}
	if len([]rune(name)) > 80 {
		name = string([]rune(name)[:80])
	}
	name = devKey(acct.ID, name)
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	go keepAlive(ctx, c)
	c.session = acct.Session
	if !s.hub.Connect(name, c) {
		_ = c.ws.Close(websocket.StatusPolicyViolation, "device removed")
		return
	}
	defer s.hub.Disconnect(name, c)
	for {
		_, data, err := c.ws.Read(ctx)
		if err != nil {
			var ce websocket.CloseError
			_ = errors.As(err, &ce)
			return
		}
		var msg map[string]any
		dec := json.NewDecoder(bytes.NewReader(data))
		if dec.Decode(&msg) != nil {
			continue
		}
		s.hub.Handle(name, msg)
	}
}

func (s *Server) wsDashboard(w http.ResponseWriter, r *http.Request) {
	c, acct, ok := s.accept(w, r)
	if !ok {
		return
	}
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	go keepAlive(ctx, c)
	c.session = acct.Session
	if !s.hub.AddDashboard(c, acct.ID) {
		_ = c.ws.Close(websocket.StatusPolicyViolation, "device removed")
		return
	}
	defer s.hub.RemoveDashboard(c)
	c.send(s.hub.Snapshot(acct.ID))
	for {
		if _, _, err := c.ws.Read(ctx); err != nil {
			return
		}
	}
}

// plainDevice shows a buyer's phone by its own name, never the internal "a<id>/" key.
func plainDevice(r Row) Row {
	if r != nil && r["device"] != nil {
		r["device"] = devName(str(r["device"]))
	}
	return r
}

func plainDevices(rows []Row) []Row {
	for _, r := range rows {
		plainDevice(r)
	}
	return rows
}
