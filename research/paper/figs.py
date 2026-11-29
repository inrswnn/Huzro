import json,glob,statistics as st,collections,sys
sys.path.insert(0,'/home/claude/sim360')
import matplotlib; matplotlib.use('Agg')
import matplotlib.pyplot as plt
plt.rcParams.update({'font.family':'serif','font.serif':['DejaVu Serif'],'font.size':8.5,'axes.spines.top':False,'axes.spines.right':False,'axes.linewidth':0.6,'xtick.major.width':0.6,'ytick.major.width':0.6,'legend.frameon':False,'figure.dpi':300})
S1='/home/claude/sim360/exp/conf/'; S2='/home/claude/sim360/exp/s2conf/'
def series(path,cell,key,every=7):
    runs=[json.load(open(f)) for f in sorted(glob.glob(f'{path}{cell}_*.json'))]
    by=collections.defaultdict(list)
    for d in runs:
        for x in d['days']: by[x['Day']].append(x[key])
    days=[k for k in sorted(by) if k%every==0 or k==min(by) or k==max(by)]
    return days,[st.mean(by[k]) for k in days],[min(by[k]) for k in days],[max(by[k]) for k in days]
c1,c2,c3='0.55','#1f4e9a','#b2182b'
# Fig 2: skill spread + Fig 3 owner -> one figure, two panels
fig,ax=plt.subplots(1,2,figsize=(6.6,2.4))
for cell,lab,c in [('v1_none','v1',c1),('v2_none','v2',c2)]:
    d,m,lo,hi=series(S1,cell,'SkillVar'); ax[0].plot(d,m,color=c,lw=1.3,label=lab); ax[0].fill_between(d,lo,hi,color=c,alpha=0.2,lw=0)
    d,m,lo,hi=series(S1,cell,'OwnerFunds'); ax[1].plot(d,m,color=c,lw=1.3,label=lab); ax[1].fill_between(d,lo,hi,color=c,alpha=0.2,lw=0)
ax[0].set_xlabel('World day'); ax[0].set_ylabel('Skill spread'); ax[0].set_title('(a) Skill spread',fontsize=8.5,loc='left')
ax[1].axhline(7,color='0.3',lw=0.6,ls='--'); ax[1].text(20,22,'Limited below 7 credits',fontsize=7,color='0.3')
ax[1].set_xlabel('World day'); ax[1].set_ylabel('Owner resources (credits)'); ax[1].set_title('(b) Owner’s resources',fontsize=8.5,loc='left')
for a in ax: a.set_xlim(14,360); a.legend(loc='best',fontsize=7.5)
fig.tight_layout(); fig.savefig('fig_s1_trajectories.pdf'); plt.close(fig)
# Fig 4: facet fit dot plot study 1
import stats
C=stats.load(S1+'*.json')
fig,ax=plt.subplots(figsize=(3.3,2.0))
conds=[('none','No facets'),('skills','Skills only'),('shuffled','Shuffled memories'),('full','Skills + own memories')]
for i,(k,lab) in enumerate(conds):
    v=[C[('v2',k)][s]['fit'] for s in sorted(C[('v2',k)])]
    col=c2 if k=='full' else '0.45'
    ax.scatter(v,[i]*len(v),s=14,facecolor='none',edgecolor=col,lw=0.9,zorder=3)
    ax.plot([st.mean(v)]*2,[i-0.28,i+0.28],color=col,lw=1.8)
ax.set_yticks(range(4)); ax.set_yticklabels([l for _,l in conds]); ax.set_xlabel('Facet fit'); ax.set_xlim(0.2,0.85); ax.set_ylim(-0.6,3.6)
fig.tight_layout(); fig.savefig('fig_s1_facetfit.pdf'); plt.close(fig)
# Fig 5: study 2 (a) tie Gini over time v2 vs v3, (b) fit4 by condition with gamma=1 exploratory
import stats2
S=stats2.load2(S2+'*.json')
fig,ax=plt.subplots(1,2,figsize=(6.6,2.4))
for cell,lab,c in [('v2_none','v2',c1),('v3_none','v3',c2)]:
    d,m,lo,hi=series(S2,cell,'TieGini'); ax[0].plot(d,m,color=c,lw=1.3,label=lab); ax[0].fill_between(d,lo,hi,color=c,alpha=0.2,lw=0)
ax[0].set_xlim(14,360); ax[0].set_xlabel('World day'); ax[0].set_ylabel('Gini of tie strengths'); ax[0].legend(fontsize=7.5); ax[0].set_title('(a) Tie inequality',fontsize=8.5,loc='left')
conds=[('skills','Skills only'),('semshuffled','Shuffled owner text'),('semfull','Owner text')]
for i,(k,lab) in enumerate(conds):
    v=[S[('v3',k)][s]['fit4'] for s in sorted(S[('v3',k)])]
    col=c2 if k=='semfull' else '0.45'
    ax[1].scatter(v,[i]*len(v),s=14,facecolor='none',edgecolor=col,lw=0.9,zorder=3)
    ax[1].plot([st.mean(v)]*2,[i-0.28,i+0.28],color=col,lw=1.8)
g=json.load(open('/home/claude/sim360/exp/s2extra/gamma5_semfull.json')); gs=json.load(open('/home/claude/sim360/exp/s2extra/gamma5_semshuffled.json'))
ax[1].scatter([stats2.m2(gs)['fit4']],[1],marker='x',color=c3,s=22,zorder=4); ax[1].scatter([stats2.m2(g)['fit4']],[2],marker='x',color=c3,s=22,zorder=4,label='γ = 1.0 (exploratory, 1 run)')
ax[1].annotate('\u03b3 = 1.0',(stats2.m2(g)['fit4'],2),xytext=(-8,7),textcoords='offset points',fontsize=7,color=c3,ha='right'); ax[1].set_yticks(range(3)); ax[1].set_yticklabels([l for _,l in conds]); ax[1].set_xlabel('Facet fit, four residents'); ax[1].set_xlim(0.2,0.9); ax[1].set_ylim(-0.6,2.9); ax[1].set_title('(b) Owner-authored memory (v3)',fontsize=8.5,loc='left')
fig.tight_layout(); fig.savefig('fig_s2.pdf'); plt.close(fig)
print('ok')
