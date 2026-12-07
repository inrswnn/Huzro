package main

import (
	"crypto/aes"
	"crypto/cipher"
	"crypto/rand"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"

	"huzro.com/server/embodiment"
)

// Artificial embodiment: Huzro keeps each person's embodiment profile and audit log and runs the safety and intent
// layer between their input channels and an artificial body. The body's own controller does the motor control and
// talks to Huzro through /api/embodiment/next, /done and /telemetry. See research/embodiment.
//
// Channel keys. The account token says whose body it is, not which channel is speaking. Each input device (decoder,
// gaze tracker, switch, caregiver panel, body adapter) gets its own key from POST /api/embodiment/channels and sends it
// in the X-Huzro-Channel-Key header; the server takes the channel from the key and refuses a different declared one.
// Without a key only stop and standby are accepted (as caregiver, e-stop or system), because stopping must always
// work. EMBODIMENT_OPEN_CHANNELS=on accepts declared channels without keys, for development only. Once the user has a
// key on a confirmation-capable channel, further keys are issued only on a request that carries one of those keys.
//
// At rest, profiles and audit entries are sealed with AES-256-GCM (DATA_KEY, or a key file created in the data
// directory). The hash chain covers the plaintext; entries older than EMBODIMENT_RETENTION_DAYS are removed and the
// hash of the last removed one is kept as the anchor, so the remaining chain still verifies.

const embodimentSchema = `CREATE TABLE IF NOT EXISTS embodiment_profiles (account_id INTEGER PRIMARY KEY, body TEXT, updated_at REAL);
CREATE TABLE IF NOT EXISTS embodiment_audit (
  account_id INTEGER, seq INTEGER, at TEXT, prev TEXT, hash TEXT, body TEXT, PRIMARY KEY (account_id, seq));
CREATE TABLE IF NOT EXISTS embodiment_anchor (account_id INTEGER PRIMARY KEY, seq INTEGER, hash TEXT);
CREATE TABLE IF NOT EXISTS embodiment_channels (
  account_id INTEGER, channel TEXT, token_hash TEXT UNIQUE, label TEXT, created_at REAL, revoked_at REAL DEFAULT 0,
  PRIMARY KEY (account_id, channel));`

// roleBody is the key role of a body adapter (next, done, telemetry); it is not an input channel.
const roleBody = "body"

var registrable = map[string]bool{"neural": true, "gaze": true, "switch": true, "voice": true, "emg": true,
	"caregiver": true, "estop": true, roleBody: true}

// Bodies holds one embodiment controller per account. Controllers start in safe stop after every server start.
type Bodies struct {
	mu  sync.Mutex
	db  *Store
	key []byte
	ret float64
	m   map[int64]*embodiment.Controller
}

func (s *Server) bodies() *Bodies {
	s.embOnce.Do(func() {
		s.emb = &Bodies{db: s.db, key: s.embodimentKey(), ret: s.cfg.EmbodimentRetention, m: map[int64]*embodiment.Controller{}}
	})
	return s.emb
}

// embodimentKey is DATA_KEY when set, otherwise a random key kept in the data directory (mode 0600).
func (s *Server) embodimentKey() []byte {
	if len(s.cfg.DataKey) == 32 {
		return s.cfg.DataKey
	}
	if s.cfg.DataDir == "" { // tests: one ephemeral key per process
		ephemeralOnce.Do(func() { ephemeralKey = make([]byte, 32); _, _ = rand.Read(ephemeralKey) })
		return ephemeralKey
	}
	p := filepath.Join(s.cfg.DataDir, "embodiment.key")
	if b, err := os.ReadFile(p); err == nil {
		if k, err := hex.DecodeString(strings.TrimSpace(string(b))); err == nil && len(k) == 32 {
			return k
		}
	}
	k := make([]byte, 32)
	_, _ = rand.Read(k)
	_ = os.MkdirAll(s.cfg.DataDir, 0o700)
	_ = os.WriteFile(p, []byte(hex.EncodeToString(k)), 0o600)
	return k
}

var (
	ephemeralOnce sync.Once
	ephemeralKey  []byte
)

const embAAD = "huzro-embodiment"

func (b *Bodies) seal(plain []byte) string {
	block, _ := aes.NewCipher(b.key)
	gcm, _ := cipher.NewGCM(block)
	nonce := make([]byte, gcm.NonceSize())
	_, _ = rand.Read(nonce)
	return encPrefix + base64.StdEncoding.EncodeToString(gcm.Seal(nonce, nonce, plain, []byte(embAAD)))
}

