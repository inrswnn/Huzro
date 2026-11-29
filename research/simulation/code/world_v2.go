package main

// World engine v2: changes grounded in the November 2026 evidence review.
//   1. Aptitude ceilings tied to identity, diminishing returns, skill decay without practice (rest, never erasure: floor at 50% of peak).
//   2. Relationships: gain scaled by similarity, a daily social budget, decay that grows with time since last contact,
//      and occasional disagreements that weaken ties.
//   3. Profession choice: one review per day at each resident's own time, logit (softmax) choice with heterogeneous
//      sensitivity and a switching cost, instead of a shared deterministic threshold.
//   4. Memory-conditioned decisions: the top memories by recency x importance x relevance add utility to professions
//      they relate to.
//   5. Owner representations work like residents, so they have an income.
// v1 behaviour is unchanged when World.V2 is false.

import (
	"fmt"
	"hash/fnv"
	"math"
	"sort"
	"strings"
)

const v2Schema = `
CREATE TABLE IF NOT EXISTS w_caps (entity_id INTEGER, skill TEXT, cap REAL, PRIMARY KEY(entity_id, skill));
CREATE TABLE IF NOT EXISTS w_skill_use (entity_id INTEGER, skill TEXT, peak REAL, last_used REAL, PRIMARY KEY(entity_id, skill));
CREATE TABLE IF NOT EXISTS w_memtags (memory_id INTEGER, tag TEXT);
CREATE INDEX IF NOT EXISTS idx_w_memtags ON w_memtags(memory_id);
CREATE TABLE IF NOT EXISTS w_mem_retrieved (memory_id INTEGER PRIMARY KEY, at REAL);
CREATE TABLE IF NOT EXISTS w_social (entity_id INTEGER, day INTEGER, n INTEGER, PRIMARY KEY(entity_id, day));
`

// v2 parameters (proposals from the review; calibrated in the experiments)
var (
	v2MeetsPerDay   = 4     // social budget: meetings a resident can take part in per world day
	v2TieGain       = 0.08  // per-meeting tie gain before similarity and (1 - tie)
	v2SwitchCost    = 1.0   // utility cost of starting to learn a new profession (log units)
	v2MemWeight     = 0.6   // utility per unit of (importance x relevance) of retrieved memories
	v2MemTopK       = 5     // memories retrieved per decision
	v2IdleDays      = 14.0  // days without practice before a skill starts to rest
	v2DecayPerDay   = 0.002 // share of the level lost per idle day
	v2DisagreeProb  = 0.05  // chance a meeting between residents with no shared values weakens the tie
	v2ReviewWeekday = 1.0   // reviews per world day
)

// SetV2Param lets the sensitivity analysis scale one parameter (name=tiegain|switchcost|memweight|meets).
func SetV2Param(name string, factor float64) {
	switch name {
	case "tiegain":
		v2TieGain *= factor
	case "switchcost":
		v2SwitchCost *= factor
	case "memweight":
		v2MemWeight *= factor
	case "meets":
		v2MeetsPerDay = int(math.Round(float64(v2MeetsPerDay) * factor))
	}
}

func hash01(parts ...string) float64 {
	h := fnv.New64a()
	h.Write([]byte(strings.Join(parts, "|")))
	return float64(h.Sum64()%100000) / 99999
}

// InitV2 prepares the v2 tables and derives each resident's aptitude ceilings from its identity at the moment of the
// switch: skills it already has get room to grow above their level; others get a ceiling between 0.3 and 0.6.
func (w *World) InitV2() {
	w.V2 = true
	for _, stmt := range strings.Split(v2Schema, ";") {
		if s := strings.TrimSpace(stmt); s != "" {
			_, _ = w.db.Exec(s)
		}
	}
	for _, e := range w.entities() {
		sk := w.skills(e.id)
		for _, s := range skillPool {
			cp := 0.3 + 0.3*hash01(fmt.Sprint(e.id), s, "cap")
			if lv, ok := sk[s]; ok && lv > 0 {
				cp = math.Max(cp, math.Min(1.0, lv+0.15))
			}
			_, _ = w.db.Exec(`INSERT OR REPLACE INTO w_caps(entity_id,skill,cap) VALUES(?,?,?)`, e.id, s, cp)
			if lv, ok := sk[s]; ok {
				_, _ = w.db.Exec(`INSERT OR REPLACE INTO w_skill_use(entity_id,skill,peak,last_used) VALUES(?,?,?,?)`, e.id, s, lv, w.clock())
			}
		}
	}
}

