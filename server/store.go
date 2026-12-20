package main

import (
	"database/sql"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"time"

	_ "github.com/ncruces/go-sqlite3/driver"
	_ "github.com/ncruces/go-sqlite3/embed"
)

// Row is one database row as JSON-friendly values.
type Row = map[string]any

// Store wraps SQLite. One connection keeps writes serialized and simple.
type Store struct{ db *sql.DB }

// migrations are applied in order and never edited once released; new
// changes are added as new entries, so existing data always upgrades safely.
var migrations = []string{
	// 1: same tables as the original server, so nothing is lost on switch-over.
	`CREATE TABLE IF NOT EXISTS kv (k TEXT PRIMARY KEY, v TEXT);
CREATE TABLE IF NOT EXISTS devices (name TEXT PRIMARY KEY, last_seen REAL, status TEXT);
CREATE TABLE IF NOT EXISTS tasks (
  id INTEGER PRIMARY KEY AUTOINCREMENT, device TEXT, goal TEXT, source TEXT,
  status TEXT, created_at REAL, updated_at REAL, result TEXT);
CREATE TABLE IF NOT EXISTS schedules (
  id INTEGER PRIMARY KEY AUTOINCREMENT, device TEXT, goal TEXT, kind TEXT, time TEXT, days TEXT,
  run_at REAL, interval_min INTEGER, enabled INTEGER DEFAULT 1, last_run REAL DEFAULT 0, last_day TEXT DEFAULT '');
CREATE TABLE IF NOT EXISTS events (
  id TEXT PRIMARY KEY, device TEXT, at REAL, src TEXT, kind TEXT, pkg TEXT, label TEXT, text TEXT, meta TEXT);
CREATE INDEX IF NOT EXISTS idx_events_at ON events(at);
CREATE TABLE IF NOT EXISTS reports (id INTEGER PRIMARY KEY AUTOINCREMENT, device TEXT, at REAL, text TEXT);
CREATE TABLE IF NOT EXISTS kb_docs (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT, created_at REAL, chars INTEGER);
CREATE TABLE IF NOT EXISTS kb_chunks (id INTEGER PRIMARY KEY AUTOINCREMENT, doc_id INTEGER, idx INTEGER, text TEXT, embedding TEXT);`,
	// 2: memory snapshots pushed from the phone ("store memory in the AI").
	`CREATE TABLE IF NOT EXISTS memory_snapshots (
  id INTEGER PRIMARY KEY AUTOINCREMENT, device TEXT, at REAL, bytes INTEGER, sha256 TEXT, body BLOB);
CREATE INDEX IF NOT EXISTS idx_mem_at ON memory_snapshots(at);`,
	// 3: the Digital World (society, professions, economy, existence, partnerships).
	worldSchema,
	// 4: 3D coordinates for places in the Digital World.
	worldCoords,
	// 5: accounts for buyers (multi-user), Telegram pairing and invites; account_id on every private table.
	accountsSchema,
	// 6: external anchors of Legacy vaults (append-only: the newest record hash of each account's identity vault).
	`CREATE TABLE IF NOT EXISTS legacy_anchors (
  id INTEGER PRIMARY KEY AUTOINCREMENT, account_id INTEGER, version INTEGER, hash TEXT, at REAL);
CREATE INDEX IF NOT EXISTS idx_anchor_acct ON legacy_anchors(account_id, version);`,
	// 7: artificial embodiment: per-account profile and the hash-chained audit log (embodiment_api.go).
	embodimentSchema,
	// 8: waitlist for the free app (waitlist.go).
	waitlistSchema,
	// 9: resident dialogues written by a small model, outside the tick (dialogue.go).
	dialogueSchema,
	// 10: device sessions with roles (sessions.go).
	sessionsSchema,
	// 11: policy approvals (policy.go).
	policySchema,
}

// OpenStore opens (or creates) the database and applies pending migrations.
func OpenStore(dir string) (*Store, error) {
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return nil, err
	}
	path := filepath.Join(dir, "huzro.db")
	// Reuse the old database file if a previous server left one here.
	if _, err := os.Stat(path); os.IsNotExist(err) {
		if old := filepath.Join(dir, "nuckelavee.db"); fileExists(old) {
			path = old
		}
	}
	db, err := sql.Open("sqlite3", "file:"+path+"?_pragma=journal_mode(WAL)&_pragma=busy_timeout(5000)&_pragma=synchronous(NORMAL)")
	if err != nil {
		return nil, err
	}
	db.SetMaxOpenConns(1)
	s := &Store{db: db}
	if err := s.migrate(); err != nil {
		return nil, err
	}
	return s, nil
}

func fileExists(p string) bool { _, err := os.Stat(p); return err == nil }

