import csv,sys,statistics as st
def load(lbl):
    rows=list(csv.DictReader(open(f'ab-{lbl}.csv')))
    t0=float(rows[0]['epoch']); rows=[r for r in rows if float(r['epoch'])-t0>=60]  # skip first minute
    g=lambda k:[float(r[k]) for r in rows]
    W=[-float(r['cur_ua'])*float(r['volt_uv'])/1e12 for r in rows]
    fps=[float(r[2]) for r in csv.reader(open('fps.csv')) if r[1]==lbl and r[2]!='na']
    f7=g('f7'); l7=g('lim7')
    return dict(n=len(rows),W=st.mean(W),big=st.mean(g('big'))/1e3,bigmax=max(g('big'))/1e3,gpu=st.mean(g('gpu'))/1e3,
      xo=st.mean(g('xo'))/1e3,xomax=max(g('xo'))/1e3,batt=max(g('batt_dC'))/10,duty=st.mean(g('duty'))/500,dutymax=max(g('duty'))/500,
      f7=st.mean([min(a,b) for a,b in zip(f7,l7)])/1e3,f3=st.mean([min(a,b) for a,b in zip(g('f3'),g('lim3'))])/1e3,
      lim7=st.mean(l7)/1e3,max7=max(g('max7'))/1e3,fps=st.mean(fps) if fps else 0,fpsmin=min(fps) if fps else 0,
      low=sum(f<57 for f in fps),nf=len(fps))
print(f"{'phase':5} {'W':>5} {'FPS':>5} {'min':>5} {'<57':>6} {'big':>5} {'bigmx':>5} {'gpu':>5} {'xo':>5} {'xomx':>5} {'batt':>5} {'fan%':>5} {'fanmx':>5} {'eff7':>6} {'eff3':>6} {'lim7':>6} {'cap7':>6}")
for l in sys.argv[1:]:
    try:d=load(l)
    except FileNotFoundError: continue
    print(f"{l:5} {d['W']:5.2f} {d['fps']:5.1f} {d['fpsmin']:5.1f} {d['low']:>2}/{d['nf']:<3} {d['big']:5.1f} {d['bigmax']:5.1f} {d['gpu']:5.1f} {d['xo']:5.1f} {d['xomax']:5.1f} {d['batt']:5.1f} {d['duty']:5.1f} {d['dutymax']:5.0f} {d['f7']:6.0f} {d['f3']:6.0f} {d['lim7']:6.0f} {d['max7']:6.0f}")
