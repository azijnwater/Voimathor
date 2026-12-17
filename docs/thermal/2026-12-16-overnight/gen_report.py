"""Builds report.html from the overnight logs. Run: python3 -I gen_report.py (inside voimathor-thermal)."""
import json, statistics as st, time, html, os

D = os.path.dirname(os.path.abspath(__file__))

def rows(name):
    out = []
    for l in open(os.path.join(D, name)):
        if l[:1].isdigit():
            out.append(l.strip().split(","))
    return out

TH = rows("cur.csv"); DU = rows("duty.csv"); DC = rows("dcvs.csv")
hm = lambda e: time.strftime("%H:%M", time.localtime(e))
T = lambda s: int(time.mktime(time.strptime("2026-12-" + s, "%Y-%m-%d %H:%M")))

# (label, group, start, end, note). Times are local; 23:xx on the 15th, others on the 16th.
SEG = [
    ("Quiet", "RACIT", "15 23:41", "15 23:55", "board guard from 70 °C (production)"),
    ("Balanced", "RACIT", "15 23:58", "16 00:08", ""),
    ("Performance", "RACIT", "16 00:10", "16 00:21", ""),
    ("Auto", "RACIT", "16 00:22", "16 00:33", "picked Balanced tier (no power reading on charger)"),
    ("Thor stock", "RACIT", "16 00:35", "16 00:54", "AYN Smart, fan_mode 4"),
    ("Quiet (after Off)", "RACIT", "16 01:00", "16 01:10", ""),
    ("Quiet, guard from 74 °C", "RACIT", "16 02:15", "16 02:38", "test build"),
    ("Quiet", "RACIT", "16 02:41", "16 02:59", "production, limiter logged"),
    ("Performance", "RACIT", "16 03:01", "16 03:19", "limiter logged"),
    ("Thor stock", "RACIT", "16 03:21", "16 03:35", "limiter logged"),
    ("Performance", "RACIT + 5 cores", "16 01:28", "16 01:40", "game starved to ~3 FPS"),
    ("Thor stock", "RACIT + 5 cores", "16 01:42", "16 01:56", ""),
    ("Quiet", "RACIT + 5 cores", "16 01:57", "16 02:11", ""),
    ("Quiet", "All 8 cores", "16 03:51", "16 04:05", ""),
    ("Performance", "All 8 cores", "16 04:17", "16 04:30", ""),
    ("Thor stock", "All 8 cores", "16 04:42", "16 04:56", ""),
    ("Quiet", "Prime core only", "16 05:07", "16 05:21", ""),
    ("Quiet", "Idle at home", "16 03:37", "16 03:50", "RACIT in background, launcher, replay buffer"),
    ("Thor stock", "RACIT, same-scene A/B", "16 05:37", "16 05:41", "heat-up from board 56 °C; FPS 30"),
    ("Quiet", "RACIT, same-scene A/B", "16 05:42", "16 06:15", "FPS 28–30"),
]

def seg_stats(a, b):
    r = [x for x in TH if a <= int(x[0]) <= b and len(x) >= 11]
    d = [int(x[1]) for x in DU if a <= int(x[0]) <= b]
    c = [x for x in DC if a <= int(x[0]) <= b]
    if len(r) < 12:
        return None
    big = [int(x[1]) / 1000 for x in r]; xo = [int(x[5]) / 1000 for x in r]
    bat = [int(x[6]) / 10 for x in r]; gpu = [int(x[4]) / 1000 for x in r]
    s = dict(mins=round(len(r) * 5 / 60), big=st.median(big), bigmax=max(big), board=st.median(xo),
             boardmax=max(xo), batt=max(bat), gpu=st.median(gpu), fan=st.median(d) if d else None,
             gbusy=st.median([int(x[9]) for x in r]))
    if c:
        s["mid"] = st.median([int(x[2]) for x in c]) / 1e6
        s["prime"] = st.median([int(x[3]) for x in c]) / 1e6
    return s

table = []
for lab, grp, a, b, note in SEG:
    s = seg_stats(T(a), T(b))
    if s:
        table.append(dict(label=lab, group=grp, start=a[3:], end=b[3:], note=note, **s))

# Timeline series, 30 s buckets.
def bucket(src, idx, div):
    out = {}
    for x in src:
        k = int(x[0]) // 30 * 30
        out.setdefault(k, []).append(int(x[idx]) / div)
    return {k: round(max(v), 2) for k, v in out.items()}

series = {
    "big": bucket(TH, 1, 1000), "board": bucket(TH, 5, 1000), "batt": bucket(TH, 6, 10),
    "fan": bucket(DU, 1, 1), "prime": bucket(DC, 3, 1e6), "mid": bucket(DC, 2, 1e6),
}
t0 = min(series["big"]); t1 = max(series["big"])
timeline = {k: sorted(v.items()) for k, v in series.items()}

bands = []
for lab, grp, a, b, note in SEG:
    if T(a) < t1:
        bands.append(dict(a=T(a), b=min(T(b), t1), label=lab, group=grp))

data = dict(t0=t0, t1=t1, tl=timeline, bands=bands, table=table)
tpl = open(os.path.join(D, "report_template.html")).read()
tpl = tpl.replace("<!--SUMMARY-->", open(os.path.join(D, "report_summary.html")).read())
tpl = tpl.replace("<!--BODY-->", open(os.path.join(D, "report_body.html")).read())
open(os.path.join(D, "report.html"), "w").write(tpl.replace("/*DATA*/null", json.dumps(data, separators=(",", ":"))))
print("segments", len(table), "points", len(timeline["big"]), "bytes", os.path.getsize(os.path.join(D, "report.html")))