func (s *Store) migrate() error {
	if _, err := s.db.Exec(`CREATE TABLE IF NOT EXISTS schema_migrations (version INTEGER PRIMARY KEY, applied_at REAL)`); err != nil {
		return err
	}
	var cur int
	_ = s.db.QueryRow(`SELECT COALESCE(MAX(version),0) FROM schema_migrations`).Scan(&cur)
	for i := cur; i < len(migrations); i++ {
		tx, err := s.db.Begin()
		if err != nil {
			return err
		}
		if _, err := tx.Exec(migrations[i]); err != nil {
			tx.Rollback()
			return fmt.Errorf("migration %d: %w", i+1, err)
		}
		if _, err := tx.Exec(`INSERT INTO schema_migrations(version,applied_at) VALUES(?,?)`, i+1, now()); err != nil {
			tx.Rollback()
			return err
		}
		if err := tx.Commit(); err != nil {
			return err
		}
	}
	return nil
}

// Close closes the database.
func (s *Store) Close() error { return s.db.Close() }

func now() float64 { return float64(time.Now().UnixNano()) / 1e9 }

// Exec runs a write and returns the last inserted id.
func (s *Store) Exec(q string, args ...any) (int64, error) {
	r, err := s.db.Exec(q, args...)
	if err != nil {
		return 0, err
	}
	id, _ := r.LastInsertId()
	return id, nil
}

// Query returns rows as maps (text columns as strings).
func (s *Store) Query(q string, args ...any) ([]Row, error) {
	rows, err := s.db.Query(q, args...)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	cols, _ := rows.Columns()
	out := []Row{}
	for rows.Next() {
		vals := make([]any, len(cols))
		ptrs := make([]any, len(cols))
		for i := range vals {
			ptrs[i] = &vals[i]
		}
		if err := rows.Scan(ptrs...); err != nil {
			return nil, err
		}
		r := Row{}
		for i, c := range cols {
			if b, ok := vals[i].([]byte); ok {
				r[c] = string(b)
			} else {
				r[c] = vals[i]
			}
		}
		out = append(out, r)
	}
	return out, rows.Err()
}

// One returns the first row or nil.
func (s *Store) One(q string, args ...any) Row {
	rs, err := s.Query(q, args...)
	if err != nil || len(rs) == 0 {
		return nil
	}
	return rs[0]
}

// Get reads a key-value setting.
func (s *Store) Get(k, def string) string {
	var v string
	if err := s.db.QueryRow(`SELECT v FROM kv WHERE k=?`, k).Scan(&v); err != nil {
		return def
	}
	return v
}

// Put saves a key-value setting.
func (s *Store) Put(k, v string) {
	_, _ = s.db.Exec(`INSERT INTO kv(k,v) VALUES(?,?) ON CONFLICT(k) DO UPDATE SET v=excluded.v`, k, v)
}

// AddTask creates a queued task.
func (s *Store) AddTask(acct int64, device, goal, source string) int64 {
	t := now()
	id, _ := s.Exec(`INSERT INTO tasks(device,goal,source,status,created_at,updated_at,result,account_id) VALUES(?,?,?,?,?,?,?,?)`,
		device, goal, source, "queued", t, t, "", acct)
	return id
}

// AddEvents stores a batch of activity log items from a phone; duplicates are ignored.
func (s *Store) AddEvents(acct int64, device string, items []any) int {
	tx, err := s.db.Begin()
	if err != nil {
		return 0
	}
	st, err := tx.Prepare(`INSERT OR IGNORE INTO events(id,device,at,src,kind,pkg,label,text,meta,account_id) VALUES(?,?,?,?,?,?,?,?,?,?)`)
	if err != nil {
		tx.Rollback()
		return 0
	}
	n := 0
	for _, it := range items {
		e, ok := it.(map[string]any)
		if !ok {
			continue
		}
		id := str(e["id"])
		at, ok := num(e["at"])
		if id == "" || !ok {
			continue
		}
		if acct != ownerID {
			id = device + ":" + id // event ids come from phones; keep them unique per account
		}
		meta, _ := json.Marshal(orEmpty(e["m"]))
		if _, err := st.Exec(id, device, at/1000.0, str(e["src"]), str(e["k"]), str(e["p"]), str(e["l"]), str(e["t"]), string(meta), acct); err == nil {
			n++
		}
	}
	st.Close()
	if tx.Commit() != nil {
		return 0
	}
	return n
}

func orEmpty(v any) any {
	if v == nil {
		return map[string]any{}
	}
	return v
}

// str turns a JSON value into a string ("" for nil).
func str(v any) string {
	switch t := v.(type) {
	case nil:
		return ""
	case string:
		return t
	case float64:
		if t == float64(int64(t)) {
			return fmt.Sprintf("%d", int64(t))
		}
		return fmt.Sprintf("%g", t)
	case json.Number:
		return t.String()
	default:
		return fmt.Sprint(t)
	}
}

// num turns a JSON value into a float.
func num(v any) (float64, bool) {
	switch t := v.(type) {
	case float64:
		return t, true
	case int64:
		return float64(t), true
	case int:
		return float64(t), true
	case string:
		var f float64
		_, err := fmt.Sscan(t, &f)
		return f, err == nil
	}
	return 0, false
}
