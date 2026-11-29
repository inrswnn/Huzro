package main

// Experiment harness for the v1 vs v2 world engine study.
// Env: EXP_ENGINE=v1|v2, EXP_MEM=none|full|skills|shuffled, EXP_SEED=n, EXP_OUT=file.json
// go test -run TestExp -timeout 0

import (
	"encoding/json"
	"fmt"
	"math"
	"os"
	"sort"
	"strconv"
	"testing"
	"time"
)

type facetDef struct {
	Facet  string             `json:"facet"`
	ID     int64              `json:"id"`
	Skills map[string]float64 `json:"skills"`
	Mems   []string           `json:"mems"`
}

var facetTags = map[string][]string{
	"kypso":       {"making", "trade", "builder", "trader"},
	"trading":     {"trade", "numbers", "trader"},
	"engineering": {"engineering", "making", "numbers", "engineer", "builder"},
	"law":         {"writing", "trust", "memory", "archivist"},
	"design":      {"making", "feeling", "performance", "designer"},
	"writing":     {"writing", "memory", "feeling", "storyteller"},
}

var facetJobs = map[string]map[string]bool{
	"kypso": {"Builder": true, "Trader": true}, "trading": {"Trader": true}, "engineering": {"Engineer": true, "Builder": true},
	"law": {"Archivist": true, "Teacher": true}, "design": {"Designer": true}, "writing": {"Storyteller": true},
}

func sortedSkillKeys(m map[string]float64) []string {
	k := make([]string, 0, len(m))
	for s := range m {
		k = append(k, s)
	}
	sort.Strings(k)
	return k
}

