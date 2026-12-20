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
	"log"
	"math/big"
	"net/http"
	"strings"
	"sync"
	"time"
)

const sessionsSchema = `
CREATE TABLE IF NOT EXISTS sessions (
  id TEXT PRIMARY KEY, account_id INTEGER NOT NULL, name TEXT, platform TEXT, role TEXT NOT NULL,
  token_hash TEXT NOT NULL, created_at REAL, last_seen REAL DEFAULT 0, revoked_at REAL DEFAULT 0,
  key_pub TEXT DEFAULT '', pin_hash TEXT DEFAULT '', pin_salt TEXT DEFAULT '', pin_fail INTEGER DEFAULT 0, pin_lock REAL DEFAULT 0);
CREATE UNIQUE INDEX IF NOT EXISTS idx_sessions_token ON sessions(token_hash);
CREATE INDEX IF NOT EXISTS idx_sessions_acct ON sessions(account_id);`

const (
	ScopeViewer   = "viewer"
	ScopeApprover = "approver"
	ScopeAdmin    = "admin"
	pairingTTL    = 10 * time.Minute
)

func validScope(s string) bool { return s == ScopeViewer || s == ScopeApprover || s == ScopeAdmin }

// approverPosts are the exact routes (ServeMux patterns) an approver may POST to: answer, pause, stop, and reply
// in the inbox (the owner answering a customer from the phone is part of the job). Anything else is refused, and
// new routes are refused until they are added here.
var approverPosts = map[string]bool{
	"POST /api/pause-all":                 true,
	"POST /api/approvals/{id}":            true,
	"POST /api/questions/{device}":        true,
	"POST /api/whatsapp/pause":            true,
	"POST /api/whatsapp/inbox/reply":      true,
	"POST /api/whatsapp/inbox/state":      true,
	"POST /api/browser-tasks/{id}/answer": true,
	"POST /api/browser-tasks/{id}/cancel": true,
	"POST /api/broadcasts/{id}/stop":      true,
	"POST /api/channels/{line}/pause":     true,
}

// deviceHidden are read routes no device session may use (they would hand out secrets or other accounts' data).
var deviceHidden = []string{"/api/sessions", "/api/pairing", "/api/admin/", "/api/activation", "/api/whatsapp/cloud"}

