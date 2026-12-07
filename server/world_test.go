package main

import (
	"encoding/json"
	"strings"
	"testing"
	"time"
)

func newTestWorld(t *testing.T) (*World, *Store) {
	t.Helper()
	db, err := OpenStore(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { db.Close() })
	w := NewWorld(db, 10*time.Minute, 42)
	if err := w.Seed("Risky"); err != nil {
		t.Fatal(err)
	}
	return w, db
}

func TestWorldGenesis(t *testing.T) {
	w, db := newTestWorld(t)
	s := w.Summary(10)
	ents := s["entities"].([]Row)
	if len(ents) != 10 {
		t.Fatalf("want The First Nine + owner = 10, got %d", len(ents))
	}
	if str(ents[0]["kind"]) != "owner" || str(ents[0]["name"]) != "Risky" {
		t.Fatalf("owner should be listed first: %v", ents[0])
	}
	if n := len(s["partners"].([]Row)); n != 1 {
		t.Fatalf("partner programme not seeded: %d", n)
	}
	// seeding twice changes nothing
	if err := w.Seed("Other"); err != nil {
		t.Fatal(err)
	}
	if r := db.One(`SELECT COUNT(*) AS n FROM w_entities`); toInt(r["n"]) != 10 {
		t.Fatal("seed is not idempotent")
	}
}

func TestWorldRunsADay(t *testing.T) {
	w, db := newTestWorld(t)
	for i := 0; i < 144; i++ {
		w.Tick()
	}
	w.Day()
	if r := db.One(`SELECT COUNT(*) AS n FROM w_events WHERE kind='entity_interacted'`); toInt(r["n"]) == 0 {
		t.Fatal("residents never met")
	}
	if r := db.One(`SELECT COUNT(*) AS n FROM w_relationships`); toInt(r["n"]) == 0 {
		t.Fatal("no relationships formed")
	}
	if r := db.One(`SELECT COUNT(*) AS n FROM w_ledger WHERE kind='income'`); toInt(r["n"]) == 0 {
		t.Fatal("no value was created")
	}
	if r := db.One(`SELECT COUNT(*) AS n FROM w_ledger WHERE kind='expense'`); toInt(r["n"]) == 0 {
		t.Fatal("existence costs were not recorded")
	}
	if w.accountOf(communityID).balance <= 0 {
		t.Fatal("community fund got nothing from the levy")
	}
}

func TestExistenceStatesNeverErase(t *testing.T) {
	cases := []struct {
		cur   string
		since float64
		a     account
		want  string
	}{
		{"active", 0, account{balance: 10}, "active"},
		{"active", 0, account{balance: 3}, "limited"},
		{"limited", 0, account{balance: 0.5}, "basic"},
		{"basic", 0, account{}, "dormant"},
		{"dormant", 0, account{}, "preserved"}, // dormant since epoch: long enough
		{"preserved", 0, account{}, "preserved"},
		{"preserved", 0, account{support: 0.5}, "basic"}, // support wakes it up
	}
	for _, c := range cases {
		if got := stateFor(c.cur, c.since, 40*86400, c.a); got != c.want {
			t.Errorf("stateFor(%s,%v) = %s, want %s", c.cur, c.a, got, c.want)
		}
	}
	w, db := newTestWorld(t)
	// drain one resident completely and run the world: it rests, it is never deleted
	_, _ = db.Exec(`UPDATE w_accounts SET balance=0,support_fund=0,reserve=0 WHERE entity_id=1`)
	_, _ = db.Exec(`UPDATE w_entities SET profession='' WHERE id=1`)
	_, _ = db.Exec(`UPDATE w_accounts SET balance=0 WHERE entity_id=0`)
	w.Tick()
	if r := db.One(`SELECT state FROM w_entities WHERE id=1`); r == nil || str(r["state"]) != "dormant" {
		t.Fatalf("expected dormant, got %v", r)
	}
}

func TestSupportDoesNotMeanOwnership(t *testing.T) {
	w, db := newTestWorld(t)
	_, _ = db.Exec(`UPDATE w_accounts SET balance=0,support_fund=0,reserve=0 WHERE entity_id=2`)
	_, _ = db.Exec(`UPDATE w_entities SET state='dormant' WHERE id=2`)
	if _, err := w.Support(2, SupportInput{Supporter: "Family", Amount: 10, Currency: "HUZRO"}); err == nil {
		t.Fatal("HUZRO without stable value must be refused")
	}
	if _, err := w.Support(2, SupportInput{Supporter: "Family", Amount: 10, Currency: "BTC"}); err == nil {
		t.Fatal("unknown currency must be refused")
	}
	v, err := w.Support(2, SupportInput{Supporter: "Family", Relation: "family", Amount: 20, Currency: "USDT", Ref: "tx1"})
	if err != nil || v != 20 {
		t.Fatalf("support failed: %v %v", v, err)
	}
	if _, err := w.Support(2, SupportInput{Supporter: "Family", Amount: 20, Currency: "USDT", Ref: "tx1"}); err == nil {
		t.Fatal("the same transaction must not be recorded twice")
	}
	if r := db.One(`SELECT state FROM w_entities WHERE id=2`); str(r["state"]) != "active" {
		t.Fatalf("support should wake the representation, got %v", r["state"])
	}
	e := w.Entity(2)
	if e["support_does_not_mean_ownership"] != true || len(e["supporters"].([]Row)) == 0 {
		t.Fatal("supporter not recorded")
	}
}