func TestExp(t *testing.T) {
	engine := os.Getenv("EXP_ENGINE")
	memMode := os.Getenv("EXP_MEM")
	seed, _ := strconv.ParseUint(os.Getenv("EXP_SEED"), 10, 64)
	var e exp
	var p pub
	b, _ := os.ReadFile("export.json")
	json.Unmarshal(b, &e)
	b, _ = os.ReadFile("public.json")
	json.Unmarshal(b, &p)
	var facets []facetDef
	b, _ = os.ReadFile("memory_facets.json")
	json.Unmarshal(b, &facets)

	db, err := OpenStore(t.TempDir())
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
		funds[r.ID] = r.RunwayDays
	}
	db.Exec(`INSERT INTO w_accounts(entity_id,balance) VALUES(0,?)`, p.CommunityFund)
	for _, r := range e.Residents {
		db.Exec(`INSERT INTO w_entities(id,name,kind,bio,traits,vals,location_id,profession,learning,state,state_since,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)`,
			r.ID, r.Name, "resident", r.Bio, r.Traits, r.Vals, locID[r.Location], r.Profession, r.Learning, r.State, r.StateSince, r.CreatedAt, r.CreatedAt)
		db.Exec(`INSERT INTO w_accounts(entity_id,balance) VALUES(?,?)`, r.ID, funds[r.ID])
	}
	ownerReserve := 365 - (e.ExportedAt-e.World.SeededAt)/86400
	db.Exec(`INSERT INTO w_entities(id,name,kind,bio,traits,vals,location_id,profession,state,state_since,created_at,updated_at) VALUES(10,'Owner','owner','','builder,curious,independent','consent,honesty',?,'','active',?,?,?)`,
		locID["The Commons"], e.World.SeededAt, e.World.SeededAt, e.World.SeededAt)
	db.Exec(`INSERT INTO w_accounts(entity_id,reserve) VALUES(10,?)`, ownerReserve)
	for _, s := range e.Skills {
		db.Exec(`INSERT INTO w_skills(entity_id,skill,level) VALUES(?,?,?)`, s.EntityID, s.Skill, s.Level)
	}
	for _, r := range e.Relationships {
		db.Exec(`INSERT INTO w_relationships(a,b,strength,interactions,last_at) VALUES(?,?,?,?,?)`, r.A, r.B, r.Strength, r.Interactions, r.LastAt)
	}
	// the owner's representation carries the owner's own skills (strongest level per skill across facets)
	ownerSk := map[string]float64{}
	for _, f := range facets {
		for s, l := range f.Skills {
			ownerSk[s] = math.Max(ownerSk[s], l)
		}
	}
	for _, s := range sortedSkillKeys(ownerSk) {
		db.Exec(`INSERT INTO w_skills(entity_id,skill,level) VALUES(10,?,?)`, s, ownerSk[s])
	}
	// facets: skills and/or memories given to residents
	memIDs := map[int64][]int64{}
	type tagJob struct {
		id   int64
		tags []string
	}
	var pendingTags []tagJob
	if memMode != "none" && memMode != "" {
		owners := make([]int64, len(facets))
		for i, f := range facets {
			owners[i] = f.ID
		}
		memOwner := append([]int64{}, owners...)
		if memMode == "shuffled" { // memories go to a different facet resident (rotation)
			for i := range memOwner {
				memOwner[i] = owners[(i+3)%len(owners)]
			}
		}
		for i, f := range facets {
			for _, s := range sortedSkillKeys(f.Skills) {
				db.Exec(`INSERT INTO w_skills(entity_id,skill,level) VALUES(?,?,?) ON CONFLICT(entity_id,skill) DO UPDATE SET level=MAX(level,excluded.level)`, f.ID, s, f.Skills[s])
			}
			if memMode == "skills" {
				continue
			}
			for _, m := range f.Mems {
				db.Exec(`INSERT INTO w_memories(entity_id,at,text,importance) VALUES(?,?,?,0.9)`, memOwner[i], clockT, m)
				id := toInt(db.One(`SELECT MAX(id) AS id FROM w_memories`)["id"])
				memIDs[memOwner[i]] = append(memIDs[memOwner[i]], id)
				pendingTags = append(pendingTags, tagJob{id, facetTags[f.Facet]})
			}
		}
	}
	db.Put("world_seeded", fmt.Sprint(e.World.SeededAt))
	db.Put("world_tick", fmt.Sprint(e.World.Tick))
	db.Put("owner_entity", "10")
	if engine == "v2" {
		if p := os.Getenv("EXP_PARAM"); p != "" {
			f, _ := strconv.ParseFloat(os.Getenv("EXP_FACTOR"), 64)
			SetV2Param(p, f)
		}
		w.InitV2()
	}
	// tags are written after InitV2, which creates the v2 tables (fix of protocol deviation D1)
	for _, j := range pendingTags {
		w.TagMemory(j.id, j.tags...)
	}

	type daySnap struct {
		Day        int64
		SkillVar   float64
		SkillMean  float64
		ProfEntr   float64
		FriendPct  float64
		MeanTie    float64
		Fund       float64
		OwnerFunds float64
		OwnerState string
		OwnerProf  string
		Profs      map[string]string
		Funds      map[string]float64
	}
	var days []daySnap
	residentIDs := []int64{1, 2, 3, 4, 5, 6, 7, 8, 9}
	snap := func(day int64) {
		s := daySnap{Day: day, Profs: map[string]string{}, Funds: map[string]float64{}}
		// skill variance across residents, averaged over skills
		lv := map[string][]float64{}
		for _, id := range residentIDs {
			sk := w.skills(id)
			for _, k := range skillPool {
				lv[k] = append(lv[k], sk[k])
			}
		}
		vs, ms := 0.0, 0.0
		for _, k := range skillPool {
			m := 0.0
			for _, x := range lv[k] {
				m += x
			}
			m /= 9
			v := 0.0
			for _, x := range lv[k] {
				v += (x - m) * (x - m)
			}
			vs += v / 9
			ms += m
		}
		s.SkillVar = vs / float64(len(skillPool))
		s.SkillMean = ms / float64(len(skillPool))
		cnt := map[string]int{}
		for _, en := range w.entities() {
			if en.kind == "owner" {
				s.OwnerState, s.OwnerProf = en.state, en.prof
				continue
			}
			cnt[en.prof]++
			s.Profs[en.name] = en.prof
		}
		for _, c := range cnt {
			q := float64(c) / 9
			s.ProfEntr -= q * math.Log2(q)
		}
		rel := db.One(`SELECT SUM(CASE WHEN strength>=0.5 THEN 1 ELSE 0 END) AS f, AVG(strength) AS m FROM w_relationships WHERE a<=9 AND b<=9`)
		s.FriendPct = float64(toInt(rel["f"])) / 36
		s.MeanTie = toF(rel["m"])
		rows, _ := db.Query(`SELECT e.id,e.name,a.balance+a.support_fund+a.reserve AS f FROM w_entities e JOIN w_accounts a ON a.entity_id=e.id`)
		for _, r := range rows {
			if toInt(r["id"]) == 10 {
				s.OwnerFunds = toF(r["f"])
			} else {
				s.Funds[str(r["name"])] = toF(r["f"])
			}
		}
		s.Fund = w.accountOf(0).balance
		days = append(days, s)
	}
	lastDay, _ := strconv.ParseInt(os.Getenv("EXP_DAYS"), 10, 64)
	if lastDay == 0 {
		lastDay = 360
	}
	target := lastDay * 144
	snap(e.World.Tick / 144)
	for tk := e.World.Tick + 1; tk <= target; tk++ {
		clockT += 600
		w.Tick()
		if tk%144 == 0 {
			w.Day()
			snap(tk / 144)
		}
	}
	changes, _ := db.Query(`SELECT tick,entity_id,text FROM w_events WHERE kind='profession_changed' ORDER BY id`)
	meetings := db.One(`SELECT COUNT(*) AS n FROM w_events WHERE kind='entity_interacted'`)
	disagree := db.One(`SELECT COUNT(*) AS n FROM w_events WHERE kind='entity_interacted' AND text LIKE '%disagreed%'`)
	memCheck := map[string]any{}
	if engine == "v2" {
		memCheck["tags"] = toInt(db.One(`SELECT COUNT(*) AS n FROM w_memtags`)["n"])
		memCheck["retrieved"] = toInt(db.One(`SELECT COUNT(*) AS n FROM w_mem_retrieved`)["n"])
	}
	skillsEnd, _ := db.Query(`SELECT entity_id,skill,level FROM w_skills ORDER BY entity_id,skill`)
	out := map[string]any{"param": os.Getenv("EXP_PARAM"), "factor": os.Getenv("EXP_FACTOR"), "engine": engine, "mem": memMode, "seed": seed, "days": days, "changes": changes,
		"memcheck": memCheck, "meetings": toInt(meetings["n"]), "disagreements": toInt(disagree["n"]), "skills_end": skillsEnd, "facets": facets}
	b, _ = json.Marshal(out)
	os.WriteFile(os.Getenv("EXP_OUT"), b, 0o644)
}
