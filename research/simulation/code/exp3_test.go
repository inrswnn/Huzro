package main

// Study 2 harness: engine v3, zero-tag owner memories, stress, long-horizon and scale scenarios.
// Env: EXP_ENGINE=v1|v2|v3  EXP_MEM=none|skills|full|shuffled|semfull|semshuffled  EXP_SEED=n  EXP_OUT=file
//      EXP_DAYS (default 360)  EXP_STRESS=1 (residents start with 3 credits)  EXP_POP=n (extra residents to n total)
//      EXP_PARAM/EXP_FACTOR (v2 or v3 parameter scaling)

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

type semMem struct {
	Resident string             `json:"resident"`
	ID       int64              `json:"id"`
	Rel      map[string]float64 `json:"rel"`
}

var poolVals = []string{"truth", "memory", "craft", "reliability", "beauty", "honesty", "growth", "fairness", "trust", "freedom", "life", "care", "order", "usefulness", "connection", "discovery"}
var poolTraits = []string{"careful", "curious", "reserved", "practical", "stubborn", "generous", "expressive", "warm", "restless", "patient", "organised", "kind", "sharp", "social", "bold", "calm"}

func pick2(pool []string, h1, h2 float64) string {
	i := int(h1 * float64(len(pool)))
	j := int(h2 * float64(len(pool)-1))
	if j >= i {
		j++
	}
	return pool[i%len(pool)] + "," + pool[j%len(pool)]
}

