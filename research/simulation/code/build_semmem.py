# Builds zero-tag owner memories: owner-authored messages only (sender=human), secrets filtered,
# relevance to each profession by multilingual embedding similarity. Text never enters the simulation.
import json,re,numpy as np
from model2vec import StaticModel
H=json.load(open('owner_words.json')); E=json.load(open('export.json'))
facet_conv={'Bima':'Telegram mini app CashOutRupiah','Elan':'Bot HFT modal kecil','Galang':'Computer Use Agent Android','Iko':'Editan UGCC Rachel'}
ids={'Aru':1,'Bima':2,'Citra':3,'Dara':4,'Elan':5,'Fira':6,'Galang':7,'Hana':8,'Iko':9}
secret=re.compile(r'(\d{6,}|[A-Za-z0-9_\-]{24,}|password|passwd|token|api[_ ]?key|pin\b|otp|ssh-|BEGIN )',re.I)
m=StaticModel.from_pretrained('minishlab/potion-multilingual-128M')
profs=E['professions']; ptxt=[f"{p['name']}: {p['description']} Skills: {p['skills'].replace(',',', ')}." for p in profs]
P=m.encode(ptxt); P/=np.linalg.norm(P,axis=1,keepdims=True)
out=[]; stats={}
for name,conv in facet_conv.items():
    msgs=[h for h in H if h['conv']==conv and len(re.findall(r'\w+',h['text']))>=6 and not secret.search(h['text'])]
    msgs.sort(key=lambda h:h['at'])
    k=min(30,len(msgs)); idx=np.linspace(0,len(msgs)-1,k).round().astype(int) if k else []
    sel=[msgs[i] for i in sorted(set(idx))]
    V=m.encode([s['text'] for s in sel]); V/=np.linalg.norm(V,axis=1,keepdims=True)
    C=V@P.T  # cos sim message x profession
    mu=C.mean(1,keepdims=True); mx=C.max(1,keepdims=True)
    R=np.clip((C-mu)/np.maximum(mx-mu,1e-9),0,1)
    for j in range(len(sel)):
        out.append(dict(resident=name,id=ids[name],rel={p['name']:round(float(R[j,i]),4) for i,p in enumerate(profs)}))
    top=R.mean(0); order=np.argsort(-top)
    stats[name]=dict(n=len(sel),available=len(msgs),top=[(profs[i]['name'],round(float(top[i]),3)) for i in order[:4]])
json.dump(out,open('sem_memories.json','w'))
for k,v in stats.items(): print(k,v)