func (w *World) capOf(id int64, skill string) float64 {
	if r := w.db.One(`SELECT cap FROM w_caps WHERE entity_id=? AND skill=?`, id, skill); r != nil {
		return toF(r["cap"])
	}
	return 0.5
}

// raiseSkillV2: diminishing returns toward the resident's own ceiling.
func (w *World) raiseSkillV2(id int64, skill string, by float64) {
	cp := w.capOf(id, skill)
	cur := w.skills(id)[skill]
	nv := cur
	if cur < cp {
		nv = cur + by*(cp-cur)/math.Max(cp, 0.05)
		if nv > cp {
			nv = cp
		}
	}
	_, _ = w.db.Exec(`INSERT INTO w_skills(entity_id,skill,level) VALUES(?,?,?) ON CONFLICT(entity_id,skill) DO UPDATE SET level=excluded.level`, id, skill, nv)
	_, _ = w.db.Exec(`INSERT INTO w_skill_use(entity_id,skill,peak,last_used) VALUES(?,?,?,?) ON CONFLICT(entity_id,skill) DO UPDATE SET peak=MAX(peak,excluded.peak), last_used=excluded.last_used`, id, skill, nv, w.clock())
}

// decaySkillsV2 runs once per world day: unused skills rest, never below half their peak.
func (w *World) decaySkillsV2() {
	cut := w.clock() - v2IdleDays*86400
	_, _ = w.db.Exec(`UPDATE w_skills SET level = MAX(level*(1-?), (SELECT peak*0.5 FROM w_skill_use u WHERE u.entity_id=w_skills.entity_id AND u.skill=w_skills.skill))
WHERE EXISTS (SELECT 1 FROM w_skill_use u WHERE u.entity_id=w_skills.entity_id AND u.skill=w_skills.skill AND u.last_used < ?)`, v2DecayPerDay, cut)
}

func splitSet(s string) map[string]bool {
	out := map[string]bool{}
	for _, p := range strings.Split(strings.ToLower(s), ",") {
		if p = strings.TrimSpace(p); p != "" {
			out[p] = true
		}
	}
	return out
}

func overlap(a, b map[string]bool) float64 {
	if len(a) == 0 || len(b) == 0 {
		return 0
	}
	n := 0
	for k := range a {
		if b[k] {
			n++
		}
	}
	u := len(a) + len(b) - n
	return float64(n) / float64(u)
}

type idTraits struct{ vals, traits map[string]bool }

func (w *World) identityOf(id int64) idTraits {
	r := w.db.One(`SELECT vals,traits FROM w_entities WHERE id=?`, id)
	if r == nil {
		return idTraits{}
	}
	return idTraits{splitSet(str(r["vals"])), splitSet(str(r["traits"]))}
}

// similarity in [0,1]: shared values count most, then traits, then sharing a profession.
func (w *World) similarity(e, o *ent) (float64, float64) {
	a, b := w.identityOf(e.id), w.identityOf(o.id)
	vo := overlap(a.vals, b.vals)
	sim := 0.5*vo + 0.25*overlap(a.traits, b.traits)
	if e.prof != "" && e.prof == o.prof {
		sim += 0.25
	}
	return sim, vo
}

func (w *World) dayIndex() int64 { return int64(w.clock() / 86400) }

// socialOK: both residents still have room in today's social budget.
func (w *World) socialOK(a, b int64) bool {
	d := w.dayIndex()
	for _, id := range []int64{a, b} {
		if r := w.db.One(`SELECT n FROM w_social WHERE entity_id=? AND day=?`, id, d); r != nil && toInt(r["n"]) >= int64(v2MeetsPerDay) {
			return false
		}
	}
	for _, id := range []int64{a, b} {
		_, _ = w.db.Exec(`INSERT INTO w_social(entity_id,day,n) VALUES(?,?,1) ON CONFLICT(entity_id,day) DO UPDATE SET n=n+1`, id, d)
	}
	return true
}