// scopeAllows decides whether a device session with this scope may make this request. r.Pattern is the route
// the ServeMux matched, so the check names exact routes, not URL prefixes.
func scopeAllows(scope string, r *http.Request) bool {
	p := r.URL.Path
	for _, h := range deviceHidden {
		if strings.HasPrefix(p, h) {
			return false
		}
	}
	switch scope {
	case ScopeAdmin:
		return true
	case ScopeViewer, ScopeApprover:
		if r.Method == http.MethodGet || r.Method == http.MethodHead {
			return true
		}
		return scope == ScopeApprover && approverPosts[r.Pattern]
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
	if !validScope(acct.Scope) {
		return Account{}, false
	}
	_, _ = s.db.Exec(`UPDATE sessions SET last_seen=? WHERE id=? AND last_seen<?`, now(), acct.Session, now()-60)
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
	ID, secret, claim, Match, Name, Platform, State, token, Role string
	keyPub, pinHash, pinSalt                                     string
	Acct                                                         int64
	Expires                                                      time.Time
}

func (p *pairing) live() bool { return time.Now().Before(p.Expires) }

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
	// sessions made by 1.9.0 before the proof columns existed
	for _, c := range []string{"key_pub TEXT DEFAULT ''", "pin_hash TEXT DEFAULT ''", "pin_salt TEXT DEFAULT ''", "pin_fail INTEGER DEFAULT 0", "pin_lock REAL DEFAULT 0"} {
		_, _ = s.db.Exec("ALTER TABLE sessions ADD COLUMN " + c)
	}
	// Pause or resume all work of the account from any of its devices, the phone included (an approver may stop
	// everything with one tap and without a PIN). Working devices (the computer) get {"type":"pause","on":…}.
	m.HandleFunc("POST /api/pause-all", a(func(w http.ResponseWriter, r *http.Request) {
		var in struct {
			Paused *bool `json:"paused"`
		}
		if readJSON(r, 1<<10, &in) != nil || in.Paused == nil {
			fail(w, 400, "send {\"paused\": true|false}")
			return
		}
		acct := acctOf(r)
		n := 0
		for _, name := range s.hub.Online(acct.ID) {
			if s.hub.Send(devKey(acct.ID, name), map[string]any{"type": "pause", "on": *in.Paused, "from": "pause-all"}) {
				n++
			}
		}
		for _, f := range onPauseAll {
			f(s, acct.ID, *in.Paused)
		}
		by := "account token"
		if acct.Session != "" {
			by = "device " + acct.Session
		}
		log.Printf("pause-all: account %d paused=%v by %s (%d devices told)", acct.ID, *in.Paused, by, n)
		writeJSON(w, 200, map[string]any{"paused": *in.Paused, "devices": n})
	}))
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
		proof := "none"
		if pr.keyPub != "" {
			proof = "key"
		} else if pr.pinHash != "" {
			proof = "pin"
		}
		out := map[string]any{"id": pr.ID, "state": pr.State, "name": pr.Name, "platform": pr.Platform, "match": pr.Match, "proof": proof}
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
		if !pr.live() {
			fail(w, 404, "this pairing has expired; start again")
			return
		}
		if pr.State != "claimed" {
			fail(w, 409, "the phone has not scanned the code yet")
			return
		}
		if subtle.ConstantTimeCompare([]byte(strings.TrimSpace(in.Match)), []byte(pr.Match)) != 1 {
			pr.State = "refused" // a wrong match ends this pairing: start again
			fail(w, 409, "the codes do not match; start pairing again")
			return
		}
		if in.Role == ScopeApprover && pr.keyPub == "" && pr.pinHash == "" {
			fail(w, 409, "a phone that approves needs a PIN or a device key; update the app on the phone and pair again")
			return
		}
		tok := "hzd_" + randHex(24)
		sid := "d" + randHex(6)
		if _, err := s.db.Exec(`INSERT INTO sessions(id,account_id,name,platform,role,token_hash,created_at,key_pub,pin_hash,pin_salt) VALUES(?,?,?,?,?,?,?,?,?,?)`,
			sid, acct.ID, pr.Name, pr.Platform, in.Role, hashToken(tok), now(), pr.keyPub, pr.pinHash, pr.pinSalt); err != nil {
			fail(w, 500, "could not save the device")
			return
		}
		pr.State, pr.token, pr.Role = "confirmed", tok, in.Role
		log.Printf("devices: account %d added %q (%s) as %s, session %s", acct.ID, pr.Name, pr.Platform, in.Role, sid)
		writeJSON(w, 200, map[string]any{"session": sid, "role": in.Role})
	}))
	m.HandleFunc("GET /api/sessions", main(func(w http.ResponseWriter, r *http.Request, acct Account) {
		rows, _ := s.db.Query(`SELECT id,name,platform,role,created_at,last_seen,revoked_at,
		  CASE WHEN key_pub<>'' THEN 'key' WHEN pin_hash<>'' THEN 'pin' ELSE 'none' END AS proof
		  FROM sessions WHERE account_id=? ORDER BY created_at DESC`, acct.ID)
		writeJSON(w, 200, rows)
	}))
	m.HandleFunc("DELETE /api/sessions/{id}", main(func(w http.ResponseWriter, r *http.Request, acct Account) {
		id := r.PathValue("id")
		row := s.db.One(`SELECT revoked_at FROM sessions WHERE id=? AND account_id=?`, id, acct.ID)
		if row == nil {
			fail(w, 404, "no such device")
			return
		}
		if rv, _ := num(row["revoked_at"]); rv == 0 {
			if _, err := s.db.Exec(`UPDATE sessions SET revoked_at=? WHERE id=? AND account_id=?`, now(), id, acct.ID); err != nil {
				fail(w, 500, "could not remove the device; try again")
				return
			}
			log.Printf("devices: account %d revoked session %s", acct.ID, id)
		}
		s.hub.DropSession(id)
		writeJSON(w, 200, map[string]any{"revoked": id})
	}))

	// The phone's side needs no token: it proves itself with the one-time secret from the QR code, and after its claim
	// with a second secret only the claiming phone received, so someone who also saw the QR cannot collect the token.
	type phoneIn struct {
		Secret, Claim, Name, Platform string
		// Proof for later approvals (device_proof.go): a hardware public key, or a PIN for phones without one.
		Pubkey, Pin string
	}
	phone := func(next func(http.ResponseWriter, *http.Request, *pairing, phoneIn)) http.HandlerFunc {
		return func(w http.ResponseWriter, r *http.Request) {
			ip := s.clientIP(r)
			if guard.count("pairfail:"+ip, 10*time.Minute) >= 20 {
				fail(w, 429, "too many tries; wait a few minutes")
				return
			}
			var in phoneIn
			if readJSON(r, 1<<12, &in) != nil {
				fail(w, 400, "bad body")
				return
			}
			pr := pairs.get(r.PathValue("id"))
			if pr == nil || subtle.ConstantTimeCompare([]byte(in.Secret), []byte(pr.secret)) != 1 {
				guard.allow("pairfail:"+ip, 1<<30, 10*time.Minute)
				time.Sleep(150 * time.Millisecond)
				fail(w, 404, "this code has expired; make a new one on the computer")
				return
			}
			if !guard.allow("pairpoll:"+pr.ID, 600, pairingTTL) {
				fail(w, 429, "too many requests for this pairing")
				return
			}
			next(w, r, pr, in)
		}
	}
	m.HandleFunc("POST /api/pairing/{id}/claim", phone(func(w http.ResponseWriter, r *http.Request, pr *pairing, in phoneIn) {
		pairs.mu.Lock()
		defer pairs.mu.Unlock()
		if !pr.live() {
			fail(w, 404, "this code has expired; make a new one on the computer")
			return
		}
		if pr.State != "waiting" {
			fail(w, 409, "this code was already used")
			return
		}
		if in.Pubkey != "" {
			if _, ok := parseDeviceKey(in.Pubkey); !ok {
				fail(w, 400, "the device key must be an ECDSA P-256 public key (base64 SubjectPublicKeyInfo)")
				return
			}
			pr.keyPub = strings.TrimSpace(in.Pubkey)
		}
		if in.Pin != "" {
			if !pinRe.MatchString(in.Pin) {
				fail(w, 400, "the PIN must be 4 to 8 digits")
				return
			}
			pr.pinSalt = randHex(16)
			pr.pinHash = pinHash(pr.pinSalt, in.Pin)
		}
		pr.Name, pr.Platform = clip(strings.TrimSpace(in.Name), 60), clip(strings.TrimSpace(in.Platform), 20)
		if pr.Name == "" {
			pr.Name = "Phone"
		}
		pr.State, pr.Match, pr.claim = "claimed", sixDigits(), randHex(24)
		writeJSON(w, 200, map[string]any{"match": pr.Match, "claim": pr.claim})
	}))
	m.HandleFunc("POST /api/pairing/{id}/token", phone(func(w http.ResponseWriter, r *http.Request, pr *pairing, in phoneIn) {
		pairs.mu.Lock()
		defer pairs.mu.Unlock()
		if pr.claim == "" || subtle.ConstantTimeCompare([]byte(in.Claim), []byte(pr.claim)) != 1 {
			fail(w, 403, "only the phone that scanned the code can finish pairing")
			return
		}
		if !pr.live() {
			fail(w, 404, "this pairing has expired; start again")
			return
		}
		switch pr.State {
		case "confirmed":
			tok, role := pr.token, pr.Role
			pr.State, pr.token, pr.secret, pr.claim = "done", "", "", ""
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
