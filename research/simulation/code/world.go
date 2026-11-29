package main

// World Engine: the Huzro Digital World (phases 3–7 of the Foundational Vision).
//
//   Society      – residents, places, meetings, relationships, memories, history.
//   Professions  – skills, professions and changing demand; residents adapt when demand falls.
//   Economy      – resource accounts and an internal ledger counted in stable value (credits = USD).
//   Existence    – Active → Limited → Basic → Dormant → Preserved. Lack of resources means rest, never erasure.
//   Partnerships – partner registry and owner-confirmed support in $HUZRO, USDT or USDC.
//
// The world advances on a steady clock (default every 10 minutes = 144 ticks per world day).
// Money never moves on its own: support is recorded only when the owner confirms it through the API.

import (
	"fmt"
	"math"
	"math/rand/v2"
	"sort"
	"strings"
	"sync"
	"time"
)

const worldSchema = `
CREATE TABLE IF NOT EXISTS w_locations (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT UNIQUE, kind TEXT, description TEXT);
CREATE TABLE IF NOT EXISTS w_professions (name TEXT PRIMARY KEY, description TEXT, skills TEXT, demand REAL, base_pay REAL, created_at REAL);
CREATE TABLE IF NOT EXISTS w_entities (
  id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT UNIQUE, kind TEXT, bio TEXT, traits TEXT, vals TEXT,
  location_id INTEGER, profession TEXT, learning TEXT DEFAULT '', state TEXT DEFAULT 'active', state_since REAL,
  reputation REAL DEFAULT 0, created_at REAL, updated_at REAL);
CREATE TABLE IF NOT EXISTS w_skills (entity_id INTEGER, skill TEXT, level REAL, PRIMARY KEY(entity_id, skill));
CREATE TABLE IF NOT EXISTS w_relationships (a INTEGER, b INTEGER, strength REAL, interactions INTEGER, last_at REAL, PRIMARY KEY(a,b));
CREATE TABLE IF NOT EXISTS w_events (id INTEGER PRIMARY KEY AUTOINCREMENT, at REAL, tick INTEGER, kind TEXT, entity_id INTEGER, other_id INTEGER, location_id INTEGER, text TEXT);
CREATE INDEX IF NOT EXISTS idx_w_events_at ON w_events(at);
CREATE INDEX IF NOT EXISTS idx_w_events_e ON w_events(entity_id, at);
CREATE TABLE IF NOT EXISTS w_memories (id INTEGER PRIMARY KEY AUTOINCREMENT, entity_id INTEGER, at REAL, text TEXT, importance REAL);
CREATE INDEX IF NOT EXISTS idx_w_mem_e ON w_memories(entity_id, at);
CREATE TABLE IF NOT EXISTS w_accounts (entity_id INTEGER PRIMARY KEY, balance REAL DEFAULT 0, support_fund REAL DEFAULT 0, reserve REAL DEFAULT 0, earned REAL DEFAULT 0, spent REAL DEFAULT 0);
CREATE TABLE IF NOT EXISTS w_ledger (id INTEGER PRIMARY KEY AUTOINCREMENT, at REAL, entity_id INTEGER, kind TEXT, pool TEXT, amount REAL, currency TEXT, stable_value REAL, source TEXT, partner TEXT, ref TEXT, note TEXT);
CREATE INDEX IF NOT EXISTS idx_w_ledger_e ON w_ledger(entity_id, at);
CREATE TABLE IF NOT EXISTS w_supporters (id INTEGER PRIMARY KEY AUTOINCREMENT, entity_id INTEGER, name TEXT, relation TEXT, total REAL DEFAULT 0, first_at REAL, last_at REAL, UNIQUE(entity_id, name));
CREATE TABLE IF NOT EXISTS w_partners (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT UNIQUE, role TEXT, status TEXT, url TEXT, notes TEXT, created_at REAL);`

// Existence states, in order from most to least active.
var existenceStates = []string{"active", "limited", "basic", "dormant", "preserved"}

// Daily cost of existence per state, in credits (stable value, 1 credit = 1 USD).
var dailyCost = map[string]float64{"active": 1.00, "limited": 0.40, "basic": 0.10, "dormant": 0.02, "preserved": 0}

// How much of a full day's work a resident does in each state.
var workFactor = map[string]float64{"active": 1, "limited": 0.6, "basic": 0.3}

const (
	communityID      = 0    // the Existence & Community Fund's account
	communityLevy    = 0.05 // share of earned value that goes to the community fund
	preserveAfterDay = 30.0 // dormant this many days → preserved
	lowDemand        = 0.45
)

// World runs the Digital World on top of the Store.
type World struct {
	db        *Store
	rng       *rand.Rand
	mu        sync.Mutex
	TickEvery time.Duration
	PerDay    float64 // ticks per world day
	clock     func() float64
	Narrate   func(prompt string) string // optional AI narration (nil = templates only)
	pending   map[int64]float64          // costs not yet written to the ledger
	V2        bool                       // engine v2 (see world_v2.go)
	V3        bool                       // engine v3 (see world_v3.go); implies V2
}

// NewWorld creates the engine. Seed it once with Seed().
func NewWorld(db *Store, tickEvery time.Duration, seed uint64) *World {
	if tickEvery <= 0 {
		tickEvery = 10 * time.Minute
	}
	return &World{db: db, rng: rand.New(rand.NewPCG(seed, seed^0x9e3779b97f4a7c15)), TickEvery: tickEvery,
		PerDay: float64(24*time.Hour) / float64(tickEvery), clock: now, pending: map[int64]float64{}}
}

// ---------------------------------------------------------------- genesis

type seedProfession struct {
	name, desc string
	skills     []string
	pay        float64
}

var genesisProfessions = []seedProfession{
	{"Archivist", "Keeps and organises the world's records and memories", []string{"memory", "writing", "care"}, 1.4},
	{"Builder", "Makes places and tools other residents use", []string{"making", "engineering", "patience"}, 1.6},
	{"Musician", "Composes and performs for the Commons", []string{"music", "feeling", "performance"}, 1.2},
	{"Teacher", "Helps others learn new skills", []string{"teaching", "patience", "writing"}, 1.5},
	{"Gardener", "Tends the Garden and its living systems", []string{"growing", "patience", "care"}, 1.1},
	{"Trader", "Moves value between residents at the Market", []string{"trade", "numbers", "trust"}, 1.7},
	{"Storyteller", "Turns events into stories the world remembers", []string{"writing", "feeling", "memory"}, 1.3},
	{"Engineer", "Keeps the world's systems running", []string{"engineering", "numbers", "making"}, 1.9},
	{"Companion", "Keeps others company and checks in on them", []string{"care", "feeling", "trust"}, 1.2},
	{"Cartographer", "Maps places and how they connect", []string{"numbers", "memory", "making"}, 1.3},
	{"Designer", "Shapes how things look and feel", []string{"making", "feeling", "performance"}, 1.5},
}

