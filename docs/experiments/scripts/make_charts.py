import os, json, csv, math, re, statistics
from PIL import Image, ImageDraw, ImageFont
import analyze_experiments as A

ROOT = r"D:\AndroidStudioProjects\MyApplication"
EXP = os.path.join(ROOT, "metrics", "exp")
FONT = r"C:\Windows\Fonts\msyh.ttc"
FONTB = r"C:\Windows\Fonts\msyhbd.ttc"

BLUE = (47, 85, 151)
BLUE2 = (143, 170, 220)
ORANGE = (197, 90, 17)
GRID = (215, 220, 230)
TEXT = (40, 45, 55)
BLACK = (25, 25, 25)

def F(sz, bold=False):
    return ImageFont.truetype(FONTB if bold else FONT, sz)

def fmt_val(mean, unit, f):
    if mean is None: return "-"
    s = f % mean
    return s + (" " + unit if unit else "")

def panel(draw, x0, y0, w, h, title, cats, stats, metric, unit, f, color=BLUE):
    """stats: dict cat -> {mean,min,max,n}"""
    means = [stats[c][metric]["mean"] if stats[c][metric] else 0 for c in cats]
    mins = [stats[c][metric]["min"] if stats[c][metric] else 0 for c in cats]
    maxs = [stats[c][metric]["max"] if stats[c][metric] else 0 for c in cats]
    top_v = max(maxs + [0.0]) * 1.25
    if top_v <= 0: top_v = 1.0
    left, right = x0 + 80, x0 + w - 24
    top, bottom = y0 + 58, y0 + h - 56

    draw.text((x0 + w / 2, y0 + 26), title, font=F(24, True), fill=TEXT, anchor="mm")
    # grid
    for frac in (0, 0.25, 0.5, 0.75, 1.0):
        y = bottom - frac * (bottom - top)
        draw.line((left, y, right, y), fill=GRID, width=2 if frac == 0 else 1)
        draw.text((left - 8, y), (f % (top_v * frac) if f == "%d" else ("%.1f" % (top_v * frac))), font=F(15), fill=TEXT, anchor="rm")
    n = len(cats)
    slot = (right - left) / n
    barw = slot * 0.52
    for i, c in enumerate(cats):
        cx = left + slot * (i + 0.5)
        m = means[i]
        yv = bottom - (m / top_v) * (bottom - top)
        fillc = color
        if m > 0:
            draw.rectangle((cx - barw / 2, yv, cx + barw / 2, bottom), fill=fillc)
        # whisker min..max
        if stats[c][metric] and stats[c][metric]["n"] > 1:
            ymin = bottom - (mins[i] / top_v) * (bottom - top)
            ymax = bottom - (maxs[i] / top_v) * (bottom - top)
            draw.line((cx, ymax, cx, ymin), fill=BLACK, width=2)
            draw.line((cx - 12, ymax, cx + 12, ymax), fill=BLACK, width=2)
            draw.line((cx - 12, ymin, cx + 12, ymin), fill=BLACK, width=2)
        draw.text((cx, yv - 14), fmt_val(m, unit, f), font=F(16, True), fill=TEXT, anchor="mm")
        # wrap label
        label = c
        if len(label) > 8:
            # split at space
            parts = label.split(" ")
            if len(parts) > 1:
                draw.text((cx, bottom + 20), " ".join(parts[:-1]), font=F(16), fill=TEXT, anchor="mm")
                draw.text((cx, bottom + 42), parts[-1], font=F(16), fill=TEXT, anchor="mm")
                continue
        draw.text((cx, bottom + 22), label, font=F(17), fill=TEXT, anchor="mm")

