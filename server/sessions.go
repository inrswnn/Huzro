package main

// Device sessions: a phone or computer gets its own token with a role, instead of the account's main token.
//
//   viewer   reads only (GET).
//   approver reads, answers approvals and questions, and can pause or stop work.
//   admin    everything the account's own token can do, except managing devices.
//
// A device is added by pairing: the desktop (holding the account token) starts a pairing and shows a QR code with
// a one-time id and secret; the phone claims it and shows a 6-digit match code; the owner checks that the same code
// is on both screens and confirms with a role; the phone then collects its token once. Tokens are stored only as
// hashes and can be revoked at once. The account's main token never reaches the phone.

import (
	"crypto/rand"
	"crypto/subtle"
	"encoding/hex"
	"fmt"
	"math/big"
	"net/http"
	"strings"
	"sync"
	"time"
)

const sessionsSchema = `
CREATE TABLE IF NOT EXISTS sessions (
  id TEXT PRIMARY KEY, account_id INTEGER NOT NULL, name TEXT, platform TEXT, role TEXT NOT NULL,
  token_hash TEXT NOT NULL, created_at REAL, last_seen REAL DEFAULT 0, revoked_at REAL DEFAULT 0);
CREATE UNIQUE INDEX IF NOT EXISTS idx_sessions_token ON sessions(token_hash);
CREATE INDEX IF NOT EXISTS idx_sessions_acct ON sessions(account_id);`

const (
	ScopeViewer   = "viewer"
	ScopeApprover = "approver"
	ScopeAdmin    = "admin"
	pairingTTL    = 10 * time.Minute
)

func validScope(s string) bool { return s == ScopeViewer || s == ScopeApprover || s == ScopeAdmin }

// approverPosts are the write routes an approver may use: answer, pause, stop. Nothing that sends new text
// of its own choosing except replying in the inbox, which is how a held draft is approved.
var approverPosts = []string{
	"/api/approvals/", "/api/questions/", "/api/whatsapp/pause", "/api/whatsapp/inbox/reply",
	"/api/whatsapp/inbox/state", "/api/browser-tasks/", "/api/broadcasts/", "/api/channels/",
}

// scopeAllows decides whether a device session with this scope may make this request.
func scopeAllows(scope string, r *http.Request) bool {
	p := r.URL.Path
	if strings.HasPrefix(p, "/api/sessions") || strings.HasPrefix(p, "/api/pairing") ||
		strings.HasPrefix(p, "/api/admin/") {
		return false // devices never manage devices or buyers
	}
	if r.Method == http.MethodGet || r.Method == http.MethodHead {
		return true
	}
	switch scope {
	case ScopeAdmin:
		return true
	case ScopeApprover:
		if r.Method != http.MethodPost {
			return false
		}
		for _, pre := range approverPosts {
			if !strings.HasPrefix(p, pre) {
				continue
			}
			switch pre {
			case "/api/browser-tasks/":
				return strings.HasSuffix(p, "/answer") || strings.HasSuffix(p, "/cancel")
			case "/api/broadcasts/":
				return strings.HasSuffix(p, "/stop")
			case "/api/channels/":
				return strings.HasSuffix(p, "/pause")
			}
			return true
		}
	}
	return false
}

// resolveSession looks up a device token ("hzd_…").
func (s *Server) resolveSession(tok string) (Account, bool) {
	row := s.db.One(`SELECT id,account_id,role,revoked_at FROM sessions WHERE token_hash=?`, hashToken(tok))
	if row == nil {
		return Account{}, false
	}
	if rv, _ := num(row["revoked_at"]); rv > 0 {
		return Account{}, false
	}
	acctID, _ := num(row["account_id"])
	id := int64(acctID)
	var acct Account
	if id == ownerID {
		acct = Account{ID: ownerID, Name: "Owner", Role: "owner"}
	} else {
		a := s.db.One(`SELECT name,role,status FROM accounts WHERE id=?`, id)
		if a == nil || str(a["status"]) != "active" || !accountAllowed(s, id) {
			return Account{}, false
		}
		acct = Account{ID: id, Name: str(a["name"]), Role: str(a["role"])}
	}
	acct.Scope, acct.Session = str(row["role"]), str(row["id"])
	_, _ = s.db.Exec(`UPDATE sessions SET last_seen=? WHERE id=?`, now(), acct.Session)
	return acct, true
}