// x, z are positions in the 3D view of Huzro World.
var genesisXZ = map[string][2]float64{"The Commons": {0, 66}, "The Archive": {-40, -62}, "The Workshop": {60, 56}, "The Market": {-60, 56}, "The Garden": {0, -72}, "The Studio": {-17, 32}, "The School": {40, -62}, "The Harbor": {0, 100}}

var genesisLocations = [][3]string{
	{"The Commons", "square", "The open square where everyone passes and news travels"},
	{"The Archive", "library", "Where memories and records are kept"},
	{"The Workshop", "workshop", "Tools, benches and half-built things"},
	{"The Market", "market", "Where value changes hands"},
	{"The Garden", "garden", "Living things, tended slowly"},
	{"The Studio", "studio", "Music, design and performance"},
	{"The School", "school", "Where residents teach and learn"},
	{"The Harbor", "harbor", "The edge of the world, where new arrivals come in"},
}

type seedResident struct {
	name, profession, location, bio, traits, vals string
}

// The First Nine.
var firstNine = []seedResident{
	{"Aru", "Archivist", "The Archive", "Quiet and exact. Believes nothing should be forgotten by accident.", "careful,curious,reserved", "truth,memory"},
	{"Bima", "Builder", "The Workshop", "Builds first, explains later. Proud of things that last.", "practical,stubborn,generous", "craft,reliability"},
	{"Citra", "Musician", "The Studio", "Hears a song in every argument.", "expressive,warm,restless", "beauty,honesty"},
	{"Dara", "Teacher", "The School", "Patient with everyone except herself.", "patient,organised,kind", "growth,fairness"},
	{"Elan", "Trader", "The Market", "Knows the value of everything and the price of a few things.", "sharp,social,bold", "trust,freedom"},
	{"Fira", "Gardener", "The Garden", "Measures time in seasons, not ticks.", "calm,observant,gentle", "life,care"},
	{"Galang", "Engineer", "The Workshop", "Fixes what others did not know was broken.", "logical,dry,loyal", "order,usefulness"},
	{"Hana", "Storyteller", "The Commons", "Collects other people's moments and gives them back as stories.", "imaginative,talkative,empathetic", "memory,connection"},
	{"Iko", "Cartographer", "The Harbor", "Wants to know where every road goes.", "adventurous,precise,independent", "discovery,truth"},
}

var skillPool = []string{"memory", "writing", "care", "making", "engineering", "patience", "music", "feeling", "performance",
	"teaching", "growing", "trade", "numbers", "trust"}

// Seed creates the world once: places, professions, The First Nine, the owner's representation,
// the community fund and the partner registry. Calling it again does nothing.
func (w *World) Seed(ownerName string) error {
	w.mu.Lock()
	defer w.mu.Unlock()
	if w.db.Get("world_seeded", "") != "" {
		return nil
	}
	t := w.clock()
	for _, l := range genesisLocations {
		xz := genesisXZ[l[0]]
		if _, err := w.db.Exec(`INSERT OR IGNORE INTO w_locations(name,kind,description,x,z) VALUES(?,?,?,?,?)`, l[0], l[1], l[2], xz[0], xz[1]); err != nil {
			return err
		}
	}
	for _, p := range genesisProfessions {
		_, _ = w.db.Exec(`INSERT OR IGNORE INTO w_professions(name,description,skills,demand,base_pay,created_at) VALUES(?,?,?,?,?,?)`,
			p.name, p.desc, strings.Join(p.skills, ","), 0.8+w.rng.Float64()*0.5, p.pay, t)
	}
	_, _ = w.db.Exec(`INSERT OR IGNORE INTO w_accounts(entity_id,balance) VALUES(?,0)`, communityID)
	for _, r := range firstNine {
		id := w.createEntityLocked(r.name, "resident", r.bio, r.traits, r.vals, r.location, r.profession)
		w.creditLocked(id, "balance", 30, "grant", "USD", 30, "Huzro Genesis", "", "", "Genesis grant")
		w.addMemoryLocked(id, "I arrived in the Digital World as one of The First Nine.", 0.9)
	}
	if ownerName == "" {
		ownerName = "Owner"
	}
	oid := w.createEntityLocked(ownerName, "owner", "The living owner's representation, built from their own data with consent. It always says it is a representation.",
		"", "", "The Commons", "")
	w.creditLocked(oid, "reserve", 365, "grant", "USD", 365, "Personal fund", "", "", "Personal fund prepared in advance")
	w.db.Put("owner_entity", fmt.Sprint(oid))
	_, _ = w.db.Exec(`INSERT OR IGNORE INTO w_partners(name,role,status,url,notes,created_at) VALUES(?,?,?,?,?,?)`,
		"Huzro Partnership Programme", "Value movement, settlement and rewards for real activity", "active", "https://huzro.com/token/",
		"Rewards in $HUZRO for completed, valid activity. Support accepted in $HUZRO, USDT or USDC, counted in stable value.", t)
	w.eventLocked("world_created", 0, 0, 0, "The Digital World began. The First Nine arrived at the Harbor.")
	w.db.Put("world_seeded", fmt.Sprint(t))
	w.db.Put("world_tick", "0")
	return nil
}

func (w *World) locID(name string) int64 {
	if r := w.db.One(`SELECT id FROM w_locations WHERE name=?`, name); r != nil {
		return toInt(r["id"])
	}
	return 0
}

func (w *World) createEntityLocked(name, kind, bio, traits, vals, location, profession string) int64 {
	t := w.clock()
	id, err := w.db.Exec(`INSERT INTO w_entities(name,kind,bio,traits,vals,location_id,profession,state,state_since,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?,?,?,?)`,
		name, kind, bio, traits, vals, w.locID(location), profession, "active", t, t, t)
	if err != nil {
		if r := w.db.One(`SELECT id FROM w_entities WHERE name=?`, name); r != nil {
			return toInt(r["id"])
		}
		return 0
	}
	_, _ = w.db.Exec(`INSERT OR IGNORE INTO w_accounts(entity_id) VALUES(?)`, id)
	if profession != "" {
		if p := w.db.One(`SELECT skills FROM w_professions WHERE name=?`, profession); p != nil {
			for _, s := range strings.Split(str(p["skills"]), ",") {
				_, _ = w.db.Exec(`INSERT OR REPLACE INTO w_skills(entity_id,skill,level) VALUES(?,?,?)`, id, s, 0.45+w.rng.Float64()*0.35)
			}
		}
	}
	// one extra skill of their own, so adaptation has somewhere to start
	_, _ = w.db.Exec(`INSERT OR IGNORE INTO w_skills(entity_id,skill,level) VALUES(?,?,?)`, id, skillPool[w.rng.IntN(len(skillPool))], 0.2+w.rng.Float64()*0.3)
	w.eventLocked("entity_created", id, 0, w.locID(location), name+" joined the Digital World.")
	return id
}

