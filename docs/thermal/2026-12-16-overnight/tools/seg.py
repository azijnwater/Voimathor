import sys, statistics as st
# usage: seg.py thermlog.csv dutylog.csv start_epoch end_epoch [label]
th, du, a, b = sys.argv[1], sys.argv[2], int(sys.argv[3]), int(sys.argv[4])
label = sys.argv[5] if len(sys.argv) > 5 else ""
rows = [l.strip().split(",") for l in open(th) if l[0].isdigit()]
rows = [r for r in rows if a <= int(r[0]) <= b and len(r) >= 11]
d = [l.strip().split(",") for l in open(du) if l[0].isdigit()]
d = [int(x[1]) for x in d if a <= int(x[0]) <= b]
def col(i, div=1000): return [int(r[i]) / div for r in rows]
def s(v): return f"med {st.median(v):5.1f} max {max(v):5.1f}" if v else "n/a"
big, lit, pan, gpu, xo = col(1), col(2), col(3), col(4), col(5)
bat = col(6, 10); busy = col(9, 1)
print(f"== {label} {len(rows)*5//60} min ({len(rows)} samples)")
print(f"big   {s(big)}   panel {s(pan)}   gpu {s(gpu)}")
print(f"board {s(xo)}   batt  {s(bat)}   gpu_busy med {st.median(busy) if busy else 0:.0f}%")
print(f"fan%  {s(d)}  min {min(d) if d else 0}")
for t in (68, 70, 72, 74, 76):
    print(f"  board>={t}: {sum(x >= t for x in xo)*5}s", end="")
print()
print(f"  big>=98: {sum(x >= 98 for x in big)*5}s  big>=100: {sum(x >= 100 for x in big)*5}s")
import os
if os.path.exists("dcvs.csv"):
    c = [l.strip().split(",") for l in open("dcvs.csv") if l[0].isdigit()]
    c = [x for x in c if a <= int(x[0]) <= b]
    if c:
        for i, n in ((2, "mid cap"), (3, "prime cap")):
            v = [int(x[i]) / 1e6 for x in c]
            print(f"  {n} GHz med {st.median(v):.2f} min {min(v):.2f} max {max(v):.2f}", end="")
        print()
