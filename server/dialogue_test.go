package main

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"
)

func TestTidyDialogue(t *testing.T) {
	raw := "Sure! Here it is:\n**Aru:** \"The archive keeps every version.\"\nBima: Then nothing is lost.\nNarrator: they smiled\nAru: Only forgotten."
	got := tidyDialogue(raw, "Aru", "Bima")
	want := "Aru: The archive keeps every version.\nBima: Then nothing is lost.\nAru: Only forgotten."
	if got != want {
		t.Fatalf("got %q", got)
	}
	if tidyDialogue("Aru: alone", "Aru", "Bima") != "" {
		t.Fatal("a single line is not a dialogue")
	}
}

// Writing dialogues must not change how the world runs: same seed, same events, with or without them.
func TestDialoguesLeaveTheWorldAlone(t *testing.T) {
	up := httptest.NewServer(http.HandlerFunc(func(rw http.ResponseWriter, r *http.Request) {
		var in struct {
			Messages []map[string]any `json:"messages"`
		}
		_ = json.NewDecoder(r.Body).Decode(&in)
		p := str(in.Messages[0]["content"])
		// answer with the two names that appear first in the prompt's "- Name (" lines
		var names []string
		for _, ln := range strings.Split(p, "\n") {
			if strings.HasPrefix(ln, "- ") && strings.Contains(ln, " (") && len(names) < 2 {
				names = append(names, strings.TrimPrefix(ln[:strings.Index(ln, " (")], "- "))
			}
		}
		_ = json.NewEncoder(rw).Encode(map[string]any{"choices": []any{map[string]any{"message": map[string]any{
			"content": names[0] + ": How was the market today?\n" + names[1] + ": Quiet, but honest."}}}})
	}))
	defer up.Close()

	run := func(withDialogue bool) ([]string, *Server) {
		s, _ := newTestServer(t)
		s.cfg.ChatURL, s.cfg.ChatKey, s.cfg.ChatModel, s.cfg.WorldDialogue, s.cfg.PublicWorld = up.URL, "k", "m", true, true
		w := NewWorld(s.db, 10*time.Minute, 7)
		if err := w.Seed("Risky"); err != nil {
			t.Fatal(err)
		}
		s.world = w
		for i := 0; i < 30; i++ {
			w.Tick()
			if withDialogue {
				if err := s.writeOneDialogue(); err != nil {
					t.Fatal(err)
				}
			}
		}
		rows, _ := s.db.Query(`SELECT kind, text FROM w_events ORDER BY id`)
		var out []string
		for _, r := range rows {
			out = append(out, str(r["kind"])+"|"+str(r["text"]))
		}
		return out, s
	}
	plain, _ := run(false)
	with, s := run(true)
	if strings.Join(plain, "\n") != strings.Join(with, "\n") {
		t.Fatal("writing dialogues changed the world's events")
	}
	n := toInt(s.db.One(`SELECT COUNT(*) AS n FROM w_dialogues`)["n"])
	if n == 0 {
		t.Fatal("no dialogue written")
	}
	owner := toInt(s.db.Get("owner_entity", "0"))
	if c := toInt(s.db.One(`SELECT COUNT(*) AS n FROM w_dialogues WHERE a=? OR b=?`, owner, owner)["n"]); c != 0 {
		t.Fatal("a dialogue involves the owner")
	}
	// the dialogue reaches the resident's chat prompt and the public live feed
	d := s.db.One(`SELECT a FROM w_dialogues LIMIT 1`)
	sys, _ := s.residentPrompt(toInt(d["a"]))
	if !strings.Contains(sys, "Quiet, but honest.") {
		t.Fatal("chat prompt lacks the resident's conversation")
	}
	found := false
	for _, e := range s.world.PublicLive(0)["events"].([]Row) {
		if strings.Contains(str(e["dialogue"]), "Quiet, but honest.") {
			found = true
		}
	}
	if !found {
		t.Fatal("live feed lacks the dialogue")
	}
}
