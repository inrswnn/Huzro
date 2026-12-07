"""Per-subject CSP+LDA decoder on PhysioNet EEGMMIDB and its asynchronous event stream (see PREREG.md).

python3 decode.py <data dir> <out dir> [subject ...]      (DECODER=riemann for the robustness check)
Writes <out dir>/S###.json: offline accuracy, cue intervals and command events for R12 and for R01+R02.
"""
import json
import os
import sys
from multiprocessing import Pool

import mne
import numpy as np
from mne.decoding import CSP
from scipy.stats import binomtest
from sklearn.discriminant_analysis import LinearDiscriminantAnalysis
from sklearn.linear_model import LogisticRegression
from sklearn.pipeline import make_pipeline

mne.set_log_level("ERROR")
EXCLUDED = (88, 92, 100, 104)
WIN, STEP = 2.0, 0.25          # sliding window (s)
DWELL, PMIN, REFRACT = 3, 0.5, 2.0
LABEL = {1: "rest", 2: "left", 3: "right"}
ACTION = {"left": "look", "right": "grasp"}


def raw_of(data, s, runs):
    files = mne.datasets.eegbci.load_data(s, runs, path=data, update_path=False)
    raws = [mne.io.read_raw_edf(f, preload=True) for f in files]
    for r in raws:
        mne.datasets.eegbci.standardize(r)
        r.filter(8.0, 30.0, fir_design="firwin", skip_by_annotation="edge")
    return raws


def epochs_of(raws):
    raw = mne.concatenate_raws([r.copy() for r in raws]) if len(raws) > 1 else raws[0]
    ev, _ = mne.events_from_annotations(raw, event_id=dict(T0=1, T1=2, T2=3))
    ep = mne.Epochs(raw, ev, event_id=dict(rest=1, left=2, right=3), tmin=0.5, tmax=2.5, baseline=None, preload=True)
    return ep.get_data(copy=False), ep.events[:, 2]


def stream(clf, raw):
    """Asynchronous decoding: class probabilities for each sliding window, then dwell-based command events."""
    x = raw.get_data()
    sf = raw.info["sfreq"]
    n, st = int(WIN * sf), int(STEP * sf)
    starts = list(range(0, x.shape[1] - n + 1, st))
    if not starts:
        return [], x.shape[1] / sf
    X = np.stack([x[:, i:i + n] for i in starts])
    P = clf.predict_proba(X)
    classes = list(clf.classes_)
    events, run, last = [], [], -1e9
    for k, i in enumerate(starts):
        t = (i + n) / sf  # decision time = end of window
        c = classes[int(np.argmax(P[k]))]
        p = float(np.max(P[k]))
        lab = LABEL[c]
        if lab != "rest" and p >= PMIN and (not run or run[-1][0] == lab):
            run.append((lab, p))
        elif lab != "rest" and p >= PMIN:
            run = [(lab, p)]
        else:
            run = []
        if len(run) >= DWELL and t - last >= REFRACT:
            events.append({"t": round(t, 3), "class": lab, "action": ACTION[lab], "confidence": round(float(np.mean([q for _, q in run])), 4)})
            last, run = t, []
    return events, x.shape[1] / sf


def cues(raw):
    out = []
    for a in raw.annotations:
        if a["description"] in ("T1", "T2"):
            out.append({"onset": round(float(a["onset"]), 3), "end": round(float(a["onset"] + a["duration"]), 3),
                        "class": "left" if a["description"] == "T1" else "right", "action": ACTION["left" if a["description"] == "T1" else "right"]})
    return out


DECODER = os.environ.get("DECODER", "csp")


def make_clf():
    """csp: the preregistered decoder. riemann: robustness check (PREREG_robustness.md)."""
    if DECODER == "riemann":
        from pyriemann.estimation import Covariances
        from pyriemann.tangentspace import TangentSpace
        return make_pipeline(Covariances(estimator="oas"), TangentSpace(metric="riemann"),
                             LogisticRegression(C=1.0, max_iter=2000))
    return make_pipeline(CSP(n_components=6, reg="ledoit_wolf", log=True), LinearDiscriminantAnalysis())


def one(args):
    data, out, s = args
    try:
        train = raw_of(data, s, [4, 8])
        Xtr, ytr = epochs_of(train)
        clf = make_clf()
        clf.fit(Xtr, ytr)
        (r12,) = raw_of(data, s, [12])
        Xte, yte = epochs_of([r12])
        pred = clf.predict(Xte)
        k = int((pred == yte).sum())
        ev12, d12 = stream(clf, r12)
        rest_ev, rest_d = [], 0.0
        for rr in raw_of(data, s, [1, 2]):
            ev, d = stream(clf, rr)
            rest_ev += [{**e, "t": round(e["t"] + rest_d, 3)} for e in ev]
            rest_d += d + 10.0  # 10-s gap between the two baselines, so no event spans them
        res = {"subject": s, "offline_accuracy": k / len(yte), "n_test_epochs": int(len(yte)),
               "p_above_chance": binomtest(k, len(yte), 1 / 3, alternative="greater").pvalue,
               "r12": {"duration_s": round(d12, 2), "cues": cues(r12), "events": ev12},
               "rest": {"duration_s": round(rest_d - 10.0, 2), "events": rest_ev}}
        json.dump(res, open(os.path.join(out, f"S{s:03d}.json"), "w"))
        return s, res["offline_accuracy"], len(ev12), len(rest_ev)
    except Exception as e:  # recorded, never silently dropped
        json.dump({"subject": s, "error": repr(e)}, open(os.path.join(out, f"S{s:03d}.json"), "w"))
        return s, None, repr(e), None


if __name__ == "__main__":
    data, out = sys.argv[1], sys.argv[2]
    os.makedirs(out, exist_ok=True)
    subs = [int(a) for a in sys.argv[3:]] or [s for s in range(1, 110) if s not in EXCLUDED]
    with Pool(2) as p:
        for r in p.imap(one, [(data, out, s) for s in subs]):
            print(*r, flush=True)
