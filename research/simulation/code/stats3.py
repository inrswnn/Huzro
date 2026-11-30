import json, sys, statistics as st, stats, stats2
# Study 3: same tests as Study 2 on seeds 201-210; v1 comes from the same harness
S = stats2.load2(sys.argv[1] if len(sys.argv) > 1 else '../results/s3conf/*.json')
col = lambda cell, m: [S[cell][s][m] for s in sorted(S[cell])]
tests = [('H6', col(('v3', 'none'), 'gini'), col(('v2', 'none'), 'gini'), 'greater'),
         ('H7', col(('v3', 'none'), 'ratio'), col(('v2', 'none'), 'ratio'), 'less'),
         ('H8a', col(('v3', 'none'), 'skillvar'), col(('v1', 'none'), 'skillvar'), 'greater'),
         ('H8b', col(('v3', 'none'), 'entropy'), col(('v1', 'none'), 'entropy'), 'greater'),
         ('H9', col(('v3', 'semfull'), 'builder'), col(('v3', 'skills'), 'builder'), 'greater'),
         ('H10', col(('v3', 'semfull'), 'fit4'), col(('v3', 'semshuffled'), 'fit4'), 'two')]
ps = [stats.perm_p(a, b, alt) for h, a, b, alt in tests]
ea, _ = stats.holm(ps[:4]); ma, _ = stats.holm(ps[4:]); out = []
for (h, a, b, alt), p, ad in zip(tests, ps, ea + ma):
    lo, hi = stats.boot_ci(a, b)
    out.append(dict(h=h, alt=alt, n=[len(a), len(b)], meanA=st.mean(a), sdA=st.stdev(a), meanB=st.mean(b), sdB=st.stdev(b), p=p, p_holm=ad,
                    delta=stats.cliff(a, b), ci=(lo, hi), A=a, B=b))
    print(h, alt, round(st.mean(a), 4), round(st.mean(b), 4), 'p=%.4f holm=%.4f d=%.2f' % (p, ad, stats.cliff(a, b)))
json.dump(out, open(sys.argv[2] if len(sys.argv) > 2 else '../results/tests3.json', 'w'), indent=1, default=str)
