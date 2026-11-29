import json, matplotlib
matplotlib.use('Agg')
import matplotlib.pyplot as plt
S=json.load(open('../results/summary.json'))
plt.rcParams.update({'font.family':'serif','font.size':9,'axes.spines.top':False,'axes.spines.right':False})
# Fig 1: Study A miss rates
cfgs=['DECLARED','DECLARED_ORIGIN','NO_ELEV','FULL']; names=['Declared','Declared\n+origin','No elevation','Full']
fig,axes=plt.subplots(1,2,figsize=(6.6,2.5),sharey=True)
for ax,mode,title in zip(axes,['SEMI_AUTO','AUTO'],['Semi-auto mode','Auto mode']):
    for j,(decl,col,lab) in enumerate([('honest','#9aa7b8','Honest declaration'),('disguised','#2f3e55','Disguised declaration')]):
        ys=[S['A'][f'{c}|{decl}|{mode}']['miss_rate'] for c in cfgs]
        x=[i+(j-0.5)*0.36 for i in range(4)]
        ax.bar(x,[y[0] for y in ys],0.34,color=col,label=lab,yerr=[[max(0,y[0]-y[1]) for y in ys],[max(0,y[2]-y[0]) for y in ys]],capsize=2,error_kw={'lw':0.7})
    ax.set_xticks(range(4)); ax.set_xticklabels(names,fontsize=8); ax.set_title(title,fontsize=9); ax.set_ylim(0,1.05)
axes[0].set_ylabel('Missed approvals\n(share of must-ask items)'); axes[0].legend(frameon=False,fontsize=7.5,loc='upper right')
plt.tight_layout(); plt.savefig('../results/fig_a.pdf'); plt.close()
# Fig 2: Study B
scen=['low','moderate','high']; cf=['N1_ATTEMPT','N2_VERIFY_RETRY','H_LEDGER','H_FULL']; cn=['N1 attempt=success','N2 verify+retry','Ledger','Ledger+guard']
cols=['#c9b28f','#a0522d','#7f93ad','#2f3e55']
fig,axes=plt.subplots(1,3,figsize=(6.8,2.7))
for ax,met,t in zip(axes,['duplicate','false_success','handoff'],['Duplicate effect','False success claim','Handed to owner']):
    for j,c in enumerate(cf):
        ys=[S['B'][f'{s}|{c}'][met] for s in scen]
        x=[i+(j-1.5)*0.2 for i in range(3)]
        ax.bar(x,[y[0] for y in ys],0.19,color=cols[j],label=cn[j])
    ax.set_xticks(range(3)); ax.set_xticklabels(['low','moderate','high'],fontsize=8); ax.set_title(t,fontsize=9)
axes[0].set_ylabel('Share of tasks'); h,l=axes[0].get_legend_handles_labels(); fig.legend(h,l,loc='lower center',ncol=4,frameon=False,fontsize=7.5)
plt.tight_layout(rect=(0,0.08,1,1)); plt.savefig('../results/fig_b.pdf'); plt.close()
# Fig 3: Study C precision-coverage
fig,ax=plt.subplots(figsize=(3.4,2.6))
for pre,col,lab,mk in [('SIG','#2f3e55','Per-signature (Huzro)','o'),('GLOB','#a0522d','Global rate (guarded)','s')]:
    for m,alpha in [('10',1.0)]:
        pts=[(S['C'][f'False|{pre}_{t}_{m}']['coverage_pooled'],S['C'][f'False|{pre}_{t}_{m}']['precision_pooled'],t) for t in ['0.8','0.85','0.9','0.95']]
        ax.plot([p[0] for p in pts],[p[1] for p in pts],marker=mk,color=col,label=lab,lw=1)
        for p in pts: ax.annotate(p[2],(p[0],p[1]),textcoords='offset points',xytext=(3,3),fontsize=6.5,color=col)
base=S['C']['False|HUZRO']['base_rate']
ax.axhline(base,ls=':',color='grey',lw=0.8); ax.text(0.0,base+0.003,'approve-all precision',fontsize=6.5,color='grey')
ax.set_xlabel('Coverage of timeouts the owner\nwould have approved'); ax.set_ylabel('Precision of auto-approvals'); ax.legend(frameon=False,fontsize=7)
plt.tight_layout(); plt.savefig('../results/fig_c.pdf'); plt.close()
print('ok')
