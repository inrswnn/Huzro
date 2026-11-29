import json,glob,itertools,random,statistics as st,collections,sys
facetJobs={'Bima':{'Builder','Trader'},'Elan':{'Trader'},'Galang':{'Engineer','Builder'},'Aru':{'Archivist','Teacher'},'Iko':{'Designer'},'Hana':{'Storyteller'}}
def metrics(d):
    days=d['days']; last=days[-1]
    crowd=sum(1 for x in days if max(collections.Counter(x['Profs'].values()).values())>=3)
    fit=[(x['Profs'][n] in js) for x in days for n,js in facetJobs.items()]
    owner_limited=next((x['Day'] for x in days if x['OwnerState']!='active'),None)
    return dict(skillvar=last['SkillVar'],skillmean=last['SkillMean'],entropy=st.mean(x['ProfEntr'] for x in days),
      entropy_end=last['ProfEntr'],friends=last['FriendPct'],meantie=last['MeanTie'],switches=len(d['changes'] or []),
      crowd=crowd,owner=last['OwnerFunds'],owner_state=last['OwnerState'],owner_limited_day=owner_limited,fit=sum(fit)/len(fit),
      meetings=d['meetings'],disagree=d['disagreements'],res_min=min(min(x['Funds'].values()) for x in days),
      res_end_mean=st.mean(last['Funds'].values()),days=len(days),lastday=last['Day'])
def load(pat):
    out=collections.defaultdict(dict)
    for f in sorted(glob.glob(pat)):
        d=json.load(open(f)); out[(d['engine'],d['mem'])][d['seed']]=metrics(d)
    return out
def perm_p(a,b,alt):  # alt: 'greater' (mean a>b), 'less', 'two'
    obs=st.mean(a)-st.mean(b); pool=a+b; n=len(a); cnt=tot=0
    for idx in itertools.combinations(range(len(pool)),n):
        x=[pool[i] for i in idx]; y=[pool[i] for i in range(len(pool)) if i not in idx]
        d=st.mean(x)-st.mean(y); tot+=1
        if alt=='greater': cnt+= d>=obs-1e-12
        elif alt=='less': cnt+= d<=obs+1e-12
        else: cnt+= abs(d)>=abs(obs)-1e-12
    return cnt/tot
def cliff(a,b): return (sum((x>y)-(x<y) for x in a for y in b))/(len(a)*len(b))
def boot_ci(a,b,R=10000,seed=7):
    r=random.Random(seed); v=sorted(cliff([r.choice(a) for _ in a],[r.choice(b) for _ in b]) for _ in range(R))
    return v[int(0.025*R)],v[int(0.975*R)-1]
def holm(ps,alpha=0.05):
    order=sorted(range(len(ps)),key=lambda i:ps[i]); m=len(ps); rej=[False]*m; adj=[0]*m; run=0
    for k,i in enumerate(order):
        run=max(run,min(1,(m-k)*ps[i])); adj[i]=run
    for i in range(m): rej[i]=adj[i]<alpha
    return adj,rej
if __name__=='__main__':
    C=load('exp/conf/*.json')
    for k in sorted(C): print(k,sorted(C[k]))
    def col(cell,m): return [C[cell][s][m] for s in sorted(C[cell])]
    eng=[('H1','skillvar','greater'),('H2a','entropy','greater'),('H2b','crowd','less'),('H3','owner','greater'),('H4','friends','less')]
    mem=[('H5a',('v2','full'),('v2','skills')),('H5b',('v2','full'),('v2','shuffled'))]
    res=[]
    for h,m,alt in eng:
        a,b=col(('v2','none'),m),col(('v1','none'),m); p=perm_p(a,b,alt); res.append((h,m,'v2 none vs v1 none',alt,a,b,p))
    for h,x,y in mem:
        a,b=col(x,'fit'),col(y,'fit'); p=perm_p(a,b,'two'); res.append((h,'fit',f'{x[1]} vs {y[1]}','two',a,b,p))
    ea,er=holm([r[6] for r in res[:5]]); ma,mr=holm([r[6] for r in res[5:]])
    adj=ea+ma; rej=er+mr; out=[]
    for r,ad,rj in zip(res,adj,rej):
        h,m,cmp,alt,a,b,p=r; lo,hi=boot_ci(a,b)
        row=dict(h=h,measure=m,cmp=cmp,alt=alt,meanA=st.mean(a),sdA=st.stdev(a),meanB=st.mean(b),sdB=st.stdev(b),p=p,p_holm=ad,reject=rj,delta=cliff(a,b),ci=(lo,hi),A=a,B=b)
        out.append(row); print({k:(round(v,4) if isinstance(v,float) else v) for k,v in row.items() if k not in('A','B')})
    json.dump(out,open('exp/tests.json','w'),indent=1,default=str)
    # descriptive table
    desc={}
    for k in sorted(C):
        desc['%s/%s'%k]={m:(st.mean(col(k,m)),st.stdev(col(k,m)) if len(C[k])>1 else 0) for m in ['skillvar','skillmean','entropy','crowd','switches','friends','meantie','owner','fit','res_end_mean','res_min','disagree','meetings']}
        desc['%s/%s'%k]['owner_states']=collections.Counter(C[k][s]['owner_state'] for s in C[k])
        desc['%s/%s'%k]['owner_limited_day']=[C[k][s]['owner_limited_day'] for s in sorted(C[k])]
    json.dump(desc,open('exp/desc.json','w'),indent=1,default=str)
    for k,v in desc.items(): print(k,{a:(tuple(round(x,3) for x in b) if isinstance(b,tuple) else b) for a,b in v.items()})
