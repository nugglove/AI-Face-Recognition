import os, json, csv, math, re, statistics
from PIL import Image, ImageDraw, ImageFont

ROOT = r"D:\AndroidStudioProjects\MyApplication"
EXP = os.path.join(ROOT, "metrics", "exp")
RES = os.path.join(EXP, "results.json")

def pct(vals, p):
    s = sorted(vals)
    if not s: return None
    idx = min(len(s)-1, max(0, math.ceil(p * len(s)) - 1))
    return s[idx]

def parse_pct(s):
    if not s: return None
    m = re.findall(r"([\d.]+)%", s)
    return float(m[-1]) if m else None

def parse_first(s, unit):
    if not s: return None
    m = re.search(r"([\d.]+)\s*" + re.escape(unit), s)
    return float(m.group(1)) if m else None

def parse_mem(s):
    if not s: return (None, None)
    m = re.search(r"主\s*([\d.]+)\s*MB", s)
    c = re.search(r"推理\s*([\d.]+)\s*MB", s)
    return (float(m.group(1)) if m else None, float(c.group(1)) if c else None)

def metrics_of(rec):
    m = dict(name=rec["name"], exp=rec["exp"], threads=rec["threads"], permits=rec["permits"], mode=rec["mode"], rep=rec["rep"])
    m["cpu_proc"] = rec.get("cpu_percent_proc")
    m["pss_main_mb"] = rec["pss_kb"] / 1024.0 if rec.get("pss_kb") else None
    sa = rec.get("snapA", {}); sb = rec.get("snapB", {})
    m["fps_panel"] = parse_first(sa.get("有效分析 FPS") or "", "")
    try: m["fps_panel"] = float(sa.get("有效分析 FPS")) if sa.get("有效分析 FPS") else None
    except: pass
    m["cpu_panel"] = parse_first(sa.get("主进程 CPU") or "", "%")
    m["jank_pct"] = parse_pct(sa.get("UI 卡顿"))
    m["drop_pct"] = parse_pct(sb.get("在途 / 完成 / 丢弃") or "")
    mm, sm = parse_mem(sb.get("进程内存"))
    m["mem_main_panel"] = mm; m["mem_service_panel"] = sm
    # CSV stats
    path = rec.get("csv_local")
    rows = []
    if path and os.path.exists(path):
        rows = list(csv.DictReader(open(path, encoding="utf-8-sig")))
    m["n_rows"] = len(rows)
    if rows:
        st = sorted(float(r["startNs"]) for r in rows)
        span = (st[-1] - st[0]) / 1e9
        m["window_s"] = span
        m["fps_csv"] = (len(rows) - 1) / span if span > 0 else 0
        for col, key in [("totalMs", "total"), ("queueWaitMs", "queue"), ("detectMs", "detect"), ("preprocessMs", "pre"), ("uiDispatchMs", "ui")]:
            vals = [float(r[col]) for r in rows if r.get(col) not in (None, "")]
            m[key + "_p50"] = pct(vals, 0.50)
            m[key + "_p95"] = pct(vals, 0.95)
        m["threadNames"] = sorted(set(r["threadName"] for r in rows))[:6]
        m["threadConfigs"] = sorted(set(r["threadConfig"] for r in rows))
        m["gatePermits"] = sorted(set(r["gatePermits"] for r in rows))
    return m

def agg(values):
    v = [x for x in values if x is not None]
    if not v: return None
    return dict(mean=sum(v)/len(v), min=min(v), max=max(v), n=len(v), std=statistics.pstdev(v) if len(v) > 1 else 0.0)

def group_stats(ms, key):
    groups = {}
    for m in ms:
        groups.setdefault(m[key], []).append(m)
    out = {}
    metrics = ["fps_csv", "fps_panel", "cpu_proc", "cpu_panel", "jank_pct", "drop_pct", "total_p50", "total_p95",
               "queue_p50", "queue_p95", "detect_p50", "pre_p50", "ui_p50", "mem_main_panel", "mem_service_panel", "pss_main_mb"]
    for k, items in groups.items():
        out[k] = {name: agg([i.get(name) for i in items]) for name in metrics}
    return out

if __name__ == "__main__":
    results = json.load(open(RES, encoding="utf-8"))
    ms = [metrics_of(r) for r in results]
    print("runs:", len(ms))
    for m in ms:
        print(f"{m['name']}: fps_csv={m.get('fps_csv') and round(m['fps_csv'],2)} cpu_proc={m.get('cpu_proc')} drop={m.get('drop_pct')} jank={m.get('jank_pct')} total_p50={m.get('total_p50') and round(m['total_p50'],1)} q_p95={m.get('queue_p95') and round(m['queue_p95'],2)} pss={round(m['pss_main_mb'],1) if m.get('pss_main_mb') else None} n={m.get('n_rows')} win={m.get('window_s') and round(m['window_s'],1)}")
    print("thread groups")
    g1 = group_stats([m for m in ms if m["exp"] == "thread"], "threads")
    for k, v in g1.items():
        print(k, {kk: (round(vv["mean"], 2) if vv else None) for kk, vv in v.items() if vv})
    print("queue groups")
    g2 = group_stats([m for m in ms if m["exp"] == "queue" and m["mode"] == "bounded"], "permits")
    for k, v in g2.items():
        print(k, {kk: (round(vv["mean"], 2) if vv else None) for kk, vv in v.items() if vv})
    g3 = group_stats([m for m in ms if m["exp"] == "queue" and m["mode"] == "unbounded"], "mode")
    for k, v in g3.items():
        print(k, {kk: (round(vv["mean"], 2) if vv else None) for kk, vv in v.items() if vv})
