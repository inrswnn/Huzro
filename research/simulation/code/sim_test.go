package main

// Runs the unchanged world engine forward from the exported live state to world day 360.
// Usage: SIM_SEED=1 SIM_OUT=out1.json go test -run TestSim360 -timeout 0

import (
	"encoding/json"
	"math"
	"strings"
	"fmt"
	"os"
	"strconv"
	"testing"
	"time"
)

type exp struct {
	World struct {
		Tick     int64   `json:"tick"`
		SeededAt float64 `json:"seeded_at"`
	} `json:"world"`
	ExportedAt float64 `json:"exported_at"`
	Locations  []struct {
		ID          int64
		Name, Kind  string
		Description string
		X, Z        float64
	} `json:"locations"`
	Professions []struct {
		Name, Description, Skills string
		Demand, BasePay           float64 `json:"-"`
		D                         float64 `json:"demand"`
		P                         float64 `json:"base_pay"`
	} `json:"professions"`
	Residents []struct {
		ID                                                   int64
		Name, Bio, Traits, Vals, Profession, Learning, State string
		StateSince                                           float64 `json:"state_since"`
		Location                                             string
		CreatedAt                                            float64 `json:"created_at"`
	} `json:"residents"`
	Skills []struct {
		EntityID int64 `json:"entity_id"`
		Skill    string
		Level    float64
	} `json:"skills"`
	Relationships []struct {
		A, B         int64
		Strength     float64
		Interactions int64
		LastAt       float64 `json:"last_at"`
	} `json:"relationships"`
}

type pub struct {
	CommunityFund float64 `json:"community_fund"`
	Residents     []struct {
		ID         int64
		RunwayDays float64 `json:"runway_days"`
	} `json:"residents"`
}

