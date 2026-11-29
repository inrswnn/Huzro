import json,glob,statistics as st,collections,stats
def m2(d):
    days=d['days']; last=days[-1]
    four={'Bima':{'Builder','Trader'},'Elan':{'Trader'},'Galang':{'Engineer','Builder'},'Iko':{'Designer'}}
    fit4=[(x['Profs'][n] in js) for x in days for n,js in four.items()]
    builder=[(x['Profs'][n]=='Builder') for x in days for n in four]
    res=list(last['Funds'].values())
    return dict(gini=last['TieGini'],friends=last['FriendPct'],meantie=last['MeanTie'],skillvar=last['SkillVar'],skillmean=last['SkillMean'],
        entropy=st.mean(x['ProfEntr'] for x in days),owner=last['OwnerFunds'],res_mean=st.mean(res),ratio=last['OwnerFunds']/st.mean(res),
        fit4=sum(fit4)/len(fit4),builder=sum(builder)/len(builder),switches=len(d['changes'] or []),meetings=d['meetings'],
        crowd=sum(1 for x in days if max(collections.Counter(x['Profs'].values()).values())>=3),memcheck=d['memcheck'],
        fund_end=last['Fund'],owner_state=last['OwnerState'])
def load2(pat='exp/s2conf/*.json'):
    out=collections.defaultdict(dict)
    for f in sorted(glob.glob(pat)):
        d=json.load(open(f)); out[(d['engine'],d['mem'])][d['seed']]=m2(d)
    return out
if __name__=='__main__':
    S=load2(); C=stats.load('exp/conf/*.json')
    for k in sorted(S): print(k,sorted(S[k]))
    col=lambda cell,m:[S[cell][s][m] for s in sorted(S[cell])]
    v1=lambda m:[C[('v1','none')][s][m] for s in sorted(C[('v1','none')])]
    tests=[('H6',col(('v3','none'),'gini'),col(('v2','none'),'gini'),'greater','engine'),
           ('H7',col(('v3','none'),'ratio'),col(('v2','none'),'ratio'),'less','engine'),
           ('H8a',col(('v3','none'),'skillvar'),v1('skillvar'),'greater','engine'),
           ('H8b',col(('v3','none'),'entropy'),v1('entropy'),'greater','engine'),
           ('H9',col(('v3','semfull'),'builder'),col(('v3','skills'),'builder'),'greater','memory'),
           ('H10',col(('v3','semfull'),'fit4'),col(('v3','semshuffled'),'fit4'),'two','memory')]
    ps=[stats.perm_p(a,b,alt) for h,a,b,alt,f in tests]
    ea,_=stats.holm(ps[:4]); ma,_=stats.holm(ps[4:]); adj=ea+ma; out=[]
    for (h,a,b,alt,f),p,ad in zip(tests,ps,adj):
        lo,hi=stats.boot_ci(a,b); r=dict(h=h,alt=alt,meanA=st.mean(a),sdA=st.stdev(a),meanB=st.mean(b),sdB=st.stdev(b),p=p,p_holm=ad,delta=stats.cliff(a,b),ci=(lo,hi),A=a,B=b)
        out.append(r); print({k:(round(v,4) if isinstance(v,float) else v) for k,v in r.items() if k not in('A','B')})
    json.dump(out,open('exp/tests2.json','w'),indent=1,default=str)
    for k in sorted(S):
        print(k,{m:round(st.mean(col(k,m)),4) for m in ['gini','friends','meantie','skillvar','skillmean','entropy','owner','res_mean','ratio','fit4','builder','switches','crowd','meetings','fund_end']}, [S[k][s]['owner_state'] for s in sorted(S[k])])
