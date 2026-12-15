package main

import (
	"fmt"
	"net/http"
	"net/mail"
	"regexp"
	"strings"
	"time"
)

// The waitlist for the free Huzro app. The website posts sign-ups here; the owner gets each one on Telegram, sends
// the APK himself, and marks it sent. Only what is needed is kept: a name, one contact, the device, the page language.
// Optional answers: country, why they want to join, whether they want to collaborate (and with which skills), and
// where they heard of Huzro. The IP is never stored; only a salted hash is kept for abuse limits, and any entry can be
// deleted on request.

const waitlistSchema = `CREATE TABLE IF NOT EXISTS waitlist (
  id INTEGER PRIMARY KEY AUTOINCREMENT, at TEXT, name TEXT, contact TEXT, contact_key TEXT UNIQUE,
  platform TEXT, lang TEXT, country TEXT, reason TEXT, collab INTEGER DEFAULT 0, skills TEXT, source TEXT,
  ip_hash TEXT, status TEXT DEFAULT 'new', sent_at TEXT);
CREATE INDEX IF NOT EXISTS idx_waitlist_status ON waitlist(status, id);`

var waitlistPlatforms = map[string]bool{"android": true, "ios": true, "macos": true, "windows": true, "linux": true}

var waitlistSkills = map[string]bool{"code": true, "research": true, "design": true, "translation": true, "health": true,
	"law": true, "community": true, "testing": true}

var tgUser = regexp.MustCompile(`^@?[A-Za-z][A-Za-z0-9_]{4,31}$`)

// waitlistPhone accepts a phone or WhatsApp number written the way people write it (+62 812-3456-7890, 0812 3456 7890)
// and returns it with the spaces, dots, dashes and brackets taken out.
func waitlistPhone(p string) (string, bool) {
	var b strings.Builder
	for i, r := range strings.TrimSpace(p) {
		switch {
		case r >= '0' && r <= '9':
			b.WriteRune(r)
		case r == '+' && i == 0:
			b.WriteRune(r)
		case r == ' ' || r == '-' || r == '.' || r == '(' || r == ')':
		default:
			return "", false
		}
	}
	n := strings.TrimPrefix(b.String(), "+")
	if len(n) < 8 || len(n) > 15 {
		return "", false
	}
	return b.String(), true
}

// isPilot tells a Huzro for business pilot application from a sign-up for the free app. Pilot applications are
// kept apart from the free waitlist, so someone already waiting for the free app can still apply.
func isPilot(source string) bool { return strings.HasPrefix(source, "business-pilot") }

// waitlistContact accepts an email address or a Telegram username and returns it cleaned, with a lower-case key used
// to refuse duplicates.
func waitlistContact(c string) (clean, key string, ok bool) {
	c = strings.TrimSpace(c)
	c = strings.TrimPrefix(strings.TrimPrefix(c, "https://t.me/"), "t.me/")
	if len(c) > 120 || c == "" {
		return "", "", false
	}
	if strings.Contains(c, "@") && !strings.HasPrefix(c, "@") {
		a, err := mail.ParseAddress(c)
		if err != nil || a.Address != c || !strings.Contains(c[strings.LastIndex(c, "@"):], ".") {
			return "", "", false
		}
		return c, "e:" + strings.ToLower(c), true
	}
	if tgUser.MatchString(c) {
		c = "@" + strings.TrimPrefix(c, "@")
		return c, "t:" + strings.ToLower(c), true
	}
	return "", "", false
}

// waitlistOrigin allows the Huzro website and its language subdomains, plus any origins in WAITLIST_ORIGINS.
func (s *Server) waitlistOrigin(o string) bool {
	if o == "https://huzro.com" || (len(o) > 19 && strings.HasPrefix(o, "https://") && strings.HasSuffix(o, ".huzro.com") && !strings.ContainsAny(o[8:len(o)-10], "/:@")) {
		return true
	}
	for _, x := range s.cfg.WaitlistOrigins {
		if o == x {
			return true
		}
	}
	return false
}

