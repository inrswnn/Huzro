package main

// Policy approvals (roadmap Stage 6). The owner says which kinds of action may go without asking each time, with a
// daily cap: "info resi", "ongkir", "stok" answered automatically up to 200 a day, say. Anything about money
// (refunds, cancellations, discounts, price changes, payments, transfers) always asks, whatever the policy says.
//
//	GET  /api/policy              the account's rules and today's counts (any device may read)
//	PUT  /api/policy {rules:[…]}  replace the rules (account token or an admin device)
//	POST /api/policy/use {intent} ask before one automatic action: {auto:true, left} counts it against today's cap,
//	                              {auto:false, reason} means ask the owner (account token or an admin device)
//
// The counter is the server's, so several computers of one shop share one cap. Days follow Western Indonesia time.

import (
	"encoding/json"
	"net/http"
	"regexp"
	"strings"
	"sync"
	"time"
)

const policySchema = `
CREATE TABLE IF NOT EXISTS policies (account_id INTEGER PRIMARY KEY, rules TEXT NOT NULL, updated_at REAL);
CREATE TABLE IF NOT EXISTS policy_use (account_id INTEGER, day TEXT, intent TEXT, n INTEGER DEFAULT 0,
  PRIMARY KEY (account_id, day, intent));`

type PolicyRule struct {
	Intent   string `json:"intent"`
	Label    string `json:"label,omitempty"`
	Auto     bool   `json:"auto"`
	DailyCap int    `json:"daily_cap"`
}

// moneyIntents never run without asking.
var moneyIntents = map[string]bool{
	"refund": true, "cancel": true, "discount": true, "price_change": true, "payment": true, "transfer": true,
	"money": true, "voucher": true, "compensation": true,
}

var intentRe = regexp.MustCompile(`^[a-z][a-z0-9_]{1,39}$`)

var policyMu sync.Mutex

var wib = time.FixedZone("WIB", 7*3600)

func policyDay(t time.Time) string { return t.In(wib).Format("2006-01-02") }

func (s *Server) policyRules(acct int64) []PolicyRule {
	row := s.db.One(`SELECT rules FROM policies WHERE account_id=?`, acct)
	var rules []PolicyRule
	if row != nil {
		_ = json.Unmarshal([]byte(str(row["rules"])), &rules)
	}
	return rules
}

func (s *Server) policyRoutes(m *http.ServeMux, a func(http.HandlerFunc) http.HandlerFunc) {
	m.HandleFunc("GET /api/policy", a(func(w http.ResponseWriter, r *http.Request) {
		acct := acctOf(r).ID
		used := map[string]int{}
		rows, _ := s.db.Query(`SELECT intent,n FROM policy_use WHERE account_id=? AND day=?`, acct, policyDay(time.Now()))
		for _, x := range rows {
			n, _ := num(x["n"])
			used[str(x["intent"])] = int(n)
		}
		writeJSON(w, 200, map[string]any{"rules": s.policyRules(acct), "used_today": used, "always_ask": keysOf(moneyIntents)})
	}))
	m.HandleFunc("PUT /api/policy", a(func(w http.ResponseWriter, r *http.Request) {
		var in struct {
			Rules []PolicyRule `json:"rules"`
		}
		if readJSON(r, 64<<10, &in) != nil || len(in.Rules) > 100 {
			fail(w, 400, "send {\"rules\": [{intent, label, auto, daily_cap}]}, at most 100")
			return
		}
		seen := map[string]bool{}
		for i := range in.Rules {
			p := &in.Rules[i]
			p.Intent = strings.ToLower(strings.TrimSpace(p.Intent))
			p.Label = clip(strings.TrimSpace(p.Label), 80)
			if !intentRe.MatchString(p.Intent) || seen[p.Intent] {
				fail(w, 400, "each rule needs its own intent: lowercase letters, digits and _")
				return
			}
			seen[p.Intent] = true
			if p.DailyCap < 0 || p.DailyCap > 5000 {
				fail(w, 400, "daily_cap must be 0 to 5000")
				return
			}
			if p.Auto && moneyIntents[p.Intent] {
				fail(w, 400, "\""+p.Intent+"\" is about money and always asks")
				return
			}
			if p.Auto && p.DailyCap == 0 {
				fail(w, 400, "an automatic rule needs a daily cap above 0")
				return
			}
		}
		b, _ := json.Marshal(in.Rules)
		if _, err := s.db.Exec(`INSERT INTO policies(account_id,rules,updated_at) VALUES(?,?,?)
			ON CONFLICT(account_id) DO UPDATE SET rules=excluded.rules, updated_at=excluded.updated_at`, acctOf(r).ID, string(b), now()); err != nil {
			fail(w, 500, "could not save the rules")
			return
		}
		writeJSON(w, 200, map[string]any{"rules": in.Rules})
	}))
	m.HandleFunc("POST /api/policy/use", a(func(w http.ResponseWriter, r *http.Request) {
		var in struct {
			Intent string `json:"intent"`
		}
		if readJSON(r, 1<<10, &in) != nil {
			fail(w, 400, "send {\"intent\": \"…\"}")
			return
		}
		intent := strings.ToLower(strings.TrimSpace(in.Intent))
		acct := acctOf(r).ID
		ask := func(why string) { writeJSON(w, 200, map[string]any{"auto": false, "reason": why}) }
		if moneyIntents[intent] || !intentRe.MatchString(intent) {
			ask("about money or not a known kind: ask the owner")
			return
		}
		var rule *PolicyRule
		for _, p := range s.policyRules(acct) {
			if p.Intent == intent {
				p := p
				rule = &p
			}
		}
		if rule == nil || !rule.Auto {
			ask("no automatic rule for this kind: ask the owner")
			return
		}
		policyMu.Lock()
		defer policyMu.Unlock()
		day := policyDay(time.Now())
		row := s.db.One(`SELECT n FROM policy_use WHERE account_id=? AND day=? AND intent=?`, acct, day, intent)
		used := 0
		if row != nil {
			n, _ := num(row["n"])
			used = int(n)
		}
		if used >= rule.DailyCap {
			ask("today's cap is used up: ask the owner")
			return
		}
		if _, err := s.db.Exec(`INSERT INTO policy_use(account_id,day,intent,n) VALUES(?,?,?,1)
			ON CONFLICT(account_id,day,intent) DO UPDATE SET n=n+1`, acct, day, intent); err != nil {
			ask("could not count it: ask the owner")
			return
		}
		writeJSON(w, 200, map[string]any{"auto": true, "left": rule.DailyCap - used - 1})
	}))
}

func keysOf(m map[string]bool) []string {
	out := make([]string, 0, len(m))
	for k := range m {
		out = append(out, k)
	}
	return out
}
