# Preservation endowment: one-time deposit E (in multiples of year-1 preservation cost C0) such that the
# probability of never running out within the horizon is at least q. Costs fall by a Kryder rate k_t per year,
# the fund earns a real return r_t per year. All parameters are illustrative assumptions (Rosenthal-style model).
import numpy as np, json
rng=np.random.default_rng(20261129)
def survive(E, kmu, ksd, rmu, rsd, H=100, N=4000):
    k=rng.normal(kmu,ksd,(N,H)); r=rng.normal(rmu,rsd,(N,H))
    cost=np.cumprod(np.concatenate([np.ones((N,1)),1-k[:,:-1]],axis=1),axis=1)  # C_t / C0
    f=np.full(N,E,float); alive=np.ones(N,bool)
    for t in range(H):
        f=f-cost[:,t]; alive&=f>=0; f=np.where(f>0,f*(1+r[:,t]),f)
    return alive.mean()
def need(q,**kw):
    lo,hi=0.5,500.0
    for _ in range(22):
        mid=(lo+hi)/2
        if survive(mid,**kw)>=q: hi=mid
        else: lo=mid
    return hi
rows=[]
for kmu in [0.0,0.05,0.10,0.20]:
    for rmu,rsd,label in [(0.02,0.10,'balanced 2% real, sd 10%'),(0.0,0.02,'cash 0% real, sd 2%')]:
        kw=dict(kmu=kmu,ksd=0.05,rmu=rmu,rsd=rsd)
        rows.append(dict(kryder=kmu,returns=label,q95=round(need(0.95,**kw),1),q99=round(need(0.99,**kw),1)))
        print(rows[-1])
json.dump(rows,open('exp/endowment.json','w'),indent=1)