func randHex(n int) string {
	b := make([]byte, n)
	_, _ = rand.Read(b)
	return hex.EncodeToString(b)
}

func sixDigits() string {
	n, _ := rand.Int(rand.Reader, big.NewInt(1000000))
	return fmt.Sprintf("%06d", n.Int64())
}

type pairing struct {
	ID, secret, Match, Name, Platform, State, token, Role string
	Acct                                                  int64
	Expires                                               time.Time
}

type pairings struct {
	mu sync.Mutex
	m  map[string]*pairing
}

var pairs = &pairings{m: map[string]*pairing{}}

func (p *pairings) get(id string) *pairing {
	p.mu.Lock()
	defer p.mu.Unlock()
	for k, v := range p.m {
		if time.Now().After(v.Expires) {
			delete(p.m, k)
		}
	}
	return p.m[id]
}

func (s *Server) sessionRoutes(m *http.ServeMux, a func(http.HandlerFunc) http.HandlerFunc) {
	// main returns the caller's account only when it used its own token, not a device token.
	main := func(next func(http.ResponseWriter, *http.Request, Account)) http.HandlerFunc {
		return a(func(w http.ResponseWriter, r *http.Request) {
			acct := acctOf(r)
			if acct.Scope != "" {
				fail(w, 403, "devices cannot manage devices")
				return
			}
			next(w, r, acct)
		})
	}
	m.HandleFunc("POST /api/pairing", main(func(w http.ResponseWriter, r *http.Request, acct Account) {
		if !guard.allow(fmt.Sprintf("pairing:%d", acct.ID), 20, time.Hour) {
			fail(w, 429, "too many pairings; try again later")
			return
		}
		pr := &pairing{ID: randHex(8), secret: randHex(24), State: "waiting", Acct: acct.ID, Expires: time.Now().Add(pairingTTL)}
		pairs.mu.Lock()
		pairs.m[pr.ID] = pr
		pairs.mu.Unlock()
		writeJSON(w, 200, map[string]any{"id": pr.ID, "secret": pr.secret, "expires_at": float64(pr.Expires.Unix())})
	}))
	m.HandleFunc("GET /api/pairing/{id}", main(func(w http.ResponseWriter, r *http.Request, acct Account) {
		pr := pairs.get(r.PathValue("id"))
		if pr == nil || pr.Acct != acct.ID {
			fail(w, 404, "no such pairing")
			return
		}
		pairs.mu.Lock()
		out := map[string]any{"id": pr.ID, "state": pr.State, "name": pr.Name, "platform": pr.Platform, "match": pr.Match}
		pairs.mu.Unlock()
		writeJSON(w, 200, out)
	}))
	m.HandleFunc("POST /api/pairing/{id}/confirm", main(func(w http.ResponseWriter, r *http.Request, acct Account) {
		var in struct{ Role, Match string }
		if readJSON(r, 1<<12, &in) != nil || !validScope(in.Role) {
			fail(w, 400, "role must be viewer, approver or admin")
			return
		}
		pr := pairs.get(r.PathValue("id"))
		if pr == nil || pr.Acct != acct.ID {
			fail(w, 404, "no such pairing")
			return
		}
		pairs.mu.Lock()
		defer pairs.mu.Unlock()
		if pr.State != "claimed" {
			fail(w, 409, "the phone has not scanned the code yet")
			return
		}
		if subtle.ConstantTimeCompare([]byte(strings.TrimSpace(in.Match)), []byte(pr.Match)) != 1 {
			pr.State = "refused" // a wrong match ends this pairing: start again
			fail(w, 409, "the codes do not match; start pairing again")
			return
		}
		tok := "hzd_" + randHex(24)
		sid := "d" + randHex(6)
		if _, err := s.db.Exec(`INSERT INTO sessions(id,account_id,name,platform,role,token_hash,created_at) VALUES(?,?,?,?,?,?,?)`,
			sid, acct.ID, pr.Name, pr.Platform, in.Role, hashToken(tok), now()); err != nil {
			fail(w, 500, "could not save the device")
			return
		}
		pr.State, pr.token, pr.Role = "confirmed", tok, in.Role
		writeJSON(w, 200, map[string]any{"session": sid, "role": in.Role})
	}))
	m.HandleFunc("GET /api/sessions", main(func(w http.ResponseWriter, r *http.Request, acct Account) {
		rows, _ := s.db.Query(`SELECT id,name,platform,role,created_at,last_seen,revoked_at FROM sessions WHERE account_id=? ORDER BY created_at DESC`, acct.ID)
		writeJSON(w, 200, rows)
	}))
	m.HandleFunc("DELETE /api/sessions/{id}", main(func(w http.ResponseWriter, r *http.Request, acct Account) {
		_, _ = s.db.Exec(`UPDATE sessions SET revoked_at=? WHERE id=? AND account_id=? AND revoked_at=0`, now(), r.PathValue("id"), acct.ID)
		s.hub.DropSession(r.PathValue("id"))
		writeJSON(w, 200, map[string]any{"revoked": r.PathValue("id")})
	}))

	// The phone's side needs no token: it proves itself with the one-time secret from the QR code.
	phone := func(next func(http.ResponseWriter, *http.Request, *pairing)) http.HandlerFunc {
		return func(w http.ResponseWriter, r *http.Request) {
			ip := s.clientIP(r)
			if !guard.allow("pairclaim:"+ip, 30, 10*time.Minute) {
				fail(w, 429, "too many tries; wait a few minutes")
				return
			}
			var in struct{ Secret, Name, Platform string }
			_ = readJSON(r, 1<<12, &in)
			pr := pairs.get(r.PathValue("id"))
			if pr == nil || subtle.ConstantTimeCompare([]byte(in.Secret), []byte(pr.secret)) != 1 {
				time.Sleep(150 * time.Millisecond)
				fail(w, 404, "this code has expired; make a new one on the computer")
				return
			}
			pr.Name, pr.Platform = clip(strings.TrimSpace(in.Name), 60), clip(strings.TrimSpace(in.Platform), 20)
			next(w, r, pr)
		}
	}
	m.HandleFunc("POST /api/pairing/{id}/claim", phone(func(w http.ResponseWriter, r *http.Request, pr *pairing) {
		pairs.mu.Lock()
		defer pairs.mu.Unlock()
		if pr.State != "waiting" {
			fail(w, 409, "this code was already used")
			return
		}
		if pr.Name == "" {
			pr.Name = "Phone"
		}
		pr.State, pr.Match = "claimed", sixDigits()
		writeJSON(w, 200, map[string]any{"match": pr.Match})
	}))
	m.HandleFunc("POST /api/pairing/{id}/token", phone(func(w http.ResponseWriter, r *http.Request, pr *pairing) {
		pairs.mu.Lock()
		defer pairs.mu.Unlock()
		switch pr.State {
		case "confirmed":
			tok, role := pr.token, pr.Role
			pr.State, pr.token = "done", ""
			writeJSON(w, 200, map[string]any{"token": tok, "role": role})
		case "claimed":
			writeJSON(w, 202, map[string]any{"state": "waiting for the computer"})
		default:
			fail(w, 409, "this pairing is over; start again on the computer")
		}
	}))
}

func clip(s string, n int) string {
	if r := []rune(s); len(r) > n {
		return string(r[:n])
	}
	return s
}
