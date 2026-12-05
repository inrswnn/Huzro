"""Part 1 with an API model, items in parallel. python3 run_api.py materials.json <model> out.json"""
import json
import sys
import time
from concurrent.futures import ThreadPoolExecutor

import run
from lm import APILM

if __name__ == "__main__":
    m = json.load(open(sys.argv[1]))
    lm = APILM(sys.argv[2])
    res = {"model": sys.argv[2]}
    jobs = {"h1": ("concepts", run.h1, 40), "h3": ("nucleation", run.h3, 40), "h4": ("bluebog", run.h4, 40), "h2": ("concepts", run.h2, 20)}
    with ThreadPoolExecutor(16) as ex:
        for name, (key, f, n) in jobs.items():
            t = time.time()
            parts = ex.map(lambda item: f(lm, {**m, key: [item]}), m[key][:n])
            res[name] = [r for p in parts for r in p]
            print(name, round(time.time() - t), "s", lm.usage, flush=True)
            res["usage"] = lm.usage
            json.dump(res, open(sys.argv[3], "w"), indent=1)