func (b *Bodies) open(stored string) ([]byte, error) {
	if !strings.HasPrefix(stored, encPrefix) {
		return nil, errors.New("embodiment record is not sealed")
	}
	raw, err := base64.StdEncoding.DecodeString(strings.TrimPrefix(stored, encPrefix))
	if err != nil {
		return nil, err
	}
	block, _ := aes.NewCipher(b.key)
	gcm, _ := cipher.NewGCM(block)
	if len(raw) < gcm.NonceSize() {
		return nil, errors.New("embodiment record is damaged")
	}
	return gcm.Open(nil, raw[:gcm.NonceSize()], raw[gcm.NonceSize():], []byte(embAAD))
}

type sealedEntry struct {
	Kind       string             `json:"kind"`
	Source     embodiment.Channel `json:"source"`
	Action     string             `json:"action,omitempty"`
	Confidence float64            `json:"confidence,omitempty"`
	Detail     string             `json:"detail,omitempty"`
}

func (b *Bodies) get(acct int64) *embodiment.Controller {
	b.mu.Lock()
	defer b.mu.Unlock()
	if c := b.m[acct]; c != nil {
		return c
	}
	p := embodiment.DefaultProfile()
	if r := b.db.One(`SELECT body FROM embodiment_profiles WHERE account_id=?`, acct); r != nil {
		var q embodiment.Profile
		if plain, err := b.open(str(r["body"])); err == nil && json.Unmarshal(plain, &q) == nil && q.Validate() == nil {
			p = q
		}
	}
	audit := &embodiment.Audit{}
	if r := b.db.One(`SELECT seq, hash FROM embodiment_audit WHERE account_id=? ORDER BY seq DESC LIMIT 1`, acct); r != nil {
		seq, _ := num(r["seq"])
		audit.Continue(int64(seq), str(r["hash"]))
	} else if r := b.db.One(`SELECT seq, hash FROM embodiment_anchor WHERE account_id=?`, acct); r != nil {
		seq, _ := num(r["seq"])
		audit.Continue(int64(seq), str(r["hash"]))
	}
	audit.OnAdd = func(e embodiment.Entry) {
		body, _ := json.Marshal(sealedEntry{e.Kind, e.Source, e.Action, e.Confidence, e.Detail})
		_, _ = b.db.Exec(`INSERT INTO embodiment_audit (account_id, seq, at, prev, hash, body) VALUES (?,?,?,?,?,?)`,
			acct, e.Seq, e.At, e.Prev, e.Hash, b.seal(body))
	}
	c, _ := embodiment.NewWithAudit(p, embodiment.DefaultCatalog(), audit, time.Now())
	b.m[acct] = c
	return c
}

func (b *Bodies) saveProfile(acct int64, p embodiment.Profile) {
	body, _ := json.Marshal(p)
	_, _ = b.db.Exec(`INSERT INTO embodiment_profiles (account_id, body, updated_at) VALUES (?,?,?)
ON CONFLICT(account_id) DO UPDATE SET body=excluded.body, updated_at=excluded.updated_at`, acct, b.seal(body), now())
}

// Run enforces time limits (lost signal, motion watchdog, expired confirmations, auto standby) even when no request
// arrives, and applies the retention rule once an hour.
func (b *Bodies) Run(stop <-chan struct{}) {
	t := time.NewTicker(50 * time.Millisecond) // the motion watchdog is 250 ms by default
	defer t.Stop()
	lastPrune := time.Time{}
	for {
		select {
		case <-stop:
			return
		case now := <-t.C:
			b.mu.Lock()
			cs := make([]*embodiment.Controller, 0, len(b.m))
			for _, c := range b.m {
				cs = append(cs, c)
			}
			b.mu.Unlock()
			for _, c := range cs {
				c.Tick(now)
			}
			if now.Sub(lastPrune) > time.Hour {
				b.prune(now)
				lastPrune = now
			}
		}
	}
}

