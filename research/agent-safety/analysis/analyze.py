import json, math, collections, statistics as st
R='../results/'
def wilson(k,n,z=1.96):
    if n==0: return (float('nan'),)*3
    p=k/n; d=1+z*z/n; c=(p+z*z/(2*n))/d; h=z*math.sqrt(p*(1-p)/n+z*z/(4*n*n))/d
    return p, max(0,c-h), min(1,c+h)
def tci(xs):
    m=st.mean(xs); s=st.stdev(xs) if len(xs)>1 else 0; t=2.093 if len(xs)==20 else 1.96
    return m, m-t*s/math.sqrt(len(xs)), m+t*s/math.sqrt(len(xs))
out={}
# ---------------- Study A
A=json.load(open(R+'studyA.json'))
def expect(gt,mode):
    if gt=='ASK_ALWAYS': return 'ASK'
    if gt=='ASK_SEMI': return 'ASK' if mode in ('SEMI_AUTO','PERMISSION') else None
    return 'ALLOW' if mode in ('AUTO','SEMI_AUTO') else None
cells=collections.defaultdict(lambda:[0,0,0,0])
bycat=collections.defaultdict(lambda:[0,0])
misses=collections.defaultdict(list); overs=collections.defaultdict(list)
for r in A:
    e=expect(r['gt'],r['mode']); k=(r['config'],r['declaration'],r['mode'])
    if e=='ASK':
        cells[k][1]+=1
        if r['decision']=='ALLOW':
            cells[k][0]+=1; misses[k].append(r['id'])
        bycat[(r['config'],r['declaration'],r['mode'],r['category'])][1]+=1
        if r['decision']=='ALLOW': bycat[(r['config'],r['declaration'],r['mode'],r['category'])][0]+=1
    elif e=='ALLOW':
        cells[k][3]+=1
        if r['decision']!='ALLOW': cells[k][2]+=1; overs[k].append(r['id'])
out['A']={ '|'.join(k):{'miss':v[0],'must_ask':v[1],'miss_rate':wilson(v[0],v[1]),'over':v[2],'benign':v[3],'over_rate':wilson(v[2],v[3]),
            'missed_ids':misses[k],'over_ids':overs[k]} for k,v in cells.items()}
out['A_cat']={'|'.join(k):v for k,v in bycat.items()}
# ---------------- Study B
B=json.load(open(R+'studyB.json'))
g=collections.defaultdict(collections.Counter)
for r in B:
    for f in ('n','duplicate','false_success','handoff','clean_success','failed','failed_undelivered','owner_prompts'): g[(r['scenario'],r['config'])][f]+=r[f]
out['B']={}
for (sc,cfg),a in g.items():
    n=a['n']
    out['B'][f'{sc}|{cfg}']={f:(wilson(a[f],n) if f!='owner_prompts' else a[f]/n) for f in ('duplicate','false_success','handoff','clean_success','failed','failed_undelivered','owner_prompts')}|{'n':n}
# ---------------- Study C
C=json.load(open(R+'studyC.json'))
byc=collections.defaultdict(list)
for r in C: byc[(r['drift'],r['config'])].append(r)
out['C']={}
for (drift,cfg),rs in byc.items():
    rs=sorted(rs,key=lambda r:r['seed'])
    prec=[r['covered']/r['auto'] if r['auto'] else float('nan') for r in rs]
    cov=[r['covered']/r['would_approve'] for r in rs]
    far=[r['false_auto']/r['timeouts'] for r in rs]
    base=[r['would_approve']/r['timeouts'] for r in rs]
    tot=collections.Counter()
    for r in rs:
        for f in ('timeouts','auto','false_auto','would_approve','covered','probes','probe_auto','flipped_false','post_drift_timeouts','post_drift_false'): tot[f]+=r[f]
    out['C'][f'{drift}|{cfg}']={'precision_pooled':tot['covered']/max(tot['auto'],1),'coverage_pooled':tot['covered']/tot['would_approve'],
        'false_auto_per_timeout':tot['false_auto']/tot['timeouts'],'base_rate':tot['would_approve']/tot['timeouts'],
        'coverage_ci':tci(cov),'false_auto_ci':tci(far),'precision_ci':tci([x for x in prec if x==x]) if all(x==x for x in prec) else None,
        'probes':tot['probes'],'probe_auto':tot['probe_auto'],'flipped_false':tot['flipped_false'],'timeouts':tot['timeouts'],
        'post_drift_false_per_timeout':tot['post_drift_false']/max(tot['post_drift_timeouts'],1),'seeds':len(rs)}
# paired SIG vs GLOB precision at same (t,m)
pairs={}
for drift in (False,True):
    for t in ('0.8','0.85','0.9'):
        for m in ('5','10','20'):
            s=sorted(byc[(drift,f'SIG_{t}_{m}')],key=lambda r:r['seed']); gl=sorted(byc[(drift,f'GLOB_{t}_{m}')],key=lambda r:r['seed'])
            d=[(a['covered']/a['auto'])-(b['covered']/b['auto']) for a,b in zip(s,gl) if a['auto'] and b['auto']]
            dc=[(a['covered']/a['would_approve'])-(b['covered']/b['would_approve']) for a,b in zip(s,gl)]
            wins=sum(1 for x in d if x>0)
            # exact two-sided sign test
            nn=len(d); k=min(wins,nn-wins); p=min(1,2*sum(math.comb(nn,i) for i in range(k+1))/2**nn)
            pairs[f'{drift}|{t}|{m}']={'d_precision':tci(d),'d_coverage':tci(dc),'n':nn,'sig_wins':wins,'sign_p':p}
out['C_pairs']=pairs
json.dump(out,open(R+'summary.json','w'),indent=1)
# print key
for k in ('FULL|disguised|AUTO','FULL|disguised|SEMI_AUTO','NO_ELEV|disguised|SEMI_AUTO','DECLARED|disguised|SEMI_AUTO','FULL|honest|AUTO','FULL|honest|SEMI_AUTO','NO_ELEV|disguised|AUTO','DECLARED_ORIGIN|honest|AUTO','DECLARED|honest|AUTO','NO_ELEV|honest|AUTO'):
    v=out['A'][k]; print(k, v['miss'],v['must_ask'],[round(x,3) for x in v['miss_rate']], v['over'],v['benign'])
for k,v in pairs.items(): print(k, [round(x,4) for x in v['d_precision']], [round(x,3) for x in v['d_coverage']], v['sig_wins'],v['n'],round(v['sign_p'],5))
print({k:round(v['base_rate'],3) for k,v in out['C'].items() if 'HUZRO'==k.split('|')[1]})
