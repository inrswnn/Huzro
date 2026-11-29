package main

import (
	"context"
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/hex"
	"fmt"
	"math/big"
	"net/http"
	"strings"
	"sync"
	"time"
)

// Accounts: one server, many buyers. Account 1 is the owner (HUZRO_TOKEN, all data that existed
// before 1.2.0). Every other account is a buyer with its own token, phones, tasks, schedules,
// logs, knowledge base and memory. A buyer never sees another buyer's data, and the owner (admin)
// sees only the list of buyers and whether their phones are online, never their private data.

const ownerID int64 = 1

const accountsSchema = `
CREATE TABLE IF NOT EXISTS accounts (
  id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT, role TEXT DEFAULT 'member', token_hash TEXT,
  status TEXT DEFAULT 'active', licence_until REAL DEFAULT 0, tg_chat TEXT DEFAULT '',
  created_at REAL, last_seen REAL DEFAULT 0);
CREATE UNIQUE INDEX IF NOT EXISTS idx_accounts_token ON accounts(token_hash) WHERE token_hash IS NOT NULL AND token_hash<>'';
CREATE UNIQUE INDEX IF NOT EXISTS idx_accounts_tg ON accounts(tg_chat) WHERE tg_chat IS NOT NULL AND tg_chat<>'';
INSERT OR IGNORE INTO accounts(id,name,role,status,created_at) VALUES(1,'Owner','owner','active',0);
CREATE TABLE IF NOT EXISTS invites (code_hash TEXT PRIMARY KEY, account_id INTEGER, expires REAL, used_at REAL DEFAULT 0, created_at REAL);
CREATE TABLE IF NOT EXISTS pair_codes (code TEXT PRIMARY KEY, account_id INTEGER, expires REAL);
ALTER TABLE devices ADD COLUMN account_id INTEGER NOT NULL DEFAULT 1;
ALTER TABLE tasks ADD COLUMN account_id INTEGER NOT NULL DEFAULT 1;
ALTER TABLE schedules ADD COLUMN account_id INTEGER NOT NULL DEFAULT 1;
ALTER TABLE events ADD COLUMN account_id INTEGER NOT NULL DEFAULT 1;
ALTER TABLE reports ADD COLUMN account_id INTEGER NOT NULL DEFAULT 1;
ALTER TABLE memory_snapshots ADD COLUMN account_id INTEGER NOT NULL DEFAULT 1;
ALTER TABLE kb_docs ADD COLUMN account_id INTEGER NOT NULL DEFAULT 1;
CREATE INDEX IF NOT EXISTS idx_tasks_acct ON tasks(account_id, id);
CREATE INDEX IF NOT EXISTS idx_events_acct ON events(account_id, at);`

// Account is the caller behind a request or a Telegram chat.
type Account struct {
	ID   int64
	Name string
	Role string
}

func (a Account) Owner() bool { return a.ID == ownerID }

type ctxKey struct{}

func withAccount(r *http.Request, a Account) *http.Request {
	return r.WithContext(context.WithValue(r.Context(), ctxKey{}, a))
}

func acctOf(r *http.Request) Account {
	a, _ := r.Context().Value(ctxKey{}).(Account)
	return a
}

func hashToken(tok string) string {
	h := sha256.Sum256([]byte(tok))
	return hex.EncodeToString(h[:])
}

func randToken() string {
	b := make([]byte, 24)
	_, _ = rand.Read(b)
	return "hz_" + hex.EncodeToString(b)
}

// codeAlphabet avoids look-alike characters (0/O, 1/I/L) so codes are easy to type.
const codeAlphabet = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"

func randCode(n int) string {
	var sb strings.Builder
	max := big.NewInt(int64(len(codeAlphabet)))
	for i := 0; i < n; i++ {
		v, _ := rand.Int(rand.Reader, max)
		sb.WriteByte(codeAlphabet[v.Int64()])
	}
	return sb.String()
}

func normCode(s string) string {
	s = strings.ToUpper(strings.TrimSpace(s))
	s = strings.NewReplacer("-", "", " ", "", "HZ", "").Replace(s)
	return s
}