// tieDeltaV2: gain scaled by similarity and room left; occasional disagreement when no values are shared.
func (w *World) tieDeltaV2(e, o *ent, strength float64) (float64, bool) {
	if w.V3 {
		return w.tieDeltaV3(e, o, strength)
	}
	sim, vo := w.similarity(e, o)
	if vo == 0 && sim == 0 && w.rng.Float64() < v2DisagreeProb {
		return -0.03 * strength, true
	}
	q := 0.5 + w.rng.Float64() // interaction quality
	return v2TieGain * (0.4 + 0.6*sim) * q * (1 - strength), false
}

// relationshipDecayV2 runs once per world day: the longer since two residents met, the faster the tie fades.
func (w *World) relationshipDecayV2() {
	now := w.clock()
	_, _ = w.db.Exec(`UPDATE w_relationships SET strength = strength * (1 - MIN(0.05, 0.005 + 0.003*((? - last_at)/86400.0)))`, now)
}

// memory retrieval: score = recency + importance + relevance (each in [0,1]), top-k; relevance from tags.
type memHit struct {
	id         int64
	importance float64
	tags       map[string]bool
}

func (w *World) memoriesWithTags(entityID int64) []memHit {
	rows, _ := w.db.Query(`SELECT m.id, m.importance, GROUP_CONCAT(t.tag) AS tags FROM w_memories m JOIN w_memtags t ON t.memory_id=m.id WHERE m.entity_id=? GROUP BY m.id`, entityID)
	out := make([]memHit, 0, len(rows))
	for _, r := range rows {
		out = append(out, memHit{toInt(r["id"]), toF(r["importance"]), splitSet(str(r["tags"]))})
	}
	return out
}

func profTags(p *prof) map[string]bool {
	t := map[string]bool{strings.ToLower(p.name): true}
	for _, s := range p.skills {
		t[s] = true
	}
	return t
}

// memoryBonus returns, per profession, the utility added by the resident's most relevant memories.
func (w *World) memoryBonus(e *ent, profs map[string]*prof) map[string]float64 {
	hits := w.memoriesWithTags(e.id)
	bonus := map[string]float64{}
	if len(hits) == 0 {
		return bonus
	}
	now := w.clock()
	for _, n := range sortedKeys(profs) {
		pt := profTags(profs[n])
		type sc struct {
			id  int64
			s   float64
			rel float64
			imp float64
		}
		var scored []sc
		for _, h := range hits {
			rel := overlap(pt, h.tags)
			if rel == 0 {
				continue
			}
			last := now
			if r := w.db.One(`SELECT at FROM w_mem_retrieved WHERE memory_id=?`, h.id); r != nil {
				last = toF(r["at"])
			}
			rec := math.Exp(-(now - last) / (30 * 86400))
			scored = append(scored, sc{h.id, rec + h.importance + rel, rel, h.importance})
		}
		sort.Slice(scored, func(i, j int) bool { return scored[i].s > scored[j].s || (scored[i].s == scored[j].s && scored[i].id < scored[j].id) })
		for k, s := range scored {
			if k >= v2MemTopK {
				break
			}
			bonus[n] += v2MemWeight * s.imp * s.rel
			_, _ = w.db.Exec(`INSERT INTO w_mem_retrieved(memory_id,at) VALUES(?,?) ON CONFLICT(memory_id) DO UPDATE SET at=excluded.at`, s.id, now)
		}
	}
	return bonus
}

// reviewDue: each resident reviews its work once per day, at its own tick of the day.
func (w *World) reviewDue(e *ent, tick int64) bool {
	per := int64(w.PerDay)
	slot := int64(hash01(fmt.Sprint(e.id), "review") * float64(7*per-1))
	return tick%(7*per) == slot // once a week, at the resident's own moment
}

