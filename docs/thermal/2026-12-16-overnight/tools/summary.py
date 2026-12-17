"""Summarise thermlog.csv: whole-log maxima plus the hottest sustained stretch (gaming). Usage: python3 -I summary.py thermlog.csv"""
import csv, sys, datetime

rows = list(csv.DictReader(open(sys.argv[1])))
if not rows:
    sys.exit("empty log")
C = lambda r, k: int(r[k]) / 1000
t = lambda r: datetime.datetime.fromtimestamp(int(r["epoch"])).strftime("%H:%M:%S")
hot = [r for r in rows if C(r, "big_max") >= 70 or int(r["gpu_busy"] or 0) >= 60]
print(f"{len(rows)} samples {t(rows[0])} - {t(rows[-1])}; {len(hot)} samples ({len(hot) * 5 // 60} min) under load")
for k, label, limit in [("big_max", "big cores", 108), ("little_max", "little cores", 110), ("panel_cpu01", "panel (cpu-0-1)", 110),
                        ("gpu_max", "GPU", 95), ("xo", "board xo-therm", 78)]:
    m = max(rows, key=lambda r: C(r, k))
    over = sum(1 for r in rows if C(r, k) >= limit)
    print(f"{label:16} max {C(m, k):5.1f}C at {t(m)}  (first kernel trip {limit}C, samples at/over: {over})")
b = max(rows, key=lambda r: int(r["batt_dC"]))
print(f"battery          max {int(b['batt_dC']) / 10:5.1f}C at {t(b)} ({b['batt_status']}); samples >=40C: "
      f"{sum(1 for r in rows if int(r['batt_dC']) >= 400)}, >=43C: {sum(1 for r in rows if int(r['batt_dC']) >= 430)}")
print("charging during load:", sorted({r["batt_status"] for r in hot}))
floor = sum(1 for r in rows if max(C(r, "big_max"), C(r, "little_max"), C(r, "gpu_max")) >= 98)
print(f"samples where the 98C fan safety floor would engage: {floor}")