// resolveToken returns the account for a token: the owner token from the environment, or a buyer token.
func (s *Server) resolveToken(tok string) (Account, bool) {
	if tok == "" {
		return Account{}, false
	}
	if subtle.ConstantTimeCompare([]byte(tok), []byte(s.cfg.Token)) == 1 {
		return Account{ID: ownerID, Name: "Owner", Role: "owner"}, true
	}
	row := s.db.One(`SELECT id,name,role,status,licence_until FROM accounts WHERE token_hash=? AND id<>1`, hashToken(tok))
	if row == nil || str(row["status"]) != "active" {
		return Account{}, false
	}
	if until, _ := num(row["licence_until"]); until > 0 && until < now() {
		return Account{}, false // licence expired
	}
	id, _ := num(row["id"])
	_, _ = s.db.Exec(`UPDATE accounts SET last_seen=? WHERE id=?`, now(), int64(id))
	return Account{ID: int64(id), Name: str(row["name"]), Role: str(row["role"])}, true
}

// Device keys: the owner's phones keep their plain names (so nothing changes for existing phones);
// a buyer's phone is stored as "a<id>/<name>", which keeps names unique across accounts.
func devKey(acct int64, name string) string {
	// "/" is reserved for account prefixes (phones cannot register it), so a name taken from a URL can never
	// address another account's phone; without this the owner, whose keys have no prefix, could reach "a5/Phone".
	name = strings.ReplaceAll(name, "/", "-")
	if name == "" {
		return ""
	}
	if acct == ownerID {
		return name
	}
	return fmt.Sprintf("a%d/%s", acct, name)
}

func devAcct(key string) int64 {
	if strings.HasPrefix(key, "a") {
		if i := strings.IndexByte(key, '/'); i > 1 {
			var id int64
			if _, err := fmt.Sscanf(key[1:i], "%d", &id); err == nil && id > 1 {
				return id
			}
		}
	}
	return ownerID
}

func devName(key string) string {
	if devAcct(key) != ownerID {
		return key[strings.IndexByte(key, '/')+1:]
	}
	return key
}

// limiter is a tiny in-memory rate limiter for invite and pairing attempts.
type limiter struct {
	mu   sync.Mutex
	hits map[string][]time.Time
}

func (l *limiter) allow(key string, n int, per time.Duration) bool {
	l.mu.Lock()
	defer l.mu.Unlock()
	if l.hits == nil {
		l.hits = map[string][]time.Time{}
	}
	cut := time.Now().Add(-per)
	keep := l.hits[key][:0]
	for _, t := range l.hits[key] {
		if t.After(cut) {
			keep = append(keep, t)
		}
	}
	if len(keep) >= n {
		l.hits[key] = keep
		return false
	}
	l.hits[key] = append(keep, time.Now())
	return true
}

// count returns how many hits a key has had within per, without recording one.
func (l *limiter) count(key string, per time.Duration) int {
	l.mu.Lock()
	defer l.mu.Unlock()
	cut, n := time.Now().Add(-per), 0
	for _, t := range l.hits[key] {
		if t.After(cut) {
			n++
		}
	}
	return n
}

var guard = &limiter{}

// CreateInvite makes a buyer account and a one-time invite code (valid for days). Only the code is shown;
// the buyer turns it into their own token at /join, so the owner never sees a buyer's token.
func (s *Server) CreateInvite(name string, licenceDays int) (int64, string, error) {
	name = strings.TrimSpace(name)
	if name == "" {
		return 0, "", fmt.Errorf("name is empty")
	}
	if r := []rune(name); len(r) > 60 {
		name = string(r[:60])
	}
	lic := 0.0
	if licenceDays > 0 {
		lic = now() + float64(licenceDays)*86400
	}
	id, err := s.db.Exec(`INSERT INTO accounts(name,role,status,licence_until,created_at) VALUES(?,?,?,?,?)`, name, "member", "active", lic, now())
	if err != nil {
		return 0, "", err
	}
	code := randCode(10)
	if _, err := s.db.Exec(`INSERT INTO invites(code_hash,account_id,expires,created_at) VALUES(?,?,?,?)`, hashToken(code), id, now()+7*86400, now()); err != nil {
		return 0, "", err
	}
	return id, "HZ-" + code[:5] + "-" + code[5:], nil
}