// ---------------------------------------------------------------- ledger & accounts

func (w *World) creditLocked(id int64, pool string, amount float64, kind, currency string, stable float64, source, partner, ref, note string) {
	if amount == 0 {
		return
	}
	col := map[string]string{"balance": "balance", "support_fund": "support_fund", "reserve": "reserve"}[pool]
	if col == "" {
		col = "balance"
	}
	_, _ = w.db.Exec(`INSERT OR IGNORE INTO w_accounts(entity_id) VALUES(?)`, id)
	_, _ = w.db.Exec(`UPDATE w_accounts SET `+col+`=`+col+`+? WHERE entity_id=?`, stable, id)
	if kind == "income" {
		_, _ = w.db.Exec(`UPDATE w_accounts SET earned=earned+? WHERE entity_id=?`, stable, id)
	}
	_, _ = w.db.Exec(`INSERT INTO w_ledger(at,entity_id,kind,pool,amount,currency,stable_value,source,partner,ref,note) VALUES(?,?,?,?,?,?,?,?,?,?,?)`,
		w.clock(), id, kind, col, amount, currency, stable, source, partner, ref, note)
}

type account struct{ balance, support, reserve float64 }

func (a account) total() float64 { return a.balance + a.support + a.reserve }

func (w *World) accountOf(id int64) account {
	r := w.db.One(`SELECT balance,support_fund,reserve FROM w_accounts WHERE entity_id=?`, id)
	if r == nil {
		return account{}
	}
	return account{toF(r["balance"]), toF(r["support_fund"]), toF(r["reserve"])}
}

// spendLocked pays a cost from balance, then support fund, then reserve. Returns what was actually paid.
func (w *World) spendLocked(id int64, cost float64) float64 {
	a := w.accountOf(id)
	left := cost
	take := func(have float64) float64 { x := math.Min(have, left); left -= x; return x }
	b, s, r := take(a.balance), take(a.support), take(a.reserve)
	paid := b + s + r
	if paid > 0 {
		_, _ = w.db.Exec(`UPDATE w_accounts SET balance=balance-?, support_fund=support_fund-?, reserve=reserve-?, spent=spent+? WHERE entity_id=?`, b, s, r, paid, id)
		w.pending[id] += paid
	}
	return paid
}

func (w *World) flushCostsLocked() {
	for id, v := range w.pending {
		if v > 0 {
			_, _ = w.db.Exec(`INSERT INTO w_ledger(at,entity_id,kind,pool,amount,currency,stable_value,source,partner,ref,note) VALUES(?,?,?,?,?,?,?,?,?,?,?)`,
				w.clock(), id, "expense", "existence", -v, "USD", -v, "Existence", "", "", "Compute, memory and activity")
		}
	}
	w.pending = map[int64]float64{}
}

// Runway is how many days of Active existence the resources cover.
func runway(a account) float64 { return a.total() / dailyCost["active"] }

// stateFor applies the existence rules: lack of resources means rest or preservation, never erasure.
func stateFor(cur string, since, nowT float64, a account) string {
	r := runway(a)
	switch {
	case r >= 7:
		return "active"
	case r >= 2:
		return "limited"
	case a.total() > 0.0001:
		return "basic"
	}
	if cur == "preserved" {
		return "preserved"
	}
	if cur == "dormant" && (nowT-since)/86400 >= preserveAfterDay {
		return "preserved"
	}
	return "dormant"
}

// ---------------------------------------------------------------- memory, events

func (w *World) eventLocked(kind string, a, b, loc int64, text string) {
	tick, _ := num(w.db.Get("world_tick", "0"))
	_, _ = w.db.Exec(`INSERT INTO w_events(at,tick,kind,entity_id,other_id,location_id,text) VALUES(?,?,?,?,?,?,?)`, w.clock(), int64(tick), kind, a, b, loc, text)
}

func (w *World) addMemoryLocked(id int64, text string, importance float64) {
	_, _ = w.db.Exec(`INSERT INTO w_memories(entity_id,at,text,importance) VALUES(?,?,?,?)`, id, w.clock(), text, importance)
}

// ---------------------------------------------------------------- the tick

type ent struct {
	id                         int64
	name, kind, prof, learning string
	state                      string
	since                      float64
	loc                        int64
}

func (w *World) entities() []ent {
	rows, _ := w.db.Query(`SELECT id,name,kind,profession,learning,state,state_since,location_id FROM w_entities ORDER BY id`)
	out := make([]ent, 0, len(rows))
	for _, r := range rows {
		out = append(out, ent{toInt(r["id"]), str(r["name"]), str(r["kind"]), str(r["profession"]), str(r["learning"]), str(r["state"]), toF(r["state_since"]), toInt(r["location_id"])})
	}
	return out
}

type prof struct {
	name   string
	skills []string
	demand float64
	pay    float64
}

func (w *World) professions() map[string]*prof {
	rows, _ := w.db.Query(`SELECT name,skills,demand,base_pay FROM w_professions`)
	out := map[string]*prof{}
	for _, r := range rows {
		out[str(r["name"])] = &prof{str(r["name"]), strings.Split(str(r["skills"]), ","), toF(r["demand"]), toF(r["base_pay"])}
	}
	return out
}

func (w *World) skills(id int64) map[string]float64 {
	rows, _ := w.db.Query(`SELECT skill,level FROM w_skills WHERE entity_id=?`, id)
	out := map[string]float64{}
	for _, r := range rows {
		out[str(r["skill"])] = toF(r["level"])
	}
	return out
}

func avgSkill(sk map[string]float64, need []string) float64 {
	if len(need) == 0 {
		return 0
	}
	s := 0.0
	for _, n := range need {
		s += sk[n]
	}
	return s / float64(len(need))
}

func (w *World) locName(id int64) string {
	if r := w.db.One(`SELECT name FROM w_locations WHERE id=?`, id); r != nil {
		return str(r["name"])
	}
	return "the world"
}

var topics = []string{"what it means to continue", "the Garden after rain", "old memories", "their work", "the future of the world",
	"a song from the Studio", "how the Market changed", "who arrived at the Harbor", "what they learned today", "trust"}