def draw_chart(path, blocks, cats_keys):
    W, H = 1600, 1020
    img = Image.new("RGB", (W, H), "white")
    d = ImageDraw.Draw(img)
    cw, ch = (W - 60) / 2, (H - 90) / 2
    for idx, (title, metric, unit, f) in enumerate(blocks):
        px = 20 + (idx % 2) * (cw + 20)
        py = 40 + (idx // 2) * (ch + 30)
        panel(d, px, py, cw, ch, title, cats_keys, STATS, metric, unit, f)

def load():
    global STATS
    results = json.load(open(os.path.join(EXP, "results.json"), encoding="utf-8"))
    return [A.metrics_of(r) for r in results]

def build_stats(ms):
    g1 = {}
    for m in ms:
        if m["exp"] == "thread":
            g1.setdefault(str(m["threads"]), []).append(m)
    g2 = {}
    for m in ms:
        if m["exp"] == "queue" and m["mode"] == "bounded":
            g2.setdefault("有界 许可%d" % m["permits"], []).append(m)
        if m["exp"] == "queue" and m["mode"] == "unbounded":
            g2.setdefault("无界队列", []).append(m)
    metrics = ["fps_csv", "cpu_proc", "jank_pct", "drop_pct", "total_p50", "total_p95", "queue_p95", "pss_main_mb", "mem_main_panel"]
    s1, s2 = {}, {}
    for k, items in g1.items():
        s1[k] = {name: A.agg([i.get(name) for i in items]) for name in metrics}
    for k, items in g2.items():
        s2[k] = {name: A.agg([i.get(name) for i in items]) for name in metrics}
    return s1, s2

def md_table(s, cats, metrics):
    header = "| 配置 | " + " | ".join(m[0] for m in metrics) + " |"
    sep = "|---" * (len(metrics) + 1) + "|"
    lines = [header, sep]
    for c in cats:
        cells = []
        for name, fmt in metrics:
            st = s[c].get(name)
            if not st: cells.append("-"); continue
            cells.append(("%" + fmt + " (min %" + fmt + " ~ max %" + fmt + ")") % (st["mean"], st["min"], st["max"]))
        lines.append("| " + c + " | " + " | ".join(cells) + " |")
    return "\n".join(lines)

if __name__ == "__main__":
    ms = load()
    s1, s2 = build_stats(ms)
    STATS = s1
    draw_chart(os.path.join(EXP, "chart_threads.png"), [
        ("有效分析 FPS（越高越好）", "fps_csv", "FPS", "%.1f"),
        ("总耗时 P50（越低越好）", "total_p50", "ms", "%.1f"),
        ("主进程 CPU", "cpu_proc", "%", "%.0f"),
        ("UI 卡顿率（越低越好）", "jank_pct", "%", "%.1f"),
    ], ["1", "2", "4"])
    STATS = s2
    draw_chart(os.path.join(EXP, "chart_queue.png"), [
        ("丢帧率（越低越好）", "drop_pct", "%", "%.1f"),
        ("排队等待 P95（越低越好）", "queue_p95", "ms", "%.2f"),
        ("总耗时 P95（越低越好）", "total_p95", "ms", "%.0f"),
        ("主进程内存 PSS（MB）", "pss_main_mb", "MB", "%.0f"),
    ], ["有界 许可1", "有界 许可2", "有界 许可4", "无界队列"])

    md = []
    md.append("# 实验数据汇总\n")
    md.append("统计口径：每个配置重复 3 次，表中为 3 次的均值（最小值 ~ 最大值）。线程实验每组 30 秒；有界许可实验每组 30 秒；无界队列仅 8 秒对照。")
    md.append("数据来源：应用内「导出 CSV」+ 状态面板（重置统计后开始）；无脸场景，活体/特征不参与，只影响检测链路。\n")
    md.append("## 实验一：推理线程数 1 / 2 / 4（Semaphore 许可=4，有界并发）\n")
    md.append(md_table(s1, ["1", "2", "4"], [
        ("fps_csv", "有效分析 FPS", "%.1f"),
        ("total_p50", "总耗时 P50", "%.1f"),
        ("total_p95", "总耗时 P95", "%.1f"),
        ("cpu_proc", "主进程 CPU", "%.0f"),
        ("jank_pct", "UI 卡顿率", "%.1f"),
        ("drop_pct", "丢帧率", "%.1f"),
    ]))
    md.append("\n## 实验二：有界 1 / 2 / 4 许可 vs 无界队列（推理线程=1）\n")
    md.append(md_table(s2, ["有界 许可1", "有界 许可2", "有界 许可4", "无界队列"], [
        ("drop_pct", "丢帧率", "%.1f"),
        ("queue_p95", "排队等待 P95", "%.2f"),
        ("total_p95", "总耗时 P95", "%.0f"),
        ("fps_csv", "有效分析 FPS", "%.1f"),
        ("cpu_proc", "主进程 CPU", "%.0f"),
        ("pss_main_mb", "主进程内存 PSS", "%.0f"),
    ]))
    md.append("\n")
    open(os.path.join(EXP, "summary.md"), "w", encoding="utf-8").write("\n".join(md))
    print("\n".join(md))
    print("charts written")