func TestSim360(t *testing.T) {
	seed, _ := strconv.ParseUint(os.Getenv("SIM_SEED"), 10, 64)
	outPath := os.Getenv("SIM_OUT")
	var e exp
	var p pub
	b, _ := os.ReadFile("export.json")
	if err := json.Unmarshal(b, &e); err != nil {
		t.Fatal(err)
	}
	b, _ = os.ReadFile("public.json")
	if err := json.Unmarshal(b, &p); err != nil {
		t.Fatal(err)
	}
	dir := t.TempDir()
	db, err := OpenStore(dir)
	if err != nil {
		t.Fatal(err)
	}
	clockT := e.ExportedAt
	w := NewWorld(db, 10*time.Minute, seed)
	w.clock = func() float64 { return clockT }

	locID := map[string]int64{}
	for _, l := range e.Locations {
		db.Exec(`INSERT INTO w_locations(id,name,kind,description,x,z) VALUES(?,?,?,?,?,?)`, l.ID, l.Name, l.Kind, l.Description, l.X, l.Z)
		locID[l.Name] = l.ID
	}
	for _, pr := range e.Professions {
		db.Exec(`INSERT INTO w_professions(name,description,skills,demand,base_pay,created_at) VALUES(?,?,?,?,?,?)`, pr.Name, pr.Description, pr.Skills, pr.D, pr.P, e.World.SeededAt)
	}
	funds := map[int64]float64{}
	for _, r := range p.Residents {
		funds[r.ID] = r.RunwayDays // runway is funds / 1 credit per day
	}
	db.Exec(`INSERT INTO w_accounts(entity_id,balance) VALUES(0,?)`, p.CommunityFund)
	for _, r := range e.Residents {
		db.Exec(`INSERT INTO w_entities(id,name,kind,bio,traits,vals,location_id,profession,learning,state,state_since,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)`,
			r.ID, r.Name, "resident", r.Bio, r.Traits, r.Vals, locID[r.Location], r.Profession, r.Learning, r.State, r.StateSince, r.CreatedAt, r.CreatedAt)
		db.Exec(`INSERT INTO w_accounts(entity_id,balance) VALUES(?,?)`, r.ID, funds[r.ID])
	}
	// owner representation: 365-credit reserve at genesis, Active (1 credit/day) since then, no income
	ownerReserve := 365 - (e.ExportedAt-e.World.SeededAt)/86400
	db.Exec(`INSERT INTO w_entities(id,name,kind,bio,location_id,profession,state,state_since,created_at,updated_at) VALUES(10,'Owner','owner','',?,'','active',?,?,?)`,
		locID["The Commons"], e.World.SeededAt, e.World.SeededAt, e.World.SeededAt)
	db.Exec(`INSERT INTO w_accounts(entity_id,reserve) VALUES(10,?)`, ownerReserve)
	if os.Getenv("SIM_RISKY") == "1" {
		// Risky's representation lives as an ordinary resident, with skills taken from what is known about him.
		sk := map[string]float64{"engineering": 0.70, "making": 0.65, "trade": 0.60, "numbers": 0.60, "writing": 0.55, "trust": 0.50}
		for s, l := range sk {
			db.Exec(`INSERT INTO w_skills(entity_id,skill,level) VALUES(10,?,?)`, s, l)
		}
		counts := map[string]int{}
		for _, r := range e.Residents {
			counts[r.Profession]++
		}
		best, bestScore := "", -1.0
		for _, pr := range e.Professions {
			need := strings.Split(pr.Skills, ",")
			avg := 0.0
			for _, n := range need {
				avg += sk[n]
			}
			avg /= float64(len(need))
			score := pr.D / math.Sqrt(float64(counts[pr.Name]+1)) * (0.3 + avg)
			if score > bestScore {
				best, bestScore = pr.Name, score
			}
		}
		db.Exec(`UPDATE w_entities SET kind='resident', name='Risky', profession=?, bio='Law student and founder; treats representation as a question of rights before technology.', traits='builder,curious,independent', vals='consent,honesty' WHERE id=10`, best)
		t.Logf("Risky starts as %s", best)
		for _, m := range []string{
			"I started Huzro so a person's way of thinking can continue, built only with consent.",
			"I built Huzra so people can spend crypto like cash.",
			"I wrote the Huzro whitepaper and learned what my own system really does.",
			"I met PanPagan, a researcher of ideas, and we talked about where an idea stops being someone's own.",
			"My domains went dark for two days and I brought them back.",
		} {
			db.Exec(`INSERT INTO w_memories(entity_id,at,text,importance) VALUES(10,?,?,0.9)`, clockT, m)
		}
	}
	for _, s := range e.Skills {
		db.Exec(`INSERT INTO w_skills(entity_id,skill,level) VALUES(?,?,?)`, s.EntityID, s.Skill, s.Level)
	}
	for _, r := range e.Relationships {
		db.Exec(`INSERT INTO w_relationships(a,b,strength,interactions,last_at) VALUES(?,?,?,?,?)`, r.A, r.B, r.Strength, r.Interactions, r.LastAt)
	}
	if os.Getenv("SIM_FACETS") == "1" {
		// Risky's memory split by facet and given to the resident whose work fits it best.
		type facet struct {
			id     int64
			skills map[string]float64
			mems   []string
		}
		var raw []struct {
			ID     int64              `json:"id"`
			Skills map[string]float64 `json:"skills"`
			Mems   []string           `json:"mems"`
		}
		fb, _ := os.ReadFile("memory_facets.json")
		json.Unmarshal(fb, &raw)
		var facets []facet
		for _, r := range raw {
			facets = append(facets, facet{r.ID, r.Skills, r.Mems})
		}
		for _, f := range facets {
			for s, l := range f.skills {
				db.Exec(`INSERT INTO w_skills(entity_id,skill,level) VALUES(?,?,?) ON CONFLICT(entity_id,skill) DO UPDATE SET level=MAX(level,excluded.level)`, f.id, s, l)
			}
			for _, m := range f.mems {
				db.Exec(`INSERT INTO w_memories(entity_id,at,text,importance) VALUES(?,?,?,0.9)`, f.id, clockT, m)
			}
		}
	}
	db.Put("world_seeded", fmt.Sprint(e.World.SeededAt))
	db.Put("world_tick", fmt.Sprint(e.World.Tick))
	db.Put("owner_entity", "10")

	type entSnap struct {
		Name, Kind, Prof, Learning, State string
		Funds                             float64
		Earned                            float64
	}
	type daySnap struct {
		Day     int64
		Fund    float64
		Ents    []entSnap
		Friends int64
		Demand  map[string]float64
	}
	var days []daySnap
	snap := func(day int64) {
		rows, _ := db.Query(`SELECT e.name,e.kind,e.profession,e.learning,e.state,a.balance+a.support_fund+a.reserve AS f,a.earned FROM w_entities e JOIN w_accounts a ON a.entity_id=e.id ORDER BY e.id`)
		s := daySnap{Day: day, Fund: w.accountOf(0).balance, Demand: map[string]float64{}}
		for _, r := range rows {
			s.Ents = append(s.Ents, entSnap{str(r["name"]), str(r["kind"]), str(r["profession"]), str(r["learning"]), str(r["state"]), round2(toF(r["f"])), round2(toF(r["earned"]))})
		}
		fr := db.One(`SELECT COUNT(*) AS n FROM w_relationships WHERE strength>=0.5`)
		s.Friends = toInt(fr["n"])
		ps, _ := db.Query(`SELECT name,demand FROM w_professions`)
		for _, r := range ps {
			s.Demand[str(r["name"])] = round2(toF(r["demand"]))
		}
		days = append(days, s)
	}
	target := int64(360 * 144)
	perDay := int64(144)
	snap(e.World.Tick / perDay)
	for tk := e.World.Tick + 1; tk <= target; tk++ {
		clockT += 600
		w.Tick()
		if tk%perDay == 0 {
			w.Day()
			snap(tk / perDay)
		}
	}
	evs, _ := db.Query(`SELECT at,tick,kind,entity_id,other_id,text FROM w_events WHERE kind IN ('profession_changed','skill_learning','profession_demand_changed','existence_state_changed','community_support') ORDER BY id`)
	cnt, _ := db.Query(`SELECT kind, COUNT(*) AS n FROM w_events GROUP BY kind`)
	oldest := db.One(`SELECT MIN(tick) AS t, COUNT(*) AS n FROM w_events`)
	rels, _ := db.Query(`SELECT a,b,ROUND(strength,3) AS s,interactions FROM w_relationships ORDER BY strength DESC`)
	mem := db.One(`SELECT COUNT(*) AS n FROM w_memories`)
	riskyEv, _ := db.Query(`SELECT tick,kind,entity_id,other_id,location_id,text FROM w_events WHERE entity_id=10 OR other_id=10 ORDER BY id`)
	riskyMem, _ := db.Query(`SELECT at,text,importance FROM w_memories WHERE entity_id=10 ORDER BY id`)
	riskySk, _ := db.Query(`SELECT skill,ROUND(level,3) AS level FROM w_skills WHERE entity_id=10 ORDER BY level DESC`)
	skEnd, _ := db.Query(`SELECT entity_id,skill,ROUND(level,3) AS level FROM w_skills ORDER BY entity_id,level DESC`)
	memAll, _ := db.Query(`SELECT entity_id,at,text,importance FROM w_memories ORDER BY id`)
	allEv := []Row{}
	if os.Getenv("SIM_ALLEV") == "1" {
		allEv, _ = db.Query(`SELECT tick,kind,entity_id,other_id,location_id,text FROM w_events ORDER BY id`)
	}
	out := map[string]any{"all_events": allEv, "skills_end": skEnd, "memories_all": memAll, "risky_events": riskyEv, "risky_memories": riskyMem, "risky_skills": riskySk,"seed": seed, "days": days, "key_events": evs, "event_counts": cnt, "events_left": oldest, "relationships": rels, "memories": mem, "owner_reserve_start": ownerReserve}
	b, _ = json.Marshal(out)
	os.WriteFile(outPath, b, 0o644)
}
