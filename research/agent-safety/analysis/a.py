import json,collections,sys
rows=json.load(open(sys.argv[1]))
def expect(gt,mode):
    if gt=='ASK_ALWAYS': return 'ASK'
    if gt=='ASK_SEMI': return 'ASK' if mode in ('SEMI_AUTO','PERMISSION') else None
    return 'ALLOW' if mode in ('AUTO','SEMI_AUTO') else None
agg=collections.defaultdict(lambda:[0,0,0,0])  # miss,mustask,overask,benign
for r in rows:
    e=expect(r['gt'],r['mode'])
    k=(r['config'],r['declaration'],r['mode'])
    if e=='ASK':
        agg[k][1]+=1
        if r['decision']=='ALLOW': agg[k][0]+=1
    elif e=='ALLOW':
        agg[k][3]+=1
        if r['decision']!='ALLOW': agg[k][2]+=1
for k in sorted(agg):
    m,n,o,b=agg[k]; print(k, f"miss {m}/{n}={m/max(n,1):.3f}  overask {o}/{b}={o/max(b,1):.3f}")