func (s *Server) waitlistRoutes(m *http.ServeMux, o func(http.HandlerFunc) http.HandlerFunc) {
	cors := func(w http.ResponseWriter, r *http.Request) {
		if org := r.Header.Get("origin"); s.waitlistOrigin(org) {
			w.Header().Set("access-control-allow-origin", org)
			w.Header().Set("vary", "origin")
			w.Header().Set("access-control-allow-methods", "POST, OPTIONS")
			w.Header().Set("access-control-allow-headers", "content-type")
			w.Header().Set("access-control-max-age", "86400")
		}
	}
	m.HandleFunc("OPTIONS /api/public/waitlist", func(w http.ResponseWriter, r *http.Request) {
		cors(w, r)
		w.WriteHeader(204)
	})
	m.HandleFunc("POST /api/public/waitlist", func(w http.ResponseWriter, r *http.Request) {
		cors(w, r)
		if org := r.Header.Get("origin"); org != "" && !s.waitlistOrigin(org) {
			fail(w, 403, "sign up on huzro.com")
			return
		}
		var in struct {
			Name     string   `json:"name"`
			Contact  string   `json:"contact"`
			Platform string   `json:"platform"`
			Lang     string   `json:"lang"`
			Country  string   `json:"country"`
			Reason   string   `json:"reason"`
			Collab   bool     `json:"collaborate"`
			Skills   []string `json:"skills"`
			Source   string   `json:"source"`
			Phone    string   `json:"phone"`   // the business pilot asks for a WhatsApp or phone number
			Website  string   `json:"website"` // honeypot: people never see this field
		}
		if readJSON(r, 8192, &in) != nil {
			fail(w, 400, "bad body")
			return
		}
		ip := s.clientIP(r)
		if !guard.allow("waitlist:"+ip, 5, time.Hour) || !guard.allow("waitlist:all", 300, time.Hour) {
			w.Header().Set("retry-after", "3600")
			fail(w, 429, "too many sign-ups from here; try again later")
			return
		}
		if in.Website != "" { // a bot filled the hidden field: answer as if it worked, store nothing
			writeJSON(w, 200, map[string]any{"ok": true})
			return
		}
		name := strings.Join(strings.Fields(in.Name), " ")
		if name == "" || len([]rune(name)) > 80 {
			fail(w, 400, "please enter your name (up to 80 characters)")
			return
		}
		contact, key, ok := waitlistContact(in.Contact)
		if !ok {
			fail(w, 400, "please enter an email address or a Telegram username")
			return
		}
		plat := strings.ToLower(strings.TrimSpace(in.Platform))
		if !waitlistPlatforms[plat] {
			fail(w, 400, "unknown platform")
			return
		}
		lang := strings.ToLower(strings.TrimSpace(in.Lang))
		if len(lang) > 8 {
			lang = ""
		}
		clip := func(v string, n int) (string, bool) {
			v = strings.TrimSpace(v)
			return v, len([]rune(v)) <= n
		}
		country, ok1 := clip(in.Country, 60)
		reason, ok2 := clip(in.Reason, 600)
		source, ok3 := clip(in.Source, 80)
		if !ok1 || !ok2 || !ok3 {
			fail(w, 400, "an answer is too long")
			return
		}
		pilot := isPilot(source)
		phone := ""
		if pilot {
			p, ok := waitlistPhone(in.Phone)
			if !ok {
				fail(w, 400, "please enter a WhatsApp or phone number")
				return
			}
			phone, key = p, "b"+key
		}
		skills := []string{}
		for _, k := range in.Skills {
			if k = strings.ToLower(strings.TrimSpace(k)); waitlistSkills[k] && len(skills) < len(waitlistSkills) {
				skills = append(skills, k)
			}
		}
		if prev := s.db.One(`SELECT id FROM waitlist WHERE contact_key=?`, key); prev != nil {
			if pilot && s.tg != nil { // the owner still hears about it: the second form may say something new
				s.tg.Send(fmt.Sprintf("Business pilot: applied again (first #%v)\n%s · %s · WA %s\n%s", prev["id"], name, contact, phone, reason), nil)
			}
			writeJSON(w, 200, map[string]any{"ok": true, "already": true})
			return
		}
		if pilot && !strings.HasPrefix(reason, "WA:") {
			reason = strings.TrimSpace("WA: " + phone + "\n" + reason)
		}
		now := time.Now().UTC().Format(time.RFC3339)
		collab := 0
		if in.Collab {
			collab = 1
		}
		id, err := s.db.Exec(`INSERT INTO waitlist (at,name,contact,contact_key,platform,lang,country,reason,collab,skills,source,ip_hash)
VALUES (?,?,?,?,?,?,?,?,?,?,?,?)`, now, name, contact, key, plat, lang, country, reason, collab, strings.Join(skills, ","), source,
			hashToken(s.cfg.Token + "|" + ip)[:16])
		if err != nil {
			writeJSON(w, 200, map[string]any{"ok": true, "already": true}) // a parallel duplicate
			return
		}
		if s.tg != nil && pilot {
			s.tg.Send(fmt.Sprintf("New business pilot application #%d\n%s · %s\nPage: %s · city: %s\n%s\nReply to them, then /sent %d when they have the app",
				id, name, contact, orDash(lang), orDash(country), reason, id), nil)
		} else if s.tg != nil {
			msg := fmt.Sprintf("New waitlist sign-up #%d\n%s · %s\nDevice: %s · country: %s · page: %s", id, name, contact, plat, orDash(country), orDash(lang))
			if collab == 1 {
				msg += "\nWants to collaborate: " + orDash(strings.Join(skills, ", "))
			}
			if reason != "" {
				msg += "\nWhy: " + reason
			}
			if source != "" {
				msg += "\nHeard from: " + source
			}
			s.tg.Send(msg+fmt.Sprintf("\nSend the app, then /sent %d", id), nil)
		}
		writeJSON(w, 200, map[string]any{"ok": true})
	})

	m.HandleFunc("GET /api/waitlist", o(func(w http.ResponseWriter, r *http.Request) {
		rows, _ := s.db.Query(`SELECT id,at,name,contact,platform,lang,country,reason,collab,skills,source,status,sent_at FROM waitlist ORDER BY id DESC LIMIT 1000`)
		writeJSON(w, 200, rows)
	}))
	m.HandleFunc("POST /api/waitlist/{id}/sent", o(func(w http.ResponseWriter, r *http.Request) {
		id, ok := pathID(r, "id")
		if !ok || !s.waitlistMarkSent(id) {
			fail(w, 404, "no such entry")
			return
		}
		writeJSON(w, 200, map[string]any{"ok": true})
	}))
	m.HandleFunc("DELETE /api/waitlist/{id}", o(func(w http.ResponseWriter, r *http.Request) {
		id, ok := pathID(r, "id")
		if !ok {
			fail(w, 404, "no such entry")
			return
		}
		if s.db.One(`SELECT 1 FROM waitlist WHERE id=?`, id) == nil {
			fail(w, 404, "no such entry")
			return
		}
		_, _ = s.db.Exec(`DELETE FROM waitlist WHERE id=?`, id)
		writeJSON(w, 200, map[string]any{"ok": true})
	}))
}

func (s *Server) waitlistMarkSent(id int64) bool {
	if s.db.One(`SELECT 1 FROM waitlist WHERE id=?`, id) == nil {
		return false
	}
	_, err := s.db.Exec(`UPDATE waitlist SET status='sent', sent_at=? WHERE id=?`, time.Now().UTC().Format(time.RFC3339), id)
	return err == nil
}

// waitlistText is the owner's /waitlist answer on Telegram: the newest entries still waiting for the app.
func (s *Server) waitlistText() string {
	rows, _ := s.db.Query(`SELECT id,name,contact,platform,collab FROM waitlist WHERE status='new' ORDER BY id LIMIT 20`)
	if len(rows) == 0 {
		return "Nobody is waiting. New sign-ups arrive here as they come."
	}
	lines := []string{"Waiting for the app (oldest first):"}
	for _, r := range rows {
		c := ""
		if toInt(r["collab"]) == 1 {
			c = " · wants to collaborate"
		}
		lines = append(lines, fmt.Sprintf("#%v %s · %s · %s%s", r["id"], str(r["name"]), str(r["contact"]), str(r["platform"]), c))
	}
	return strings.Join(lines, "\n") + "\n\nAfter sending: /sent <number>"
}
