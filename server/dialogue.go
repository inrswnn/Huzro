package main

// Resident dialogues (1.5.1). After the world records a meeting between two residents, a small model writes the
// few lines they said, so a resident can later tell a visitor what was actually talked about.
//
// The dialogues live in their own table and are written outside the world's tick: they use none of the world's
// randomness and change none of its state, so the simulation runs exactly as it would without them. Only text is
// added. A few meetings per hour are written (DIALOGUE_PER_HOUR), the rest keep their one-line summary.

import (
	"fmt"
	"log"
	"strings"
	"time"
)

const dialogueSchema = `CREATE TABLE IF NOT EXISTS w_dialogues (
  event_id INTEGER PRIMARY KEY, at REAL, a INTEGER, b INTEGER, location_id INTEGER, text TEXT);
CREATE INDEX IF NOT EXISTS idx_w_dlg_a ON w_dialogues(a, event_id);
CREATE INDEX IF NOT EXISTS idx_w_dlg_b ON w_dialogues(b, event_id);`

const dialoguePrompt = `Write the short conversation two residents of Huzro World, a fictional digital world, just had.
- %s (%s; interested in %s)
- %s (%s; interested in %s)
- Place: %s
- What happened: %s

Write 2 to 4 lines, each "Name: words", alternating, natural and specific, in English. They are digital residents,
not humans, and they never mention real people, the people who built Huzro, or anything harmful. Output the lines only.`

func (s *Server) dialoguesOn() bool {
	return s.cfg.WorldDialogue && s.cfg.ChatKey != "" && s.world != nil
}

// runDialogues writes dialogues for recent meetings, at most DialoguePerHour of them, until stop is closed.
func (s *Server) runDialogues(stop <-chan struct{}) {
	every := time.Hour / time.Duration(max(1, s.cfg.DialoguePerHour))
	t := time.NewTicker(every)
	defer t.Stop()
	for {
		select {
		case <-stop:
			return
		case <-t.C:
			if s.dialoguesOn() {
				if err := s.writeOneDialogue(); err != nil {
					log.Printf("dialogue: %v", err)
				}
			}
		}
	}
}

// writeOneDialogue picks the newest meeting of the last hour that has no dialogue yet and writes one.
func (s *Server) writeOneDialogue() error {
	owner := toInt(s.db.Get("owner_entity", "0"))
	ev := s.db.One(`SELECT e.id,e.entity_id,e.other_id,e.location_id,e.text FROM w_events e
LEFT JOIN w_dialogues d ON d.event_id=e.id
WHERE e.kind='entity_interacted' AND d.event_id IS NULL AND e.entity_id<>? AND e.other_id<>? AND e.at>?
ORDER BY e.id DESC LIMIT 1`, owner, owner, float64(time.Now().Add(-time.Hour).Unix()))
	if ev == nil {
		return nil
	}
	a, b := toInt(ev["entity_id"]), toInt(ev["other_id"])
	who := func(id int64) (string, string) {
		r := s.db.One(`SELECT name,profession FROM w_entities WHERE id=?`, id)
		if r == nil {
			return "", ""
		}
		return str(r["name"]), orDash(str(r["profession"]))
	}
	an, ap := who(a)
	bn, bp := who(b)
	if an == "" || bn == "" {
		return nil
	}
	place := "the world"
	if l := s.db.One(`SELECT name FROM w_locations WHERE id=?`, toInt(ev["location_id"])); l != nil {
		place = str(l["name"])
	}
	prompt := fmt.Sprintf(dialoguePrompt, an, ap, s.interestsFor(an), bn, bp, s.interestsFor(bn), place, str(ev["text"]))
	out := postJSON(s.httpc, s.cfg.ChatURL+"/chat/completions", s.cfg.ChatKey, map[string]any{"model": s.cfg.ChatModel,
		"max_tokens": 220, "temperature": 0.9, "messages": []any{map[string]any{"role": "user", "content": prompt}}}, 45*time.Second)
	text := ""
	if ch, _ := out["choices"].([]any); len(ch) > 0 {
		c, _ := ch[0].(map[string]any)
		m, _ := c["message"].(map[string]any)
		text = tidyDialogue(cleanReply(str(m["content"])), an, bn)
	}
	if text == "" {
		return fmt.Errorf("no dialogue for event %d", toInt(ev["id"]))
	}
	_, err := s.db.Exec(`INSERT OR IGNORE INTO w_dialogues(event_id,at,a,b,location_id,text) VALUES(?,?,?,?,?,?)`,
		toInt(ev["id"]), now(), a, b, toInt(ev["location_id"]), text)
	return err
}

// tidyDialogue keeps only "Name: words" lines spoken by the two residents (at most 4) and drops anything else.
func tidyDialogue(raw, a, b string) string {
	var keep []string
	for _, ln := range strings.Split(raw, "\n") {
		ln = strings.TrimSpace(strings.Trim(strings.TrimSpace(ln), "*-•"))
		i := strings.Index(ln, ":")
		if i <= 0 {
			continue
		}
		name := strings.TrimSpace(strings.Trim(ln[:i], "*"))
		words := strings.Trim(ln[i+1:], "*\"“” ")
		if (name != a && name != b) || words == "" {
			continue
		}
		if r := []rune(words); len(r) > 240 {
			words = string(r[:240]) + "…"
		}
		keep = append(keep, name+": "+words)
		if len(keep) == 4 {
			break
		}
	}
	if len(keep) < 2 {
		return ""
	}
	return strings.Join(keep, "\n")
}

// recentDialogues returns a resident's latest written conversations, newest first, for its chat prompt.
func (s *Server) recentDialogues(id int64, n int) string {
	rows, _ := s.db.Query(`SELECT text FROM w_dialogues WHERE a=? OR b=? ORDER BY event_id DESC LIMIT ?`, id, id, n)
	var parts []string
	for _, r := range rows {
		parts = append(parts, strings.ReplaceAll(str(r["text"]), "\n", " / "))
	}
	if len(parts) == 0 {
		return "none written down"
	}
	return strings.Join(parts, " || ")
}
