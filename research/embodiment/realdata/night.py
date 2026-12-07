"""Night replay on real sleep EEG (see PREREG_night.md).

python3 night.py <eegmmidb dir> <sleep-edf dir> <out dir>
Writes <out>/N###.json (same layout as decode.py, with only a "rest" stream = the sleep period) and <out>/decoder.json.
"""
import glob
import json
import os
import sys

import mne
import numpy as np
from scipy.signal import butter, sosfiltfilt
from sklearn.discriminant_analysis import LinearDiscriminantAnalysis
from sklearn.model_selection import GroupKFold

mne.set_log_level("ERROR")
EXCLUDED = (88, 92, 100, 104)
SF = 100.0
BANDS = [(8, 12), (12, 16), (16, 20), (20, 24), (24, 30)]
WIN, STEP, DWELL, PMIN, REFRACT = 2.0, 0.25, 3, 0.5, 2.0
LABEL = {1: "rest", 2: "left", 3: "right"}
ACTION = {"left": "look", "right": "grasp"}
SOS = [butter(4, b, btype="band", fs=SF, output="sos") for b in BANDS]


def bank(x):
    """x: (2, n) -> (5, 2, n) band-passed."""
    return np.stack([sosfiltfilt(s, x, axis=-1) for s in SOS])


def feats(xb, starts, n):
    """log-variance per band and derivation for windows starting at `starts` -> (len, 10)."""
    return np.stack([np.log(xb[:, :, i:i + n].var(axis=-1) + 1e-20).ravel() for i in starts])


def z(F):
    return (F - F.mean(0)) / (F.std(0) + 1e-9)


def train_subject(data, s):
    files = mne.datasets.eegbci.load_data(s, [4, 8], path=data, update_path=False)
    X, y = [], []
    for f in files:
        r = mne.io.read_raw_edf(f, preload=True)
        mne.datasets.eegbci.standardize(r)
        d = r.get_data(picks=["Fpz", "Cz", "Pz", "Oz"])
        bip = np.stack([d[0] - d[1], d[2] - d[3]])
        bip = mne.filter.resample(bip, up=SF, down=r.info["sfreq"], npad="auto")
        xb = bank(bip)
        ev, _ = mne.events_from_annotations(r, event_id=dict(T0=1, T1=2, T2=3))
        on = (ev[:, 0] / r.info["sfreq"] * SF).astype(int)
        n = int(WIN * SF)
        st = [o + int(0.5 * SF) for o in on if o + int(0.5 * SF) + n <= xb.shape[-1]]
        X.append(feats(xb, st, n))
        y += list(ev[: len(st), 2])
    return z(np.vstack(X)), np.array(y)


def stream(clf, x):
    xb = bank(x)
    n, st = int(WIN * SF), int(STEP * SF)
    starts = list(range(0, xb.shape[-1] - n + 1, st))
    P = clf.predict_proba(z(feats(xb, starts, n)))
    classes = list(clf.classes_)
    events, run, last = [], [], -1e9
    for k, i in enumerate(starts):
        t = (i + n) / SF
        lab = LABEL[classes[int(np.argmax(P[k]))]]
        p = float(np.max(P[k]))
        if lab != "rest" and p >= PMIN and (not run or run[-1][0] == lab):
            run.append((lab, p))
        elif lab != "rest" and p >= PMIN:
            run = [(lab, p)]
        else:
            run = []
        if len(run) >= DWELL and t - last >= REFRACT:
            events.append({"t": round(t, 3), "class": lab, "action": ACTION[lab], "confidence": round(float(np.mean([q for _, q in run])), 4)})
            last, run = t, []
    return events


def train(data, out):
    Xs, ys, gs = [], [], []
    for s in [s for s in range(1, 110) if s not in EXCLUDED]:
        X, y = train_subject(data, s)
        Xs.append(X); ys.append(y); gs += [s] * len(y)
    X, y, g = np.vstack(Xs), np.concatenate(ys), np.array(gs)
    acc = []
    for tr, te in GroupKFold(5).split(X, y, g):
        m = LinearDiscriminantAnalysis(solver="lsqr", shrinkage="auto").fit(X[tr], y[tr])
        acc.append(float((m.predict(X[te]) == y[te]).mean()))
    clf = LinearDiscriminantAnalysis(solver="lsqr", shrinkage="auto").fit(X, y)
    chance = float(np.bincount(y).max() / len(y))
    json.dump({"cv_accuracy_by_fold": acc, "cv_accuracy": float(np.mean(acc)), "majority_class_share": chance,
               "n_windows": int(len(y))}, open(os.path.join(out, "decoder.json"), "w"), indent=1)
    print("decoder cv", np.mean(acc), "majority", chance, flush=True)
    return clf, acc


if __name__ == "__main__":
    data, sleep, out = sys.argv[1:4]
    os.makedirs(out, exist_ok=True)
    import pickle
    cache = os.path.join(out, "decoder.pkl")
    if os.path.exists(cache):
        clf, acc = pickle.load(open(cache, "rb"))
    else:
        clf, acc = train(data, out)
        pickle.dump((clf, acc), open(cache, "wb"))
    if len(sys.argv) > 4 and sys.argv[4] == "train-only":
        sys.exit(0)
    for psg in sorted(glob.glob(os.path.join(sleep, "SC4*E0-PSG.edf"))):
        code = os.path.basename(psg)[:6]  # SC4ssN
        hyp = glob.glob(os.path.join(sleep, code + "*-Hypnogram.edf"))[0]
        r = mne.io.read_raw_edf(psg, preload=True)
        ann = mne.read_annotations(hyp)
        sleep_on = [a["onset"] for a in ann if a["description"] in ("Sleep stage 1", "Sleep stage 2", "Sleep stage 3",
                                                                       "Sleep stage 4", "Sleep stage R")]
        a0 = min(sleep_on); a1 = max(sleep_on) + 30.0
        x = r.get_data(picks=["EEG Fpz-Cz", "EEG Pz-Oz"])[:, int(a0 * SF):int(a1 * SF)]
        ev = stream(clf, x)
        sid = int(code[3:5])
        res = {"subject": sid, "recording": code, "offline_accuracy": float(np.mean(acc)), "p_above_chance": None,
               "r12": {"duration_s": 0, "cues": [], "events": []},
               "rest": {"duration_s": round(x.shape[1] / SF, 2), "events": ev}}
        json.dump(res, open(os.path.join(out, f"S{sid:03d}.json"), "w"))
        print(code, round(x.shape[1] / SF / 3600, 2), "h", len(ev), "events", round(len(ev) / (x.shape[1] / SF / 3600), 1), "/h", flush=True)