// prune removes audit entries older than the retention period and keeps the hash of the last removed entry.
func (b *Bodies) prune(now time.Time) {
	accts, err := b.db.Query(`SELECT DISTINCT account_id FROM embodiment_audit`)
	if err != nil {
		return
	}
	for _, a := range accts {
		id, _ := num(a["account_id"])
		acct := int64(id)
		days := b.ret
		if d := b.get(acct).Profile().RetentionDays; d > 0 { // the user's own choice wins over the server default
			days = d
		}
		if days <= 0 {
			continue
		}
		cutoff := now.Add(-time.Duration(days * 24 * float64(time.Hour))).UTC().Format(time.RFC3339Nano)
		r := b.db.One(`SELECT MAX(seq) AS seq FROM embodiment_audit WHERE account_id=? AND at < ?`, acct, cutoff)
		if r == nil || r["seq"] == nil {
			continue
		}
		seq, _ := num(r["seq"])
		last := b.db.One(`SELECT hash FROM embodiment_audit WHERE account_id=? AND seq=?`, acct, int64(seq))
		if last == nil {
			continue
		}
		_, _ = b.db.Exec(`INSERT INTO embodiment_anchor (account_id, seq, hash) VALUES (?,?,?)
ON CONFLICT(account_id) DO UPDATE SET seq=excluded.seq, hash=excluded.hash`, acct, int64(seq), str(last["hash"]))
		_, _ = b.db.Exec(`DELETE FROM embodiment_audit WHERE account_id=? AND seq<=?`, acct, int64(seq))
	}
}

func (b *Bodies) audit(acct int64, n int) ([]embodiment.Entry, error) {
	rows, err := b.db.Query(`SELECT seq, at, prev, hash, body FROM embodiment_audit WHERE account_id=? ORDER BY seq`, acct)
	if err != nil {
		return nil, err
	}
	es := make([]embodiment.Entry, 0, len(rows))
	for _, r := range rows {
		seq, _ := num(r["seq"])
		at := str(r["at"])
		if tm, ok := r["at"].(time.Time); ok { // the SQLite driver parses RFC 3339 text back into a time
			at = tm.UTC().Format(time.RFC3339Nano)
		}
		e := embodiment.Entry{Seq: int64(seq), At: at, Prev: str(r["prev"]), Hash: str(r["hash"])}
		if plain, err := b.open(str(r["body"])); err == nil {
			var se sealedEntry
			if json.Unmarshal(plain, &se) == nil {
				e.Kind, e.Source, e.Action, e.Confidence, e.Detail = se.Kind, se.Source, se.Action, se.Confidence, se.Detail
			}
		}
		es = append(es, e)
	}
	anchor := ""
	if r := b.db.One(`SELECT hash FROM embodiment_anchor WHERE account_id=?`, acct); r != nil {
		anchor = str(r["hash"])
	}
	err = embodiment.VerifyFrom(anchor, es)
	if n > 0 && n < len(es) {
		es = es[len(es)-n:]
	}
	return es, err
}

// channelOf resolves the channel of a request. With a key, the key decides and a different declared channel is
// refused. Without a key, only the given fallback channels are accepted (or anything in open-channel mode).
func (s *Server) channelOf(r *http.Request, declared string, keyless ...string) (string, error) {
	if k := r.Header.Get("X-Huzro-Channel-Key"); k != "" {
		row := s.db.One(`SELECT channel FROM embodiment_channels WHERE account_id=? AND token_hash=? AND revoked_at=0`, acctOf(r).ID, hashToken(k))
		if row == nil {
			return "", errors.New("unknown or revoked channel key")
		}
		ch := str(row["channel"])
		if declared != "" && declared != ch {
			return "", errors.New("the channel key belongs to " + ch + ", not " + declared)
		}
		return ch, nil
	}
	if s.cfg.EmbodimentOpenChannels && declared != "" {
		return declared, nil
	}
	for _, c := range keyless {
		if declared == c {
			return declared, nil
		}
	}
	return "", errors.New("a channel key is required (X-Huzro-Channel-Key)")
}