// adaptV2: logit choice among professions (staying included), with heterogeneous sensitivity and a switching cost.
func (w *World) adaptV2(e *ent, profs map[string]*prof, practitioners map[string]int, tick int64) int {
	sk := w.skills(e.id)
	if e.learning != "" {
		tp := profs[e.learning]
		if tp != nil && avgSkill(sk, tp.skills) >= 0.5 {
			old := e.prof
			_, _ = w.db.Exec(`UPDATE w_entities SET profession=?, learning='', updated_at=? WHERE id=?`, e.learning, w.clock(), e.id)
			w.eventLocked("profession_changed", e.id, 0, e.loc, fmt.Sprintf("%s adapted: from %s to %s. A profession may disappear; identity can adapt.", e.name, orDash(old), e.learning))
			w.addMemoryLocked(e.id, "I became "+withArticle(e.learning)+" after demand for "+orDash(old)+"s fell.", 0.9)
			if old != "" {
				practitioners[old]--
			}
			practitioners[e.learning]++
			e.prof, e.learning = e.learning, ""
			w.db.Put(fmt.Sprintf("w_adapted_%d", e.id), fmt.Sprint(w.clock()))
			return 1
		}
		// give up learning if it cannot be reached (aptitude ceiling)
		if tp != nil && w.reviewDue(e, tick) && w.unreachable(e.id, tp) {
			_, _ = w.db.Exec(`UPDATE w_entities SET learning='' WHERE id=?`, e.id)
			e.learning = ""
		}
		return 0
	}
	if !w.reviewDue(e, tick) {
		return 0
	}
	if e.prof != "" && w.clock()-toFStr(w.db.Get(fmt.Sprintf("w_adapted_%d", e.id), "0")) < 7*86400 {
		return 0
	}
	eff := func(n string, joining bool) float64 {
		c := practitioners[n]
		if joining {
			c++
		}
		return profs[n].demand / math.Sqrt(float64(max(1, c)))
	}
	beta := 2 + 4*hash01(fmt.Sprint(e.id), "beta")
	var mb map[string]float64
	if w.V3 {
		mb = w.memoryTildeV3(e, profs)
	} else {
		mb = w.memoryBonus(e, profs)
	}
	names := sortedKeys(profs)
	util := make([]float64, len(names))
	maxU := math.Inf(-1)
	for i, n := range names {
		p := profs[n]
		if n != e.prof && w.unreachable(e.id, p) {
			util[i] = math.Inf(-1)
			continue
		}
		var u float64
		if w.V3 { // v3: same skill multiplier as pay, memory inside the beta-scaled bracket
			u = beta * (math.Log(math.Max(1e-6, eff(n, n != e.prof)*(0.5+avgSkill(sk, p.skills)))) + v3Gamma*mb[n])
		} else {
			u = beta*math.Log(math.Max(1e-6, eff(n, n != e.prof)*(0.3+avgSkill(sk, p.skills)))) + mb[n]
		}
		if n != e.prof {
			u -= v2SwitchCost * beta
		}
		util[i] = u
		if u > maxU {
			maxU = u
		}
	}
	sum := 0.0
	for i := range util {
		if !math.IsInf(util[i], -1) {
			util[i] = math.Exp(util[i] - maxU)
			sum += util[i]
		} else {
			util[i] = 0
		}
	}
	if sum == 0 {
		return 0
	}
	r := w.rng.Float64() * sum
	pick := names[len(names)-1]
	for i, n := range names {
		r -= util[i]
		if r <= 0 {
			pick = n
			break
		}
	}
	if pick == e.prof {
		return 0
	}
	_, _ = w.db.Exec(`UPDATE w_entities SET learning=? WHERE id=?`, pick, e.id)
	e.learning = pick
	w.eventLocked("skill_learning", e.id, 0, e.loc, fmt.Sprintf("%s weighed the Market and started learning to be %s.", e.name, withArticle(pick)))
	return 1
}

// unreachable: the resident's ceilings cannot bring its average in that profession to 0.5.
func (w *World) unreachable(id int64, p *prof) bool {
	s := 0.0
	for _, k := range p.skills {
		s += w.capOf(id, k)
	}
	return s/float64(len(p.skills)) < 0.5
}

// TagMemory attaches tags (skills or profession names) to a memory so decisions can retrieve it.
func (w *World) TagMemory(memoryID int64, tags ...string) {
	for _, t := range tags {
		_, _ = w.db.Exec(`INSERT INTO w_memtags(memory_id,tag) VALUES(?,?)`, memoryID, strings.ToLower(t))
	}
}