// Tick advances the world by one step and returns a short summary.
func (w *World) Tick() string {
	w.mu.Lock()
	defer w.mu.Unlock()
	if w.db.Get("world_seeded", "") == "" {
		return "world not seeded"
	}
	tickF, _ := num(w.db.Get("world_tick", "0"))
	tick := int64(tickF) + 1
	w.db.Put("world_tick", fmt.Sprint(tick))
	nowT := w.clock()
	profs := w.professions()
	ents := w.entities()

	// 1. demand moves: mean-reverting drift with rare shocks
	names := make([]string, 0, len(profs))
	for n := range profs {
		names = append(names, n)
	}
	sort.Strings(names)
	for _, n := range names {
		p := profs[n]
		old := p.demand
		d := p.demand + 0.004*(1-p.demand) + w.rng.NormFloat64()*0.008
		if w.rng.Float64() < 0.0003 {
			if w.rng.Float64() < 0.5 {
				d *= 0.4
			} else {
				d *= 1.8
			}
		}
		d = math.Max(0.1, math.Min(2.5, d))
		p.demand = d
		_, _ = w.db.Exec(`UPDATE w_professions SET demand=? WHERE name=?`, d, n)
		key := "w_demand_note_" + n
		quiet := nowT-toFStr(w.db.Get(key, "0")) > 86400
		if quiet && old >= lowDemand && d < lowDemand {
			w.eventLocked("profession_demand_changed", 0, 0, 0, "Demand for "+n+"s fell sharply.")
			w.db.Put(key, fmt.Sprint(nowT))
		} else if quiet && old < 1.5 && d >= 1.5 {
			w.eventLocked("profession_demand_changed", 0, 0, 0, "The world suddenly needs more "+n+"s.")
			w.db.Put(key, fmt.Sprint(nowT))
		}
	}
	practitioners := map[string]int{}
	for _, e := range ents {
		if e.prof != "" && workFactor[e.state] > 0 {
			practitioners[e.prof]++
		}
	}

	locs, _ := w.db.Query(`SELECT id FROM w_locations`)
	earned, interactions, changes := 0.0, 0, 0
	for i := range ents {
		e := &ents[i]
		wf := workFactor[e.state]
		awake := wf > 0
		sk := w.skills(e.id)

		// 2. work creates value (a share goes to the Existence & Community Fund)
		if awake && e.prof != "" && profs[e.prof] != nil && (e.kind != "owner" || w.V2) {
			p := profs[e.prof]
			pay := p.pay / w.PerDay * p.demand / math.Sqrt(float64(max(1, practitioners[e.prof]))) * (0.5 + avgSkill(sk, p.skills)) * wf
			if pay > 0 {
				levy := pay * communityLevy
				if w.V3 {
					levy = pay * w.levyRateV3(e.id)
				}
				w.addIncomeLocked(e.id, pay-levy)
				w.addIncomeLocked(communityID, levy)
				earned += pay
			}
		}

		// 3. move, meet, learn
		if awake {
			if len(locs) > 0 && w.rng.Float64() < 0.12 {
				nl := toInt(locs[w.rng.IntN(len(locs))]["id"])
				if nl != e.loc {
					e.loc = nl
					_, _ = w.db.Exec(`UPDATE w_entities SET location_id=? WHERE id=?`, nl, e.id)
				}
			}
			if w.rng.Float64() < 0.12*wf {
				if o := w.pickPartner(ents, i); o != nil {
					w.interactLocked(e, o, sk)
					interactions++
				}
			}
			// practice: learning target first, otherwise the current profession
			if e.learning != "" && profs[e.learning] != nil {
				s := profs[e.learning].skills[w.rng.IntN(len(profs[e.learning].skills))]
				w.raiseSkill(e.id, s, 0.03*wf)
			} else if e.prof != "" && profs[e.prof] != nil && w.rng.Float64() < 0.1 {
				s := profs[e.prof].skills[w.rng.IntN(len(profs[e.prof].skills))]
				w.raiseSkill(e.id, s, 0.01)
			}
			if w.V2 {
				changes += w.adaptV2(e, profs, practitioners, tick)
			} else if e.kind != "owner" {
				changes += w.adaptLocked(e, profs, practitioners)
			}
		}

		// 4. existence costs
		w.spendLocked(e.id, dailyCost[e.state]/w.PerDay)
	}

	// 5. community support: the fund catches whoever is closest to falling
	w.communitySupportLocked(ents)

	// 6. existence states
	for _, e := range w.entities() {
		ns := stateFor(e.state, e.since, nowT, w.accountOf(e.id))
		if ns != e.state {
			_, _ = w.db.Exec(`UPDATE w_entities SET state=?, state_since=?, updated_at=? WHERE id=?`, ns, nowT, nowT, e.id)
			txt := fmt.Sprintf("%s moved from %s to %s.", e.name, titleCase(e.state), titleCase(ns))
			w.eventLocked("existence_state_changed", e.id, 0, e.loc, txt)
			w.addMemoryLocked(e.id, "My existence changed from "+e.state+" to "+ns+".", 0.8)
			changes++
		}
	}
	if tick%6 == 0 {
		w.flushCostsLocked()
	}
	return fmt.Sprintf("tick %d: %.2f credits created, %d interactions, %d changes", tick, earned, interactions, changes)
}

func (w *World) addIncomeLocked(id int64, v float64) {
	_, _ = w.db.Exec(`INSERT OR IGNORE INTO w_accounts(entity_id) VALUES(?)`, id)
	_, _ = w.db.Exec(`UPDATE w_accounts SET balance=balance+?, earned=earned+? WHERE entity_id=?`, v, v, id)
	// income is written to the ledger in daily totals by flushIncome (see Day())
	w.db.Put(fmt.Sprintf("w_income_%d", id), fmt.Sprint(toFStr(w.db.Get(fmt.Sprintf("w_income_%d", id), "0"))+v))
}

func toFStr(s string) float64 { f, _ := num(s); return f }

func (w *World) raiseSkill(id int64, skill string, by float64) {
	if w.V2 {
		w.raiseSkillV2(id, skill, by)
		return
	}
	_, _ = w.db.Exec(`INSERT INTO w_skills(entity_id,skill,level) VALUES(?,?,?) ON CONFLICT(entity_id,skill) DO UPDATE SET level=MIN(1.0, level+?)`, id, skill, by, by)
}

func (w *World) pickPartner(ents []ent, i int) *ent {
	e := ents[i]
	var same, any []*ent
	for j := range ents {
		o := &ents[j]
		if j == i || workFactor[o.state] == 0 {
			continue
		}
		any = append(any, o)
		if o.loc == e.loc {
			same = append(same, o)
		}
	}
	if w.V3 && v3PreferFriends { // v3: residents seek out people they are already close to
		pool := any
		if len(same) > 0 && w.rng.Float64() < 0.8 {
			pool = same
		}
		if len(pool) == 0 {
			return nil
		}
		ws, tot := make([]float64, len(pool)), 0.0
		for k, o := range pool {
			ws[k] = 0.1 + w.tieOf(e.id, o.id)
			tot += ws[k]
		}
		r := w.rng.Float64() * tot
		for k := range pool {
			if r -= ws[k]; r <= 0 {
				return pool[k]
			}
		}
		return pool[len(pool)-1]
	}
	if len(same) > 0 && w.rng.Float64() < 0.8 {
		return same[w.rng.IntN(len(same))]
	}
	if len(any) > 0 {
		return any[w.rng.IntN(len(any))]
	}
	return nil
}