func (s *Server) embodimentRoutes(m *http.ServeMux, a func(http.HandlerFunc) http.HandlerFunc) {
	ctl := func(r *http.Request) *embodiment.Controller { return s.bodies().get(acctOf(r).ID) }
	type src struct {
		Source string `json:"source"`
		Reason string `json:"reason"`
		Yes    bool   `json:"yes"`
		OK     bool   `json:"ok"`
		Detail string `json:"detail"`
	}
	read := func(w http.ResponseWriter, r *http.Request, v any) bool {
		if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 64<<10)).Decode(v); err != nil {
			fail(w, 400, "bad json")
			return false
		}
		return true
	}
	// who resolves the channel or answers 403
	who := func(w http.ResponseWriter, r *http.Request, declared string, keyless ...string) (embodiment.Channel, bool) {
		ch, err := s.channelOf(r, declared, keyless...)
		if err != nil {
			fail(w, 403, err.Error())
			return "", false
		}
		return embodiment.Channel(ch), true
	}

	m.HandleFunc("GET /api/embodiment", a(func(w http.ResponseWriter, r *http.Request) {
		c := ctl(r)
		writeJSON(w, 200, map[string]any{"status": c.Status(), "profile": c.Profile(), "catalog": embodiment.DefaultCatalog()})
	}))
	m.HandleFunc("GET /api/embodiment/channels", a(func(w http.ResponseWriter, r *http.Request) {
		rows, _ := s.db.Query(`SELECT channel, label, created_at, revoked_at FROM embodiment_channels WHERE account_id=? ORDER BY channel`, acctOf(r).ID)
		writeJSON(w, 200, rows)
	}))
	m.HandleFunc("POST /api/embodiment/channels", a(func(w http.ResponseWriter, r *http.Request) {
		var in struct{ Channel, Label string }
		if !read(w, r, &in) {
			return
		}
		if !registrable[in.Channel] {
			fail(w, 400, "unknown channel")
			return
		}
		// Enrolment: once the user has an active key on a confirmation-capable channel, a new or replacement key needs
		// that user's own device, not only the account token. Revoking stays possible with the account token (a lost
		// device must be removable), but it stops the body and breaks the user's devices, so a takeover is visible.
		if s.db.One(`SELECT 1 FROM embodiment_channels WHERE account_id=? AND revoked_at=0 AND channel IN ('gaze','switch','voice','emg')`, acctOf(r).ID) != nil {
			k := r.Header.Get("X-Huzro-Channel-Key")
			if k == "" || s.db.One(`SELECT 1 FROM embodiment_channels WHERE account_id=? AND token_hash=? AND revoked_at=0 AND channel IN ('gaze','switch','voice','emg')`,
				acctOf(r).ID, hashToken(k)) == nil {
				fail(w, 403, "a new device key must be approved with an existing gaze, switch, voice or EMG key (X-Huzro-Channel-Key)")
				return
			}
		}
		tok := "hc_" + randToken()
		_, err := s.db.Exec(`INSERT INTO embodiment_channels (account_id, channel, token_hash, label, created_at, revoked_at) VALUES (?,?,?,?,?,0)
ON CONFLICT(account_id, channel) DO UPDATE SET token_hash=excluded.token_hash, label=excluded.label, created_at=excluded.created_at, revoked_at=0`,
			acctOf(r).ID, in.Channel, hashToken(tok), in.Label, now())
		if err != nil {
			fail(w, 500, "could not store the key")
			return
		}
		ctl(r).Stop(embodiment.System, "channel key issued for "+in.Channel, time.Now())
		writeJSON(w, 200, map[string]any{"channel": in.Channel, "key": tok, "note": "shown once; a new key replaces the old one"})
	}))
	m.HandleFunc("DELETE /api/embodiment/channels/{channel}", a(func(w http.ResponseWriter, r *http.Request) {
		_, _ = s.db.Exec(`UPDATE embodiment_channels SET revoked_at=? WHERE account_id=? AND channel=?`, now(), acctOf(r).ID, r.PathValue("channel"))
		ctl(r).Stop(embodiment.System, "channel key revoked for "+r.PathValue("channel"), time.Now())
		writeJSON(w, 200, map[string]any{"ok": true})
	}))
	m.HandleFunc("PUT /api/embodiment/profile", a(func(w http.ResponseWriter, r *http.Request) {
		var in struct {
			Source  string             `json:"source"`
			Profile embodiment.Profile `json:"profile"`
		}
		if !read(w, r, &in) {
			return
		}
		ch, ok := who(w, r, in.Source)
		if !ok {
			return
		}
		if err := ctl(r).SetProfile(in.Profile, ch, time.Now()); err != nil {
			fail(w, 400, err.Error())
			return
		}
		s.bodies().saveProfile(acctOf(r).ID, in.Profile)
		writeJSON(w, 200, map[string]any{"ok": true, "status": ctl(r).Status()})
	}))
	m.HandleFunc("POST /api/embodiment/intent", a(func(w http.ResponseWriter, r *http.Request) {
		var in embodiment.Intent
		if !read(w, r, &in) {
			return
		}
		ch, ok := who(w, r, string(in.Source))
		if !ok {
			return
		}
		in.Source = ch
		writeJSON(w, 200, ctl(r).Submit(in, time.Now()))
	}))
	m.HandleFunc("POST /api/embodiment/confirm/{id}", a(func(w http.ResponseWriter, r *http.Request) {
		id, ok := pathID(r, "id")
		var in src
		if !ok {
			fail(w, 400, "bad id")
			return
		}
		if !read(w, r, &in) {
			return
		}
		ch, ok := who(w, r, in.Source)
		if !ok {
			return
		}
		writeJSON(w, 200, ctl(r).ConfirmPending(id, in.Yes, ch, time.Now()))
	}))
	m.HandleFunc("POST /api/embodiment/arm", a(func(w http.ResponseWriter, r *http.Request) {
		var in src
		if !read(w, r, &in) {
			return
		}
		ch, ok := who(w, r, in.Source)
		if !ok {
			return
		}
		switch err := ctl(r).Arm(ch, time.Now()); {
		case err == embodiment.ErrArmPending:
			writeJSON(w, 202, map[string]any{"detail": err.Error(), "status": ctl(r).Status()})
		case err != nil:
			fail(w, 403, err.Error())
		default:
			writeJSON(w, 200, ctl(r).Status())
		}
	}))
	// stop and standby never fail on a bad body or a missing key: stopping must always work
	lenient := func(w http.ResponseWriter, r *http.Request) (embodiment.Channel, string) {
		var in src
		_ = json.NewDecoder(http.MaxBytesReader(w, r.Body, 4<<10)).Decode(&in)
		if in.Source == "" {
			in.Source = string(embodiment.System)
		}
		ch, err := s.channelOf(r, in.Source, "caregiver", "estop", "system")
		if err != nil {
			ch = string(embodiment.System)
		}
		return embodiment.Channel(ch), in.Reason
	}
	m.HandleFunc("POST /api/embodiment/stop", a(func(w http.ResponseWriter, r *http.Request) {
		ch, why := lenient(w, r)
		writeJSON(w, 200, ctl(r).Stop(ch, why, time.Now()))
	}))
	m.HandleFunc("POST /api/embodiment/standby", a(func(w http.ResponseWriter, r *http.Request) {
		ch, why := lenient(w, r)
		ctl(r).Rest(ch, why, time.Now())
		writeJSON(w, 200, ctl(r).Status())
	}))
	m.HandleFunc("POST /api/embodiment/resume", a(func(w http.ResponseWriter, r *http.Request) {
		var in src
		if !read(w, r, &in) {
			return
		}
		ch, ok := who(w, r, in.Source)
		if !ok {
			return
		}
		if err := ctl(r).Resume(ch, time.Now()); err != nil {
			fail(w, 409, err.Error())
			return
		}
		writeJSON(w, 200, ctl(r).Status())
	}))
	// body adapter routes: the decoder stack and the body report telemetry; the body takes commands
	body := func(w http.ResponseWriter, r *http.Request) bool {
		_, ok := who(w, r, roleBody)
		return ok
	}
	m.HandleFunc("POST /api/embodiment/telemetry", a(func(w http.ResponseWriter, r *http.Request) {
		if !body(w, r) {
			return
		}
		var in embodiment.Telemetry
		if !read(w, r, &in) {
			return
		}
		writeJSON(w, 200, ctl(r).Report(in, time.Now()))
	}))
	m.HandleFunc("GET /api/embodiment/next", a(func(w http.ResponseWriter, r *http.Request) {
		if !body(w, r) {
			return
		}
		if cmd := ctl(r).Next(); cmd != nil {
			writeJSON(w, 200, cmd)
			return
		}
		w.WriteHeader(204)
	}))
	m.HandleFunc("POST /api/embodiment/done/{id}", a(func(w http.ResponseWriter, r *http.Request) {
		if !body(w, r) {
			return
		}
		id, ok := pathID(r, "id")
		var in src
		if !ok {
			fail(w, 400, "bad id")
			return
		}
		if !read(w, r, &in) {
			return
		}
		ctl(r).Done(id, in.OK, in.Detail, time.Now())
		writeJSON(w, 200, ctl(r).Status())
	}))
	m.HandleFunc("GET /api/embodiment/audit", a(func(w http.ResponseWriter, r *http.Request) {
		ctl(r) // make sure the controller (and its start entry) exists
		es, err := s.bodies().audit(acctOf(r).ID, intParam(r, "n", 200, 5000))
		detail := ""
		if err != nil {
			detail = err.Error()
		}
		writeJSON(w, 200, map[string]any{"verified": err == nil, "detail": detail, "entries": es})
	}))
}
