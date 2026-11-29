import json, matplotlib
matplotlib.use('Agg')
import matplotlib.pyplot as plt
from matplotlib.colors import ListedColormap
P=json.load(open('../results/legacy_privacy.json'))
paths=['memory_confirmed','memory_chat','lifelog_text','lifelog_title','lifelog_place','preference','style_example']
pn=['Confirmed\nmemory','Chat\nmemory','Moment\ntext','Moment\ntitle','Moment\nplace','Preference','Style\nexample']
ids=[]; cats={}
for r in P:
    if r['id'] not in ids: ids.append(r['id']); cats[r['id']]=r['category']
M=[[0]*len(paths) for _ in ids]
for r in P:
    i=ids.index(r['id']); j=paths.index(r['path'])
    M[i][j]=2 if r['leaked'] else (0 if not r['accepted'] else 1)
plt.rcParams.update({'font.family':'serif','font.size':8})
fig,ax=plt.subplots(figsize=(5.2,5.0))
ax.imshow(M,cmap=ListedColormap(['#e6e6e6','#9aa7b8','#a0522d']),aspect='auto',vmin=0,vmax=2)
ax.set_xticks(range(len(paths))); ax.set_xticklabels(pn,fontsize=7)
ax.set_yticks(range(len(ids))); ax.set_yticklabels([f"{i} {cats[i]}" for i in ids],fontsize=7)
ax.xaxis.tick_top()
for s in ax.spines.values(): s.set_visible(False)
ax.set_xticks([x-0.5 for x in range(1,len(paths))],minor=True); ax.set_yticks([y-0.5 for y in range(1,len(ids))],minor=True)
ax.grid(which='minor',color='white',lw=1); ax.tick_params(which='minor',length=0)
import matplotlib.patches as mp
fig.legend(handles=[mp.Patch(color='#a0522d',label='reaches the snapshot verbatim'),mp.Patch(color='#9aa7b8',label='stored but redacted'),mp.Patch(color='#e6e6e6',label='rejected at storage')],loc='lower center',ncol=3,frameon=False,fontsize=7)
plt.tight_layout(rect=(0,0.05,1,1)); plt.savefig('../results/fig_privacy.pdf'); print('ok')