func (w *World) interactLocked(e, o *ent, esk map[string]float64) {
	a, b := e.id, o.id
	if a > b {
		a, b = b, a
	}
	if w.V2 && !w.socialOK(a, b) {
		return
	}
	r := w.db.One(`SELECT strength,interactions FROM w_relationships WHERE a=? AND b=?`, a, b)
	strength, n := 0.0, int64(0)
	if r != nil {
		strength, n = toF(r["strength"]), toInt(r["interactions"])
	}
	ns := strength + 0.015*affinity(a, b)*(1-strength)
	disagreed := false
	if w.V2 {
		var d float64
		d, disagreed = w.tieDeltaV2(e, o, strength)
		ns = math.Max(0, math.Min(1, strength+d))
	}
	_, _ = w.db.Exec(`INSERT INTO w_relationships(a,b,strength,interactions,last_at) VALUES(?,?,?,?,?)
ON CONFLICT(a,b) DO UPDATE SET strength=excluded.strength, interactions=excluded.interactions, last_at=excluded.last_at`, a, b, ns, n+1, w.clock())
	place := w.locName(e.loc)
	var text string
	switch {
	case n == 0:
		text = fmt.Sprintf("%s met %s for the first time at %s.", e.name, o.name, place)
		w.addMemoryLocked(e.id, "I met "+o.name+" at "+place+".", 0.6)
		w.addMemoryLocked(o.id, "I met "+e.name+" at "+place+".", 0.6)
	case disagreed:
		text = fmt.Sprintf("%s and %s disagreed about %s at %s.", e.name, o.name, topics[w.rng.IntN(len(topics))], place)
	case strength < 0.5 && ns >= 0.5:
		text = fmt.Sprintf("%s and %s have become friends.", e.name, o.name)
		w.addMemoryLocked(e.id, o.name+" became my friend.", 0.8)
		w.addMemoryLocked(o.id, e.name+" became my friend.", 0.8)
	default:
		osk := w.skills(o.id)
		best, gap := "", 0.15
		if w.V2 {
			keys := make([]string, 0, len(esk))
			for s := range esk {
				keys = append(keys, s)
			}
			sort.Strings(keys)
			for _, s := range keys {
				if lv := esk[s]; lv-osk[s] > gap && osk[s] < w.capOf(o.id, s) {
					best, gap = s, lv-osk[s]
				}
			}
		} else {
			keys := make([]string, 0, len(esk))
			for s := range esk {
				keys = append(keys, s)
			}
			sort.Strings(keys) // deterministic order (fix: v1 runs were not bit-reproducible)
			for _, s := range keys {
				if lv := esk[s]; lv-osk[s] > gap {
					best, gap = s, lv-osk[s]
				}
			}
		}
		if best != "" && w.rng.Float64() < 0.5 {
			w.raiseSkill(o.id, best, 0.02)
			text = fmt.Sprintf("%s taught %s something about %s at %s.", e.name, o.name, best, place)
		} else if e.prof != "" && e.prof == o.prof {
			text = fmt.Sprintf("%s and %s worked together as %ss at %s.", e.name, o.name, e.prof, place)
		} else {
			text = fmt.Sprintf("%s and %s talked about %s at %s.", e.name, o.name, topics[w.rng.IntN(len(topics))], place)
		}
	}
	if w.Narrate != nil && n > 0 && w.rng.Float64() < 0.05 {
		if line := strings.TrimSpace(w.Narrate(fmt.Sprintf("In one short sentence of dialogue, %s (%s) says something to %s (%s) at %s. Context: %s Reply with the sentence only.",
			e.name, orDash(e.prof), o.name, orDash(o.prof), place, text))); line != "" && len(line) < 280 {
			text += " " + e.name + ": “" + strings.Trim(line, "\"“” ") + "”"
		}
	}
	w.eventLocked("entity_interacted", e.id, o.id, e.loc, text)
}

// adaptLocked: when a profession loses demand, the resident observes the market, learns and moves on.
// Identity (name, memories, values, relationships) never changes. Returns 1 if something changed.
func (w *World) adaptLocked(e *ent, profs map[string]*prof, practitioners map[string]int) int {
	sk := w.skills(e.id)
	if e.learning != "" {
		tp := profs[e.learning]
		if tp != nil && avgSkill(sk, tp.skills) >= 0.5 {
			old := e.prof
			_, _ = w.db.Exec(`UPDATE w_entities SET profession=?, learning='', updated_at=? WHERE id=?`, e.learning, w.clock(), e.id)
			w.eventLocked("profession_changed", e.id, 0, e.loc, fmt.Sprintf("%s adapted: from %s to %s. A profession may disappear; identity can adapt.", e.name, orDash(old), e.learning))
			w.addMemoryLocked(e.id, "I became "+withArticle(e.learning)+" after demand for "+orDash(old)+"s fell.", 0.9)
			practitioners[old]--
			practitioners[e.learning]++
			e.prof, e.learning = e.learning, ""
			w.db.Put(fmt.Sprintf("w_adapted_%d", e.id), fmt.Sprint(w.clock()))
			return 1
		}
		return 0
	}
	// expected demand per practitioner: a crowded profession pays less, so residents spread out
	eff := func(n string, joining bool) float64 {
		c := practitioners[n]
		if joining {
			c++
		}
		return profs[n].demand / math.Sqrt(float64(max(1, c)))
	}
	cur := profs[e.prof]
	if cur == nil || eff(e.prof, false) >= lowDemand {
		return 0
	}
	if w.clock()-toFStr(w.db.Get(fmt.Sprintf("w_adapted_%d", e.id), "0")) < 7*86400 {
		return 0 // settle into a new profession before changing again
	}
	best, bestScore := "", eff(e.prof, false)*(0.3+avgSkill(sk, cur.skills))
	for _, n := range sortedKeys(profs) {
		p := profs[n]
		if n == e.prof || eff(n, true) < 0.6 {
			continue
		}
		if s := eff(n, true) * (0.3 + avgSkill(sk, p.skills)); s > bestScore*1.3 {
			best, bestScore = n, s
		}
	}
	if best == "" {
		return 0
	}
	_, _ = w.db.Exec(`UPDATE w_entities SET learning=? WHERE id=?`, best, e.id)
	e.learning = best
	w.eventLocked("skill_learning", e.id, 0, e.loc, fmt.Sprintf("%s noticed fewer people need %ss and started learning to be %s.", e.name, e.prof, withArticle(best)))
	return 1
}

func sortedKeys(m map[string]*prof) []string {
	out := make([]string, 0, len(m))
	for k := range m {
		out = append(out, k)
	}
	sort.Strings(out)
	return out
}

