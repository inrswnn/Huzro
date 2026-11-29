import json,glob,statistics as st,collections
def series(cell,key,every=7):
    runs=[json.load(open(f)) for f in sorted(glob.glob(f'exp/conf/{cell}_*.json'))]
    byday=collections.defaultdict(list)
    for d in runs:
        for x in d['days']: byday[x['Day']].append(x[key])
    days=sorted(byday); out=[]
    for dd in days:
        if dd%every==0 or dd==days[-1] or dd==days[0]:
            v=byday[dd]; out.append(dict(day=dd,mean=round(st.mean(v),4),lo=round(min(v),4),hi=round(max(v),4),n=len(v)))
    return out
if __name__=='__main__':
    import sys
    print(json.dumps(series(sys.argv[1],sys.argv[2]))[:600])