func TestExp3(t *testing.T) {
	engine := os.Getenv("EXP_ENGINE")
	memMode := os.Getenv("EXP_MEM")
	seed, _ := strconv.ParseUint(os.Getenv("EXP_SEED"), 10, 64)
	lastDay, _ := strconv.ParseInt(os.Getenv("EXP_DAYS"), 10, 64)
	if lastDay == 0 {
		lastDay = 360
	}
	pop, _ := strconv.Atoi(os.Getenv("EXP_POP"))
	stress := os.Getenv("EXP_STRESS") == "1"
	var e exp
	var p pub
	b, _ := os.ReadFile("export.json")
	json.Unmarshal(b, &e)
	b, _ = os.ReadFile("public.json")
	json.Unmarshal(b, &p)
	var facets []facetDef
	// the private file if present, else the released redacted one; never run silently without facets
	b, err := os.ReadFile("memory_facets.json")
	if err != nil {
		b, err = os.ReadFile("memory_facets.redacted.json")
	}
	if err != nil || json.Unmarshal(b, &facets) != nil || len(facets) == 0 {
		t.Fatalf("memory facets missing or unreadable: %v", err)
	}
	var sems []semMem
	b, _ = os.ReadFile("sem_memories.json")
	json.Unmarshal(b, &sems)

	db, err := OpenStore(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	clockT := e.ExportedAt
	w := NewWorld(db, 10*time.Minute, seed)
	w.clock = func() float64 { return clockT }
	locID := map[string]int64{}
	locIDs := []int64{}
	for _, l := range e.Locations {
		db.Exec(`INSERT INTO w_locations(id,name,kind,description,x,z) VALUES(?,?,?,?,?,?)`, l.ID, l.Name, l.Kind, l.Description, l.X, l.Z)
		locID[l.Name] = l.ID
		locIDs = append(locIDs, l.ID)
	}
	profNames := []string{}
	profSkills := map[string]string{}
	for _, pr := range e.Professions {
		db.Exec(`INSERT INTO w_professions(name,description,skills,demand,base_pay,created_at) VALUES(?,?,?,?,?,?)`, pr.Name, pr.Description, pr.Skills, pr.D, pr.P, e.World.SeededAt)
		profNames = append(profNames, pr.Name)
		profSkills[pr.Name] = pr.Skills
	}
	sort.Strings(profNames)
	funds := map[int64]float64{}
	for _, r := range p.Residents {
		funds[r.ID] = r.RunwayDays
		if stress {
			funds[r.ID] = 3
		}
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
	// scale scenario: extra residents with varied identities (fixed by id, not by seed)
	for id := int64(11); pop > 9 && id <= int64(pop)+1; id++ {
		k := fmt.Sprint(id)
		prof := profNames[int(hash01(k, "prof")*float64(len(profNames)))%len(profNames)]
		db.Exec(`INSERT INTO w_entities(id,name,kind,bio,traits,vals,location_id,profession,learning,state,state_since,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?,'','active',?,?,?)`,
			id, "R"+k, "resident", "", pick2(poolTraits, hash01(k, "t1"), hash01(k, "t2")), pick2(poolVals, hash01(k, "v1"), hash01(k, "v2")),
			locIDs[int(hash01(k, "loc")*float64(len(locIDs)))%len(locIDs)], prof, e.World.SeededAt, e.World.SeededAt, e.World.SeededAt)
		db.Exec(`INSERT INTO w_accounts(entity_id,balance) VALUES(?,?)`, id, 35+20*hash01(k, "funds"))
		for s := range splitSet(profSkills[prof]) {
			db.Exec(`INSERT INTO w_skills(entity_id,skill,level) VALUES(?,?,?)`, id, s, 0.4+0.3*hash01(k, s))
		}
	}
	// owner's skills: strongest level per skill; in v3 only the two strongest facets count fully (focus budget)
	ownerSk := map[string]float64{}
	type fl struct {
		lvl float64
		f   facetDef
	}
	fs := []fl{}
	for _, f := range facets {
		mx := 0.0
		for _, l := range f.Skills {
			mx = math.Max(mx, l)
		}
		fs = append(fs, fl{mx, f})
	}
	sort.SliceStable(fs, func(i, j int) bool { return fs[i].lvl > fs[j].lvl || (fs[i].lvl == fs[j].lvl && fs[i].f.Facet < fs[j].f.Facet) })
	for i, x := range fs {
		att := 1.0
		if engine == "v3" && i >= 2 {
			att = 0.7
		}
		for s, l := range x.f.Skills {
			ownerSk[s] = math.Max(ownerSk[s], l*att)
		}
	}
	for _, s := range sortedSkillKeys(ownerSk) {
		db.Exec(`INSERT INTO w_skills(entity_id,skill,level) VALUES(10,?,?)`, s, ownerSk[s])
	}
	// facet skills (all non-none conditions)
	if memMode != "none" && memMode != "" {
		for _, f := range facets {
			for _, s := range sortedSkillKeys(f.Skills) {
				db.Exec(`INSERT INTO w_skills(entity_id,skill,level) VALUES(?,?,?) ON CONFLICT(entity_id,skill) DO UPDATE SET level=MAX(level,excluded.level)`, f.ID, s, f.Skills[s])
			}
		}
	}
	type tagJob struct {
		id   int64
		tags []string
	}
	var tagJobs []tagJob
	type relJob struct {
		id  int64
		rel map[string]float64
	}
	var relJobs []relJob
	if memMode == "full" || memMode == "shuffled" {
		owners := make([]int64, len(facets))
		for i, f := range facets {
			owners[i] = f.ID
		}
		for i, f := range facets {
			to := f.ID
			if memMode == "shuffled" {
				to = owners[(i+3)%len(owners)]
			}
			for _, m := range f.Mems {
				db.Exec(`INSERT INTO w_memories(entity_id,at,text,importance) VALUES(?,?,?,0.9)`, to, clockT, m)
				tagJobs = append(tagJobs, tagJob{toInt(db.One(`SELECT MAX(id) AS id FROM w_memories`)["id"]), facetTags[f.Facet]})
			}
		}
	}
	if memMode == "semfull" || memMode == "semshuffled" {
		order := []int64{2, 5, 7, 9} // Bima, Elan, Galang, Iko
		dest := map[int64]int64{}
		for i, id := range order {
			dest[id] = id
			if memMode == "semshuffled" {
				dest[id] = order[(i+2)%len(order)]
			}
		}
		for _, sm := range sems { // the text never enters the simulation: only its relevance vector
			db.Exec(`INSERT INTO w_memories(entity_id,at,text,importance) VALUES(?,?,'(owner message)',0.6)`, dest[sm.ID], clockT)
			relJobs = append(relJobs, relJob{toInt(db.One(`SELECT MAX(id) AS id FROM w_memories`)["id"]), sm.Rel})
		}
	}
	db.Put("world_seeded", fmt.Sprint(e.World.SeededAt))
	db.Put("world_tick", fmt.Sprint(e.World.Tick))
	db.Put("owner_entity", "10")
	if pp := os.Getenv("EXP_PARAM"); pp != "" {
		f, _ := strconv.ParseFloat(os.Getenv("EXP_FACTOR"), 64)
		SetV2Param(pp, f)
		SetV3Param(pp, f)
	}
	switch engine {
	case "v2":
		w.InitV2()
	case "v3":
		w.InitV3()
	}
	for _, j := range tagJobs {
		w.TagMemory(j.id, j.tags...)
	}
	for _, j := range relJobs {
		for _, pn := range profNames {
			w.SetMemRel(j.id, pn, j.rel[pn])
		}
	}

	type daySnap struct {
		Day        int64
		SkillVar   float64
		SkillMean  float64
		ProfEntr   float64
		FriendPct  float64
		MeanTie    float64
		TieGini    float64
		Fund       float64
		OwnerFunds float64
		OwnerState string
		Profs      map[string]string
		Funds      map[string]float64
		States     map[string]int
	}
	var days []daySnap
	gini := func(x []float64) float64 {
		if len(x) == 0 {
			return 0
		}
		sort.Float64s(x)
		n, s, c := float64(len(x)), 0.0, 0.0
		for i, v := range x {
			s += v
			c += float64(i+1) * v
		}
		if s == 0 {
			return 0
		}
		return (2*c)/(n*s) - (n+1)/n
	}
	snap := func(day int64) {
		s := daySnap{Day: day, Profs: map[string]string{}, Funds: map[string]float64{}, States: map[string]int{}}
		ids := []int64{}
		cnt := map[string]int{}
		for _, en := range w.entities() {
			if en.kind == "owner" {
				s.OwnerState = en.state
				continue
			}
			ids = append(ids, en.id)
			cnt[en.prof]++
			s.Profs[en.name] = en.prof
			s.States[en.state]++
		}
		n := float64(len(ids))
		vs, ms := 0.0, 0.0
		for _, k := range skillPool {
			lv := []float64{}
			for _, id := range ids {
				lv = append(lv, w.skills(id)[k])
			}
			m := 0.0
			for _, x := range lv {
				m += x
			}
			m /= n
			v := 0.0
			for _, x := range lv {
				v += (x - m) * (x - m)
			}
			vs += v / n
			ms += m
		}
		s.SkillVar, s.SkillMean = vs/float64(len(skillPool)), ms/float64(len(skillPool))
		for _, c := range cnt {
			q := float64(c) / n
			s.ProfEntr -= q * math.Log2(q)
		}
		pairs := n * (n - 1) / 2
		ties := []float64{}
		rows, _ := db.Query(`SELECT r.strength AS s FROM w_relationships r JOIN w_entities a ON a.id=r.a JOIN w_entities b ON b.id=r.b WHERE a.kind='resident' AND b.kind='resident'`)
		f := 0
		for _, r := range rows {
			v := toF(r["s"])
			ties = append(ties, v)
			if v >= 0.5 {
				f++
			}
		}
		for len(ties) < int(pairs) {
			ties = append(ties, 0)
		}
		tsum := 0.0
		for _, v := range ties {
			tsum += v
		}
		s.FriendPct, s.MeanTie, s.TieGini = float64(f)/pairs, tsum/pairs, gini(ties)
		acc, _ := db.Query(`SELECT e.id,e.name,a.balance+a.support_fund+a.reserve AS f FROM w_entities e JOIN w_accounts a ON a.entity_id=e.id`)
		for _, r := range acc {
			if toInt(r["id"]) == 10 {
				s.OwnerFunds = toF(r["f"])
			} else {
				s.Funds[str(r["name"])] = toF(r["f"])
			}
		}
		s.Fund = w.accountOf(0).balance
		days = append(days, s)
	}
	snap(e.World.Tick / 144)
	for tk := e.World.Tick + 1; tk <= lastDay*144; tk++ {
		clockT += 600
		w.Tick()
		if tk%144 == 0 {
			w.Day()
			snap(tk / 144)
		}
	}
	changes, _ := db.Query(`SELECT tick,entity_id,text FROM w_events WHERE kind='profession_changed' ORDER BY id`)
	states, _ := db.Query(`SELECT tick,entity_id,text FROM w_events WHERE kind='existence_state_changed' ORDER BY id`)
	meetings := db.One(`SELECT COUNT(*) AS n FROM w_events WHERE kind='entity_interacted'`)
	tiesEnd, _ := db.Query(`SELECT a,b,strength FROM w_relationships ORDER BY a,b`)
	memCheck := map[string]any{
		"tags":      toInt(db.One(`SELECT COUNT(*) AS n FROM sqlite_master WHERE name='w_memtags'`)["n"]),
		"memories":  toInt(db.One(`SELECT COUNT(*) AS n FROM w_memories WHERE text IN ('(owner message)') OR importance=0.9`)["n"]),
		"retrieved": 0,
	}
	if engine != "v1" {
		memCheck["retrieved"] = toInt(db.One(`SELECT COUNT(*) AS n FROM w_mem_retrieved`)["n"])
	}
	out := map[string]any{"engine": engine, "mem": memMode, "seed": seed, "pop": pop, "stress": stress, "days_run": lastDay,
		"param": os.Getenv("EXP_PARAM"), "factor": os.Getenv("EXP_FACTOR"),
		"days": days, "changes": changes, "state_changes": states, "meetings": toInt(meetings["n"]), "ties_end": tiesEnd, "memcheck": memCheck}
	b, _ = json.Marshal(out)
	os.WriteFile(os.Getenv("EXP_OUT"), b, 0o644)
}