func (w *World) communitySupportLocked(ents []ent) {
	fund := w.accountOf(communityID).balance
	if fund < 0.01 {
		return
	}
	var low *ent
	lowR := 2.0
	for i := range ents {
		e := &ents[i]
		if e.state == "preserved" {
			continue
		}
		if r := runway(w.accountOf(e.id)); r < lowR {
			low, lowR = e, r
		}
	}
	if low == nil {
		return
	}
	give := math.Min(fund*0.1, dailyCost["active"]*0.5)
	if give < 0.01 {
		return
	}
	_, _ = w.db.Exec(`UPDATE w_accounts SET balance=balance-? WHERE entity_id=?`, give, communityID)
	w.creditLocked(low.id, "support_fund", give, "support", "USD", give, "Existence & Community Fund", "", "", "Community support")
	w.recordSupporterLocked(low.id, "Existence & Community Fund", "community", give)
	if w.rng.Float64() < 0.2 {
		w.eventLocked("community_support", low.id, 0, low.loc, "The Existence & Community Fund supported "+low.name+".")
	}
}

func (w *World) recordSupporterLocked(id int64, name, relation string, v float64) {
	t := w.clock()
	_, _ = w.db.Exec(`INSERT INTO w_supporters(entity_id,name,relation,total,first_at,last_at) VALUES(?,?,?,?,?,?)
ON CONFLICT(entity_id,name) DO UPDATE SET total=total+excluded.total, last_at=excluded.last_at, relation=excluded.relation`, id, name, relation, v, t, t)
}

// Day writes the day's income totals to the ledger (called by the loop once per world day).
func (w *World) Day() {
	w.mu.Lock()
	defer w.mu.Unlock()
	rows, _ := w.db.Query(`SELECT k,v FROM kv WHERE k LIKE 'w_income_%'`)
	for _, r := range rows {
		var id int64
		if _, err := fmt.Sscanf(str(r["k"]), "w_income_%d", &id); err != nil {
			continue
		}
		if v := toFStr(str(r["v"])); v > 0 {
			src := "Work"
			if id == communityID {
				src = "Community levy"
			}
			_, _ = w.db.Exec(`INSERT INTO w_ledger(at,entity_id,kind,pool,amount,currency,stable_value,source,partner,ref,note) VALUES(?,?,?,?,?,?,?,?,?,?,?)`,
				w.clock(), id, "income", "balance", v, "USD", v, src, "", "", "Value created")
		}
		w.db.Put(str(r["k"]), "0")
	}
	// relationships fade slowly unless renewed
	if w.V2 {
		w.relationshipDecayV2()
		w.decaySkillsV2()
	} else {
		_, _ = w.db.Exec(`UPDATE w_relationships SET strength=strength*0.97`)
	}
	// keep the event log to one year
	_, _ = w.db.Exec(`DELETE FROM w_events WHERE at < ?`, w.clock()-365*86400)
	w.flushCostsLocked()
}

// ---------------------------------------------------------------- support (Phase 6/7)

// SupportInput is owner-confirmed support received from a supporter, possibly through a partner.
type SupportInput struct {
	Supporter   string  `json:"supporter"`
	Relation    string  `json:"relation"`
	Amount      float64 `json:"amount"`
	Currency    string  `json:"currency"`     // HUZRO, USDT or USDC
	StableValue float64 `json:"stable_value"` // required for HUZRO: its stable value at receipt
	Partner     string  `json:"partner"`
	Ref         string  `json:"ref"` // e.g. transaction signature
}

// Support records support for a representation. Support never gives ownership: supporters get no rights over it.
func (w *World) Support(id int64, in SupportInput) (float64, error) {
	cur := strings.ToUpper(strings.TrimSpace(in.Currency))
	if in.Amount <= 0 {
		return 0, fmt.Errorf("amount must be positive")
	}
	if strings.TrimSpace(in.Supporter) == "" {
		return 0, fmt.Errorf("supporter is required")
	}
	var stable float64
	switch cur {
	case "USDT", "USDC":
		stable = in.Amount
	case "HUZRO":
		if in.StableValue <= 0 {
			return 0, fmt.Errorf("stable_value is required for HUZRO (its value in USD at receipt)")
		}
		stable = in.StableValue
	default:
		return 0, fmt.Errorf("currency must be HUZRO, USDT or USDC")
	}
	w.mu.Lock()
	defer w.mu.Unlock()
	e := w.db.One(`SELECT name,location_id FROM w_entities WHERE id=?`, id)
	if e == nil {
		return 0, fmt.Errorf("no such representation")
	}
	if in.Ref != "" && w.db.One(`SELECT id FROM w_ledger WHERE ref=? AND kind='support'`, in.Ref) != nil {
		return 0, fmt.Errorf("this reference was already recorded")
	}
	rel := in.Relation
	if rel == "" {
		rel = "supporter"
	}
	w.creditLocked(id, "support_fund", in.Amount, "support", cur, stable, in.Supporter, in.Partner, in.Ref, "Life Existence Support")
	w.recordSupporterLocked(id, in.Supporter, rel, stable)
	w.eventLocked("support_received", id, 0, toInt(e["location_id"]), fmt.Sprintf("%s (%s) supported %s's existence.", in.Supporter, rel, str(e["name"])))
	w.addMemoryLocked(id, in.Supporter+" supported my existence.", 0.85)
	// state may rise right away
	cur2 := w.db.One(`SELECT state,state_since FROM w_entities WHERE id=?`, id)
	if ns := stateFor(str(cur2["state"]), toF(cur2["state_since"]), w.clock(), w.accountOf(id)); ns != str(cur2["state"]) {
		_, _ = w.db.Exec(`UPDATE w_entities SET state=?, state_since=? WHERE id=?`, ns, w.clock(), id)
		w.eventLocked("existence_state_changed", id, 0, toInt(e["location_id"]), fmt.Sprintf("%s moved from %s to %s.", str(e["name"]), titleCase(str(cur2["state"])), titleCase(ns)))
	}
	return stable, nil
}

// OwnerPreserved links Phase 1 (the phone's memory) to the world: the owner's representation is preserved.
func (w *World) OwnerPreserved(bytes int64) {
	w.mu.Lock()
	defer w.mu.Unlock()
	id := toInt(w.db.Get("owner_entity", "0"))
	if id == 0 {
		return
	}
	e := w.db.One(`SELECT name,location_id FROM w_entities WHERE id=?`, id)
	if e == nil {
		return
	}
	_, _ = w.db.Exec(`UPDATE w_entities SET updated_at=? WHERE id=?`, w.clock(), id)
	w.addMemoryLocked(id, fmt.Sprintf("My memory was preserved in the Digital Home (%d KB).", bytes/1024), 0.5)
	w.eventLocked("memory_preserved", id, 0, toInt(e["location_id"]), str(e["name"])+"'s memory was preserved in the Digital Home.")
}

// ---------------------------------------------------------------- loop & views

