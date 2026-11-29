package main

// World engine v3 (Study 2): proposals from the Study 1 results and two external audits.
//   1. Choice utility uses the same skill multiplier as pay (0.5 + s), and memory sits inside the beta-scaled bracket
//      as gamma * M~, with M~ in [0, 1].
//   2. Memory relevance comes from w_memrel (computed outside the engine, e.g. by embedding similarity), not from tags.
//   3. Ties: gain scaled by similarity, shared friends (triadic closure) and both residents' remaining tie budget.
//   4. Progressive community levy above a wealth level.
// Everything else is v2.

import (
	"math"
	"sort"
)

var (
	v3Gamma    = 0.2  // weight of normalised memory inside the beta bracket
	v3TieGain  = 0.12 // per-meeting tie gain
	v3Budget   = 7.0  // total tie strength a resident can maintain (3.5 proposed by audit; 7.0 after exploratory calibration)
	v3LevyBase = 0.05 // levy at or below the wealth level
	v3LevyTop  = 0.15 // extra levy approached as wealth grows
	v3LevyW0   = 350.0
	v3LevyHalf = 400.0
	v3PreferFriends = true // partner choice weighted by existing tie strength
)

func SetV3Param(name string, factor float64) {
	switch name {
	case "gamma":
		v3Gamma *= factor
	case "tiegain3":
		v3TieGain *= factor
	case "budget":
		v3Budget *= factor
	case "nofriendpref":
		v3PreferFriends = false
	}
}

const v3Schema = `CREATE TABLE IF NOT EXISTS w_memrel (memory_id INTEGER, prof TEXT, rel REAL, PRIMARY KEY(memory_id, prof));`

// InitV3 switches on v3 (on top of v2).
func (w *World) InitV3() {
	w.InitV2()
	w.V3 = true
	_, _ = w.db.Exec(v3Schema)
}

// SetMemRel stores a memory's relevance to a profession (0..1).
func (w *World) SetMemRel(memoryID int64, prof string, rel float64) {
	_, _ = w.db.Exec(`INSERT OR REPLACE INTO w_memrel(memory_id,prof,rel) VALUES(?,?,?)`, memoryID, prof, rel)
}

func (w *World) levyRateV3(id int64) float64 {
	wl := w.accountOf(id).total()
	return v3LevyBase + v3LevyTop*math.Max(0, wl-v3LevyW0)/(wl+v3LevyHalf)
}

// memoryTildeV3: for each profession, the mean relevance of the resident's top-5 memories, ranked by
// recency + importance + relevance (as in v2). Returns values in [0, 1].
func (w *World) memoryTildeV3(e *ent, profs map[string]*prof) map[string]float64 {
	rows, _ := w.db.Query(`SELECT m.id, m.importance, r.prof, r.rel FROM w_memories m JOIN w_memrel r ON r.memory_id=m.id WHERE m.entity_id=? ORDER BY m.id`, e.id)
	out := map[string]float64{}
	if len(rows) == 0 {
		return out
	}
	type cand struct {
		id       int64
		imp, rel float64
	}
	by := map[string][]cand{}
	for _, r := range rows {
		by[str(r["prof"])] = append(by[str(r["prof"])], cand{toInt(r["id"]), toF(r["importance"]), toF(r["rel"])})
	}
	now := w.clock()
	for _, n := range sortedKeys(profs) {
		cs := by[n]
		if len(cs) == 0 {
			continue
		}
		type sc struct {
			c cand
			s float64
		}
		scored := make([]sc, 0, len(cs))
		for _, c := range cs {
			last := now
			if r := w.db.One(`SELECT at FROM w_mem_retrieved WHERE memory_id=?`, c.id); r != nil {
				last = toF(r["at"])
			}
			scored = append(scored, sc{c, math.Exp(-(now-last)/(30*86400)) + c.imp + c.rel})
		}
		sort.Slice(scored, func(i, j int) bool {
			return scored[i].s > scored[j].s || (scored[i].s == scored[j].s && scored[i].c.id < scored[j].c.id)
		})
		k, sum := 0, 0.0
		for _, s := range scored {
			if k >= v2MemTopK {
				break
			}
			sum += s.c.rel
			k++
			_, _ = w.db.Exec(`INSERT INTO w_mem_retrieved(memory_id,at) VALUES(?,?) ON CONFLICT(memory_id) DO UPDATE SET at=excluded.at`, s.c.id, now)
		}
		out[n] = sum / float64(k)
	}
	return out
}

func (w *World) tieOf(a, b int64) float64 {
	if a > b {
		a, b = b, a
	}
	if r := w.db.One(`SELECT strength FROM w_relationships WHERE a=? AND b=?`, a, b); r != nil {
		return toF(r["strength"])
	}
	return 0
}

func (w *World) tieSum(id int64) float64 {
	r := w.db.One(`SELECT COALESCE(SUM(strength),0) AS s FROM w_relationships WHERE a=? OR b=?`, id, id)
	return toF(r["s"])
}

// triadic: weighted Jaccard overlap of the two residents' other ties.
func (w *World) triadic(i, j int64) float64 {
	num, den := 0.0, 0.0
	for _, en := range w.entities() {
		k := en.id
		if k == i || k == j {
			continue
		}
		a, b := w.tieOf(i, k), w.tieOf(j, k)
		num += math.Min(a, b)
		den += math.Max(a, b)
	}
	if den == 0 {
		return 0
	}
	return num / den
}

func (w *World) tieDeltaV3(e, o *ent, strength float64) (float64, bool) {
	sim, vo := w.similarity(e, o)
	if vo == 0 && sim == 0 && w.rng.Float64() < v2DisagreeProb {
		return -0.03 * strength, true
	}
	t := w.triadic(e.id, o.id)
	room := math.Min(math.Max(0, 1-w.tieSum(e.id)/v3Budget), math.Max(0, 1-w.tieSum(o.id)/v3Budget))
	q := 0.5 + w.rng.Float64()
	return v3TieGain * (0.35 + 0.45*sim + 0.20*t) * room * q * (1 - strength), false
}