// RedeemInvite turns an unused invite into the buyer's token. The token is returned once and only its hash is kept.
func (s *Server) RedeemInvite(code string) (Account, string, error) {
	c := normCode(code)
	row := s.db.One(`SELECT account_id, expires, used_at FROM invites WHERE code_hash=?`, hashToken(c))
	if row == nil {
		return Account{}, "", fmt.Errorf("invite code not found")
	}
	if used, _ := num(row["used_at"]); used > 0 {
		return Account{}, "", fmt.Errorf("invite code already used")
	}
	if exp, _ := num(row["expires"]); exp < now() {
		return Account{}, "", fmt.Errorf("invite code expired")
	}
	id, _ := num(row["account_id"])
	tok := randToken()
	if _, err := s.db.Exec(`UPDATE accounts SET token_hash=? WHERE id=?`, hashToken(tok), int64(id)); err != nil {
		return Account{}, "", err
	}
	_, _ = s.db.Exec(`UPDATE invites SET used_at=? WHERE code_hash=?`, now(), hashToken(c))
	a := s.db.One(`SELECT name FROM accounts WHERE id=?`, int64(id))
	return Account{ID: int64(id), Name: str(a["name"]), Role: "member"}, tok, nil
}

// NewPairCode makes a 10-minute code the account sends to the bot as /link CODE.
func (s *Server) NewPairCode(acct int64) (string, float64) {
	_, _ = s.db.Exec(`DELETE FROM pair_codes WHERE account_id=? OR expires<?`, acct, now())
	code := randCode(6)
	exp := now() + 600
	_, _ = s.db.Exec(`INSERT INTO pair_codes(code,account_id,expires) VALUES(?,?,?)`, code, acct, exp)
	return "HZ-" + code, exp
}

// LinkTelegram binds a Telegram chat to the account that made the pairing code.
func (s *Server) LinkTelegram(code, chat string) (Account, error) {
	c := normCode(code)
	row := s.db.One(`SELECT account_id, expires FROM pair_codes WHERE code=?`, c)
	if row == nil {
		return Account{}, fmt.Errorf("code not found")
	}
	_, _ = s.db.Exec(`DELETE FROM pair_codes WHERE code=?`, c)
	if exp, _ := num(row["expires"]); exp < now() {
		return Account{}, fmt.Errorf("code expired")
	}
	id, _ := num(row["account_id"])
	a := s.db.One(`SELECT id,name,role,status FROM accounts WHERE id=?`, int64(id))
	if a == nil || str(a["status"]) != "active" {
		return Account{}, fmt.Errorf("account not active")
	}
	_, _ = s.db.Exec(`UPDATE accounts SET tg_chat='' WHERE tg_chat=?`, chat) // a chat belongs to one account
	if _, err := s.db.Exec(`UPDATE accounts SET tg_chat=? WHERE id=?`, chat, int64(id)); err != nil {
		return Account{}, err
	}
	if int64(id) == ownerID {
		s.db.Put("tg_chat", chat)
	}
	return Account{ID: int64(id), Name: str(a["name"]), Role: str(a["role"])}, nil
}

// UnlinkTelegram removes the account's Telegram chat.
func (s *Server) UnlinkTelegram(acct int64) {
	_, _ = s.db.Exec(`UPDATE accounts SET tg_chat='' WHERE id=?`, acct)
	if acct == ownerID {
		s.db.Put("tg_chat", "")
	}
}

// accountForChat finds the active account linked to a Telegram chat.
func (s *Server) accountForChat(chat string) (Account, bool) {
	if chat == "" {
		return Account{}, false
	}
	if chat == s.ownerChat() {
		return Account{ID: ownerID, Name: "Owner", Role: "owner"}, true
	}
	row := s.db.One(`SELECT id,name,role,status FROM accounts WHERE tg_chat=? AND id<>1`, chat)
	if row == nil || str(row["status"]) != "active" {
		return Account{}, false
	}
	id, _ := num(row["id"])
	return Account{ID: int64(id), Name: str(row["name"]), Role: str(row["role"])}, true
}