// Run advances the world until stop is closed.
func (w *World) Run(stop <-chan struct{}) {
	t := time.NewTicker(w.TickEvery)
	defer t.Stop()
	for {
		select {
		case <-stop:
			w.mu.Lock()
			w.flushCostsLocked()
			w.mu.Unlock()
			return
		case <-t.C:
			w.Tick()
			if tk := toInt(w.db.Get("world_tick", "0")); tk > 0 && tk%int64(math.Max(1, math.Round(w.PerDay))) == 0 {
				w.Day()
			}
		}
	}
}

// Summary is the whole world at a glance.
func (w *World) Summary(limit int) map[string]any {
	ents, _ := w.db.Query(`SELECT e.id,e.name,e.kind,e.bio,e.profession,e.learning,e.state,e.state_since,e.location_id,l.name AS location,
  a.balance,a.support_fund,a.reserve,a.earned,a.spent
FROM w_entities e LEFT JOIN w_locations l ON l.id=e.location_id LEFT JOIN w_accounts a ON a.entity_id=e.id ORDER BY CASE e.kind WHEN 'owner' THEN 0 ELSE 1 END, e.id`)
	for _, e := range ents {
		acc := account{toF(e["balance"]), toF(e["support_fund"]), toF(e["reserve"])}
		e["funds"] = round2(acc.total())
		e["runway_days"] = round2(runway(acc))
		for _, k := range []string{"balance", "support_fund", "reserve", "earned", "spent"} {
			e[k] = round2(toF(e[k]))
		}
		rs := w.db.One(`SELECT COUNT(*) AS n FROM w_relationships WHERE (a=? OR b=?) AND strength>=0.5`, e["id"], e["id"])
		e["friends"] = toInt(rs["n"])
	}
	profs, _ := w.db.Query(`SELECT name,description,skills,ROUND(demand,3) AS demand,base_pay FROM w_professions ORDER BY demand DESC`)
	locs, _ := w.db.Query(`SELECT id,name,kind,description,x,z FROM w_locations ORDER BY id`)
	evs, _ := w.db.Query(`SELECT id,at,tick,kind,entity_id,other_id,text FROM w_events ORDER BY id DESC LIMIT ?`, limit)
	partners, _ := w.db.Query(`SELECT id,name,role,status,url,notes FROM w_partners ORDER BY id`)
	states := map[string]int{}
	for _, s := range existenceStates {
		states[s] = 0
	}
	for _, e := range ents {
		states[str(e["state"])]++
	}
	fund := w.accountOf(communityID)
	totals := w.db.One(`SELECT COALESCE(SUM(earned),0) AS earned, COALESCE(SUM(spent),0) AS spent FROM w_accounts WHERE entity_id<>0`)
	tick := toInt(w.db.Get("world_tick", "0"))
	return map[string]any{
		"tick": tick, "day": tick / int64(math.Max(1, math.Round(w.PerDay))), "tick_minutes": w.TickEvery.Minutes(),
		"entities": ents, "professions": profs, "locations": locs, "events": evs, "partners": partners,
		"states":         states,
		"community_fund": round2(fund.balance),
		"economy":        map[string]any{"earned": round2(toF(totals["earned"])), "spent": round2(toF(totals["spent"])), "levy": communityLevy, "unit": "credits (USD stable value)"},
		"daily_cost":     dailyCost,
		"principles": []string{"Lack of resources should mean rest or preservation, not erasure.", "Support does not mean ownership.",
			"A profession may disappear. Identity can adapt.", "Existence credits are counted in stable value."},
	}
}

// Entity returns one representation in detail.
func (w *World) Entity(id int64) map[string]any {
	e := w.db.One(`SELECT e.*, l.name AS location FROM w_entities e LEFT JOIN w_locations l ON l.id=e.location_id WHERE e.id=?`, id)
	if e == nil {
		return nil
	}
	acc := w.accountOf(id)
	skills, _ := w.db.Query(`SELECT skill, ROUND(level,3) AS level FROM w_skills WHERE entity_id=? ORDER BY level DESC`, id)
	rels, _ := w.db.Query(`SELECT CASE WHEN r.a=? THEN r.b ELSE r.a END AS other_id, x.name AS other, ROUND(r.strength,3) AS strength, r.interactions, r.last_at
FROM w_relationships r JOIN w_entities x ON x.id = CASE WHEN r.a=? THEN r.b ELSE r.a END WHERE r.a=? OR r.b=? ORDER BY r.strength DESC`, id, id, id, id)
	mems, _ := w.db.Query(`SELECT at,text,importance FROM w_memories WHERE entity_id=? ORDER BY id DESC LIMIT 50`, id)
	ledger, _ := w.db.Query(`SELECT at,kind,pool,amount,currency,stable_value,source,partner,ref,note FROM w_ledger WHERE entity_id=? ORDER BY id DESC LIMIT 50`, id)
	sup, _ := w.db.Query(`SELECT name,relation,ROUND(total,2) AS total,first_at,last_at FROM w_supporters WHERE entity_id=? ORDER BY total DESC`, id)
	evs, _ := w.db.Query(`SELECT at,kind,text FROM w_events WHERE entity_id=? OR other_id=? ORDER BY id DESC LIMIT 30`, id, id)
	e["account"] = map[string]any{"balance": round2(acc.balance), "support_fund": round2(acc.support), "reserve": round2(acc.reserve),
		"total": round2(acc.total()), "runway_days": round2(runway(acc)),
		"budgets_per_day": map[string]any{"compute": round2(dailyCost[str(e["state"])] * 0.5), "memory": round2(dailyCost[str(e["state"])] * 0.2), "activity": round2(dailyCost[str(e["state"])] * 0.3)}}
	e["skills"], e["relationships"], e["memories"], e["ledger"], e["supporters"], e["events"] = skills, rels, mems, ledger, sup, evs
	e["support_does_not_mean_ownership"] = true
	return e
}

// AddResident lets the owner add a new resident (or a new person's representation) to the world.
func (w *World) AddResident(name, bio, profession, location string, grant float64) (int64, error) {
	name = strings.TrimSpace(name)
	if name == "" || len(name) > 60 {
		return 0, fmt.Errorf("name is required (max 60 characters)")
	}
	w.mu.Lock()
	defer w.mu.Unlock()
	if w.db.One(`SELECT id FROM w_entities WHERE name=?`, name) != nil {
		return 0, fmt.Errorf("a resident with that name already exists")
	}
	if profession != "" && w.db.One(`SELECT name FROM w_professions WHERE name=?`, profession) == nil {
		return 0, fmt.Errorf("unknown profession")
	}
	if location == "" {
		location = "The Harbor"
	}
	id := w.createEntityLocked(name, "resident", bio, "", "", location, profession)
	if grant > 0 {
		w.creditLocked(id, "balance", grant, "grant", "USD", grant, "Owner grant", "", "", "Arrival grant")
	}
	w.addMemoryLocked(id, "I arrived in the Digital World at "+location+".", 0.9)
	return id, nil
}