func TestAdaptiveProfession(t *testing.T) {
	w, db := newTestWorld(t)
	// demand for Archivists collapses; Aru (id 1) should learn something else and eventually switch
	_, _ = db.Exec(`UPDATE w_professions SET demand=0.12 WHERE name='Archivist'`)
	_, _ = db.Exec(`UPDATE w_professions SET demand=2.0 WHERE name='Engineer'`)
	switched := false
	for i := 0; i < 3000 && !switched; i++ {
		_, _ = db.Exec(`UPDATE w_professions SET demand=0.12 WHERE name='Archivist'`)
		_, _ = db.Exec(`UPDATE w_accounts SET balance=100 WHERE entity_id=1`)
		w.Tick()
		r := db.One(`SELECT profession FROM w_entities WHERE id=1`)
		switched = str(r["profession"]) != "Archivist"
	}
	if !switched {
		t.Fatal("resident never adapted to low demand")
	}
	if r := db.One(`SELECT name FROM w_entities WHERE id=1`); str(r["name"]) != "Aru" {
		t.Fatal("identity must not change when the profession changes")
	}
}

func TestWorldAPI(t *testing.T) {
	s, ts := newTestServer(t)
	if code, _ := call(t, ts, "GET", "/api/v1/world", nil, tok); code != 503 {
		t.Fatalf("world off should be 503, got %d", code)
	}
	s.world = NewWorld(s.db, 10*time.Minute, 7)
	_ = s.world.Seed("Risky")
	if code, _ := call(t, ts, "GET", "/api/v1/world", nil, ""); code != 401 {
		t.Fatal("world must need the token")
	}
	code, body := call(t, ts, "POST", "/api/v1/world/tick?n=5", nil, tok)
	if code != 200 || !strings.Contains(string(body), "tick 5") {
		t.Fatalf("tick: %d %s", code, body)
	}
	code, body = call(t, ts, "GET", "/api/v1/world", nil, tok)
	var sum map[string]any
	_ = json.Unmarshal(body, &sum)
	if code != 200 || sum["tick"].(float64) != 5 {
		t.Fatalf("summary: %d %s", code, body)
	}
	code, body = call(t, ts, "POST", "/api/v1/world/entities/3/support", map[string]any{"supporter": "A friend", "amount": 5, "currency": "USDC"}, tok)
	if code != 200 || !strings.Contains(string(body), "support_does_not_mean_ownership") {
		t.Fatalf("support: %d %s", code, body)
	}
	code, _ = call(t, ts, "POST", "/api/v1/world/entities", map[string]any{"name": "Juno", "profession": "Designer", "grant": 10}, tok)
	if code != 200 {
		t.Fatalf("add resident: %d", code)
	}
	code, body = call(t, ts, "GET", "/api/v1/world/entities/1", nil, tok)
	if code != 200 || !strings.Contains(string(body), "skills") {
		t.Fatalf("entity: %d %s", code, body)
	}
	if !strings.Contains(s.world.SummaryText(), "Digital World") {
		t.Fatal("summary text")
	}
}

func TestPublicWorldHidesOwner(t *testing.T) {
	s, ts := newTestServer(t)
	s.cfg.PublicWorld = true
	s.world = NewWorld(s.db, 10*time.Minute, 3)
	_ = s.world.Seed("Risky")
	for i := 0; i < 50; i++ {
		s.world.Tick()
	}
	s.world.OwnerPreserved(2048)
	code, body := call(t, ts, "GET", "/api/v1/public/world", nil, "")
	if code != 200 {
		t.Fatalf("public world: %d", code)
	}
	if strings.Contains(string(body), "Risky") || strings.Contains(string(body), `"ledger"`) || strings.Contains(string(body), `"memories"`) || strings.Contains(string(body), `"balance"`) {
		t.Fatalf("public view leaks owner or private data: %s", body)
	}
	var v map[string]any
	_ = json.Unmarshal(body, &v)
	if len(v["residents"].([]any)) != 9 || len(v["locations"].([]any)) != 8 {
		t.Fatalf("expected 9 residents and 8 places: %s", body[:200])
	}
	loc := v["locations"].([]any)[1].(map[string]any)
	if loc["z"].(float64) == 0 {
		t.Fatal("places need 3D coordinates")
	}
}

func TestWorldLiveFeed(t *testing.T) {
	w, db := newTestWorld(t)
	for i := 0; i < 60; i++ {
		w.Tick()
	}
	live := w.PublicLive(0)
	evs := live["events"].([]Row)
	if len(evs) == 0 || len(evs) > 40 {
		t.Fatalf("live feed size %d", len(evs))
	}
	moves := 0
	owner := toInt(db.Get("owner_entity", "0"))
	for i, e := range evs {
		if i > 0 && toInt(e["id"]) <= toInt(evs[i-1]["id"]) {
			t.Fatal("live events must be oldest first")
		}
		if toInt(e["entity_id"]) == owner || toInt(e["other_id"]) == owner {
			t.Fatal("the owner's events must stay out of the public feed")
		}
		if str(e["kind"]) == "moved" {
			moves++
			if !strings.Contains(str(e["text"]), " went to ") || toInt(e["location_id"]) == 0 {
				t.Fatalf("bad move event %v", e)
			}
		}
	}
	if moves == 0 {
		t.Fatal("no moves recorded in 60 ticks")
	}
	if len(live["residents"].([]Row)) != 9 || toF(live["last_tick_at"]) == 0 {
		t.Fatalf("residents or last tick missing: %v", live["last_tick_at"])
	}
	// the existing public list keeps its meaning: no moves in it
	for _, e := range w.PublicView()["events"].([]Row) {
		if str(e["kind"]) == "moved" {
			t.Fatal("moves leaked into the public event list")
		}
	}
	// after= returns only newer events
	last := toInt(evs[len(evs)-1]["id"])
	if n := len(w.PublicLive(last)["events"].([]Row)); n != 0 {
		t.Fatalf("after=last returned %d events", n)
	}
}