// ownerChat is TELEGRAM_CHAT_ID if set, else the chat that claimed the bot.
func (s *Server) ownerChat() string {
	if s.cfg.TelegramChat != "" {
		return s.cfg.TelegramChat
	}
	if r := s.db.One(`SELECT tg_chat FROM accounts WHERE id=1`); r != nil && str(r["tg_chat"]) != "" {
		return str(r["tg_chat"])
	}
	return s.db.Get("tg_chat", "")
}

// ownerClaimCode returns the one-time code that lets the owner claim the Telegram bot, or "" once an owner chat is set.
func (s *Server) ownerClaimCode() string {
	if s.ownerChat() != "" {
		return ""
	}
	c := s.db.Get("tg_claim", "")
	if c == "" {
		c = randCode(12)
		s.db.Put("tg_claim", c)
	}
	return c
}

// claimOwnerChat makes chat the owner's Telegram chat if code is the current claim code. The code then expires.
func (s *Server) claimOwnerChat(chat, code string) bool {
	want := s.ownerClaimCode()
	got := strings.ToUpper(strings.NewReplacer(" ", "", "-", "").Replace(code))
	if want == "" || subtle.ConstantTimeCompare([]byte(got), []byte(want)) != 1 {
		return false
	}
	s.db.Put("tg_chat", chat)
	_, _ = s.db.Exec(`UPDATE accounts SET tg_chat=? WHERE id=1`, chat)
	s.db.Put("tg_claim", "")
	return true
}

// chatFor returns the Telegram chat of an account ("" if none).
func (s *Server) chatFor(acct int64) string {
	if acct == ownerID {
		return s.ownerChat()
	}
	if r := s.db.One(`SELECT tg_chat,status FROM accounts WHERE id=?`, acct); r != nil && str(r["status"]) == "active" {
		return str(r["tg_chat"])
	}
	return ""
}

// syncOwnerChat copies the chat that claimed the bot before 1.2.0 into the owner account.
func (s *Server) syncOwnerChat() {
	if c := s.db.Get("tg_chat", ""); c != "" {
		_, _ = s.db.Exec(`UPDATE accounts SET tg_chat=? WHERE id=1 AND (tg_chat IS NULL OR tg_chat='')`, c)
	}
}

// AccountList is the owner's view of buyers: no tokens, no private data.
func (s *Server) AccountList() []map[string]any {
	rows, _ := s.db.Query(`SELECT id,name,role,status,licence_until,created_at,last_seen,
	  (tg_chat IS NOT NULL AND tg_chat<>'') AS telegram, (token_hash IS NOT NULL AND token_hash<>'') AS joined
	  FROM accounts WHERE id<>1 ORDER BY id`)
	out := []map[string]any{}
	for _, r := range rows {
		id, _ := num(r["id"])
		online := 0
		for _, k := range s.hub.OnlineAll() {
			if devAcct(k) == int64(id) {
				online++
			}
		}
		r["phones_online"] = online
		out = append(out, r)
	}
	return out
}

func (s *Server) setStatus(id int64, status string) bool {
	if id == ownerID {
		return false
	}
	n, _ := s.db.Exec(`UPDATE accounts SET status=? WHERE id=?`, status, id)
	if status != "active" {
		s.hub.DropAccount(id)
	}
	return n >= 0 && s.db.One(`SELECT id FROM accounts WHERE id=?`, id) != nil
}

// clientIP is the visitor address (Cloudflare sends it in CF-Connecting-IP).
// clientIP is the connection address, or the address in TRUST_PROXY_HEADER when a trusted proxy sets it.
// The header is never trusted by default, because any client can send it.
func (s *Server) clientIP(r *http.Request) string {
	if h := s.cfg.TrustProxyHeader; h != "" {
		if ip := strings.TrimSpace(r.Header.Get(h)); ip != "" {
			return ip
		}
	}
	host := r.RemoteAddr
	if i := strings.LastIndexByte(host, ':'); i > 0 {
		host = host[:i]
	}
	return host
}