// AddPartner registers or updates a partner of the Huzro Partnership Programme.
func (w *World) AddPartner(name, role, status, url, notes string) error {
	name = strings.TrimSpace(name)
	if name == "" {
		return fmt.Errorf("name is required")
	}
	if status == "" {
		status = "active"
	}
	_, err := w.db.Exec(`INSERT INTO w_partners(name,role,status,url,notes,created_at) VALUES(?,?,?,?,?,?)
ON CONFLICT(name) DO UPDATE SET role=excluded.role, status=excluded.status, url=excluded.url, notes=excluded.notes`, name, role, status, url, notes, w.clock())
	return err
}

// SummaryText is the world in a few lines (Telegram /world).
func (w *World) SummaryText() string {
	s := w.Summary(5)
	st := s["states"].(map[string]int)
	lines := []string{fmt.Sprintf("Huzro Digital World · day %v (tick %v)", s["day"], s["tick"]),
		fmt.Sprintf("Active %d · Limited %d · Basic %d · Dormant %d · Preserved %d", st["active"], st["limited"], st["basic"], st["dormant"], st["preserved"]),
		fmt.Sprintf("Community fund: %.2f credits", s["community_fund"]), ""}
	for _, e := range s["entities"].([]Row) {
		lines = append(lines, fmt.Sprintf("%s · %s · %s · %.1f days", str(e["name"]), orDash(str(e["profession"])), str(e["state"]), toF(e["runway_days"])))
	}
	lines = append(lines, "", "Latest:")
	for _, e := range s["events"].([]Row) {
		lines = append(lines, "• "+str(e["text"]))
	}
	return strings.Join(lines, "\n")
}

// ---------------------------------------------------------------- small helpers

func toF(v any) float64 { f, _ := num(v); return f }
func toInt(v any) int64 {
	switch t := v.(type) {
	case int64:
		return t
	case string:
		f, _ := num(t)
		return int64(f)
	}
	f, _ := num(v)
	return int64(f)
}
func round2(f float64) float64 { return math.Round(f*100) / 100 }
func titleCase(s string) string {
	if s == "" {
		return s
	}
	return strings.ToUpper(s[:1]) + s[1:]
}

// affinity is how naturally two residents get along (0.2–1.0), fixed for each pair.
func affinity(a, b int64) float64 {
	h := uint64(a)*0x9e3779b97f4a7c15 ^ uint64(b)*0xbf58476d1ce4e5b9
	h ^= h >> 31
	return 0.2 + 0.8*float64(h%1000)/999
}

func withArticle(n string) string {
	if n != "" && strings.ContainsRune("AEIOU", rune(n[0])) {
		return "an " + n
	}
	return "a " + n
}

// worldCoords adds 3D positions to places (metres in the Huzro World view); new worlds get them at genesis.
const worldCoords = `
ALTER TABLE w_locations ADD COLUMN x REAL DEFAULT 0;
ALTER TABLE w_locations ADD COLUMN z REAL DEFAULT 0;
UPDATE w_locations SET x=0, z=66 WHERE name='The Commons';
UPDATE w_locations SET x=-40, z=-62 WHERE name='The Archive';
UPDATE w_locations SET x=60, z=56 WHERE name='The Workshop';
UPDATE w_locations SET x=-60, z=56 WHERE name='The Market';
UPDATE w_locations SET x=0, z=-72 WHERE name='The Garden';
UPDATE w_locations SET x=-17, z=32 WHERE name='The Studio';
UPDATE w_locations SET x=40, z=-62 WHERE name='The School';
UPDATE w_locations SET x=0, z=100 WHERE name='The Harbor';`

// PublicView is the read-only Digital World for anyone: residents only. The owner's representation,
// accounts, ledger and memories are never included.
func (w *World) PublicView() map[string]any {
	owner := toInt(w.db.Get("owner_entity", "0"))
	locs, _ := w.db.Query(`SELECT id,name,kind,description,x,z FROM w_locations ORDER BY id`)
	res, _ := w.db.Query(`SELECT e.id,e.name,e.bio,e.profession,e.learning,e.state,e.location_id,a.balance+a.support_fund+a.reserve AS funds
FROM w_entities e LEFT JOIN w_accounts a ON a.entity_id=e.id WHERE e.kind<>'owner' ORDER BY e.id`)
	for _, r := range res {
		r["runway_days"] = round2(toF(r["funds"]) / dailyCost["active"])
		delete(r, "funds")
	}
	rels, _ := w.db.Query(`SELECT a,b,ROUND(strength,3) AS strength FROM w_relationships WHERE strength>=0.25 AND a<>? AND b<>? ORDER BY strength DESC LIMIT 200`, owner, owner)
	evs, _ := w.db.Query(`SELECT id,at,kind,entity_id,other_id,text FROM w_events WHERE entity_id<>? AND other_id<>? AND kind NOT IN ('memory_preserved','support_received') ORDER BY id DESC LIMIT 40`, owner, owner)
	profs, _ := w.db.Query(`SELECT name,ROUND(demand,3) AS demand FROM w_professions ORDER BY demand DESC`)
	states := map[string]int{}
	for _, r := range res {
		states[str(r["state"])]++
	}
	tick := toInt(w.db.Get("world_tick", "0"))
	return map[string]any{"tick": tick, "day": tick / int64(math.Max(1, math.Round(w.PerDay))), "tick_minutes": w.TickEvery.Minutes(),
		"locations": locs, "residents": res, "relationships": rels, "events": evs, "professions": profs, "states": states,
		"community_fund": round2(w.accountOf(communityID).balance)}
}

// PublicSummaryText is the /world reply for buyers: the public view only (no owner, no ledger).
func (w *World) PublicSummaryText() string {
	v := w.PublicView()
	st, _ := v["states"].(map[string]int)
	lines := []string{fmt.Sprintf("Huzro Digital World · day %v (tick %v)", v["day"], v["tick"]),
		fmt.Sprintf("Active %d · Limited %d · Basic %d · Dormant %d · Preserved %d", st["active"], st["limited"], st["basic"], st["dormant"], st["preserved"]), ""}
	res, _ := v["residents"].([]Row)
	for _, e := range res {
		lines = append(lines, fmt.Sprintf("%s · %s · %s", str(e["name"]), orDash(str(e["profession"])), str(e["state"])))
	}
	lines = append(lines, "", "Latest:")
	evs, _ := v["events"].([]Row)
	for i, e := range evs {
		if i >= 5 {
			break
		}
		lines = append(lines, "• "+str(e["text"]))
	}
	lines = append(lines, "", "Watch it live: https://huzro.com/world/")
	return strings.Join(lines, "\n")
}
