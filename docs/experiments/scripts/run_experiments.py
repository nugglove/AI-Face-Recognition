import subprocess, time, re, os, json, csv, glob

ADB = r"C:\Users\nugg27ari\AppData\Local\Android\Sdk\platform-tools\adb.exe"
ROOT = r"D:\AndroidStudioProjects\MyApplication"
OUT = os.path.join(ROOT, "metrics", "exp")
os.makedirs(OUT, exist_ok=True)
UI_LOCAL = os.path.join(ROOT, "_ui_dump.xml")
RESULTS = os.path.join(OUT, "results.json")
PKG = "com.example.myapplication"
CSV_DIR = "/storage/emulated/0/Android/data/com.example.myapplication/files/os_metrics"

import xml.etree.ElementTree as ET

def adb(*args, timeout=60):
    r = subprocess.run([ADB, *args], capture_output=True, timeout=timeout)
    return r.stdout.decode("utf-8", errors="replace")

def shell(cmd, timeout=60):
    return adb("shell", cmd, timeout=timeout)

def tap(x, y):
    shell(f"input tap {int(x)} {int(y)}")
    time.sleep(0.3)

def swipe(x1, y1, x2, y2, ms=250):
    shell(f"input swipe {x1} {y1} {x2} {y2} {ms}")
    time.sleep(0.45)

def swipe_up(n=4):
    for _ in range(n):
        swipe(630, 2300, 630, 600)

def swipe_down(n=1):
    for _ in range(n):
        swipe(630, 600, 630, 1900, 300)

def dump_ui(retries=5):
    for _ in range(retries):
        adb("shell", "uiautomator", "dump", "/sdcard/ui.xml", timeout=60)
        adb("pull", "/sdcard/ui.xml", UI_LOCAL, timeout=60)
        try:
            root = ET.parse(UI_LOCAL).getroot()
            nodes = []
            for n in root.iter("node"):
                t = n.get("text", "").strip()
                m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.get("bounds", ""))
                if m and t:
                    x1, y1, x2, y2 = map(int, m.groups())
                    nodes.append({"t": t, "x": (x1 + x2) // 2, "y": (y1 + y2) // 2})
            if nodes:
                return nodes
        except Exception:
            pass
        time.sleep(0.8)
    raise RuntimeError("dump_ui failed")

def find_text(nodes, text):
    for n in nodes:
        if n["t"] == text:
            return n
    return None

def value_right(nodes, label, ytol=30):
    lab = find_text(nodes, label)
    if not lab:
        return None
    cand = [n for n in nodes if abs(n["y"] - lab["y"]) <= ytol and n["x"] > lab["x"] + 30]
    cand.sort(key=lambda n: n["x"])
    return cand[0]["t"] if cand else None

def value_below(nodes, label, dy_min=8, dy_max=95, xmin=500):
    lab = find_text(nodes, label)
    if not lab:
        return None
    cand = [n for n in nodes if dy_min <= n["y"] - lab["y"] <= dy_max and n["x"] > xmin]
    cand.sort(key=lambda n: n["y"])
    return cand[0]["t"] if cand else None

def find_buttons(nodes, label, options, maxdy=220):
    lab = find_text(nodes, label)
    if not lab:
        return {}
    res = {}
    for n in nodes:
        nt = n["t"].replace("✓", "").strip()
        if nt in options and lab["y"] < n["y"] <= lab["y"] + maxdy:
            res[nt] = (n["x"], n["y"])
    return res

def selected_in(nodes, label):
    lab = find_text(nodes, label)
    if not lab:
        return None
    cand = [n for n in nodes if "✓" in n["t"] and lab["y"] < n["y"] <= lab["y"] + 220]
    cand.sort(key=lambda n: n["y"])
    return cand[0]["t"].replace("✓", "").strip() if cand else None

def ui_bottom():
    swipe_up(5)
    nodes = dump_ui()
    if not find_text(nodes, "重置统计"):
        swipe_up(3)
        nodes = dump_ui()
    return nodes

def ui_top():
    swipe_down(6)
    return dump_ui()

def handle_permission_dialog():
    nodes = dump_ui()
    for txt in ["仅在使用中允许", "使用时允许", "While using the app", "Allow", "允许"]:
        n = find_text(nodes, txt)
        if n:
            tap(n["x"], n["y"])
            time.sleep(1.0)
            return True
    return False

def ensure_camera():
    shell(f"am start -n {PKG}/.MainActivity")
    time.sleep(1.8)
    for _ in range(2):
        nodes = ui_top()
        if find_text(nodes, "摄像头未启动") or find_text(nodes, "需要摄像头权限"):
            btn = find_text(nodes, "启动摄像头") or find_text(nodes, "授予摄像头权限")
            if btn:
                tap(btn["x"], btn["y"])
                time.sleep(2.0)
                handle_permission_dialog()
                time.sleep(2.0)
        nodes = ui_top()
        ok = find_text(nodes, "运行中") is not None and find_text(nodes, "摄像头未启动") is None
        if ok:
            return True
    return False



def prepare_fresh():
    shell(f"am force-stop {PKG}")
    time.sleep(1.0)
    return ensure_camera()

def get_cpu_percent(pid, wait_s=2.0):
    def ticks():
        s = shell(f"cat /proc/{pid}/stat")
        parts = s.split()
        return int(parts[13]) + int(parts[14])
    try:
        t1 = ticks(); w1 = time.time()
        time.sleep(wait_s)
        t2 = ticks(); w2 = time.time()
        return (t2 - t1) / 100.0 / (w2 - w1) * 100.0
    except Exception:
        return None

def main_pid():
    out = shell(f"pidof {PKG}").strip()
    return out.split()[0] if out else ""

def pss_kb():
    out = shell(f"dumpsys meminfo {PKG}")
    m = re.search(r"^\s*TOTAL\s+(\d+)", out, re.M)
    return int(m.group(1)) if m else None

STAGE_LABELS = ["排队等待", "预处理(工作线程)", "检测", "活体(含预处理)", "活体模型", "特征提取", "总耗时(含排队)", "UI 回传"]

def collect_bottom(nodes):
    snap = {}
    for lbl in ["有效分析 FPS", "主进程 CPU", "UI 卡顿", "最近 UI 回传"]:
        snap[lbl] = value_right(nodes, lbl)
    for lbl in STAGE_LABELS:
        snap[lbl] = value_below(nodes, lbl)
    for lbl in ["推理线程数", "Semaphore 许可数", "背压 / 排队模式"]:
        snap[lbl + " 选中"] = selected_in(nodes, lbl)
    return snap

def collect_top(nodes):
    snap = {}
    for lbl in ["可用许可", "在途 / 完成 / 丢弃", "进入任务数", "推理线程池", "进程内存", "IPC 请求", "IPC 平均时延", "服务连接"]:
        snap[lbl] = value_right(nodes, lbl)
    return snap

def set_config(threads, permits, mode, nodes):
    targets = [("推理线程数", str(threads)), ("Semaphore 许可数", str(permits)),
               ("背压 / 排队模式", "有界并发" if mode == "bounded" else "无界队列")]
    labels = [t[0] for t in targets]
    for attempt in range(3):
        for label, opt in targets:
            btns = find_buttons(nodes, label, {opt})
            if opt not in btns:
                nodes = ui_bottom()
                btns = find_buttons(nodes, label, {opt})
            if opt in btns:
                tap(*btns[opt])
                time.sleep(0.3)
        nodes = dump_ui()
        sel = {lbl: selected_in(nodes, lbl) for lbl in labels}
        want = {lbl: opt for lbl, opt in targets}
        if sel == want:
            return True, nodes
    return False, nodes

def run_case(cfg):
    nodes = ui_bottom()
    ok, nodes = set_config(cfg["threads"], cfg["permits"], cfg["mode"], nodes)
    if not ok:
        raise RuntimeError("config not applied: " + json.dumps({l: selected_in(nodes, l) for l in ["推理线程数", "Semaphore 许可数", "背压 / 排队模式"]}, ensure_ascii=False))
    reset = find_text(nodes, "重置统计")
    export = find_text(nodes, "导出 CSV")
    if not reset or not export:
        nodes = ui_bottom(); reset = find_text(nodes, "重置统计"); export = find_text(nodes, "导出 CSV")
    old_csv = shell(f"ls -t {CSV_DIR} | head -1").strip()
    tap(reset["x"], reset["y"])
    time.sleep(0.9)
    cfg_state = {l: selected_in(nodes, l) for l in ["推理线程数", "Semaphore 许可数", "背压 / 排队模式"]}

    dur = cfg["dur"]
    t0 = time.time()
    pid = main_pid()
    cpu = None
    cpu_at = dur * 0.55
    while time.time() - t0 < dur:
        if time.time() - t0 >= cpu_at and cpu is None:
            cpu = get_cpu_percent(pid, 2.0)
        time.sleep(0.2)

    # 统计数字变化会让面板行数变化，按钮位置会漂移；导出前重新滚到底并定位
    export = None
    for _ in range(3):
        nodes = ui_bottom()
        export = find_text(nodes, "导出 CSV")
        if export:
            break
    if not export:
        raise RuntimeError("export button not found")
    tap(export["x"], export["y"])
    names = ""
    for _ in range(20):
        time.sleep(0.6)
        cur = shell(f"ls -t {CSV_DIR} | head -1").strip()
        if cur and cur != old_csv:
            names = cur
            break
    if not names:
        raise RuntimeError("no new csv file")
    csv_local = os.path.join(OUT, cfg["name"] + ".csv")
    adb("pull", f"{CSV_DIR}/{names}", csv_local, timeout=90)

    bottom = dump_ui()
    if not find_text(bottom, "有效分析 FPS"):
        bottom = ui_bottom()
    snapA = collect_bottom(bottom)

    top = None
    for _ in range(6):
        swipe_down(1)
        n2 = dump_ui()
        if find_text(n2, "可用许可") and find_text(n2, "进程内存"):
            top = n2
            break
    if top is None:
        top = n2
    snapB = collect_top(top)

    mem = pss_kb()
    ui_bottom()

    rec = dict(cfg)
    rec.update({"csv_file": names, "csv_local": csv_local, "cpu_percent_proc": round(cpu, 1) if cpu else None,
                "pss_kb": mem, "cfg_state": cfg_state, "snapA": snapA, "snapB": snapB, "t0": t0})
    return rec

if __name__ == "__main__":
    import sys
    mode = sys.argv[1] if len(sys.argv) > 1 else "full"
    shell("svc power stayon true")
    shell("settings put system screen_off_timeout 1800000")
    shell("input keyevent KEYCODE_WAKEUP")
    print("camera_running", ensure_camera(), flush=True)

    if mode == "quick":
        plan = [
            dict(name="q_thread1_perm4", exp="thread", threads=1, permits=4, mode="bounded", dur=10, rep=1),
            dict(name="q_thread2_perm4", exp="thread", threads=2, permits=4, mode="bounded", dur=10, rep=1),
            dict(name="q_thread4_perm4", exp="thread", threads=4, permits=4, mode="bounded", dur=10, rep=1),
            dict(name="q_thread1_perm1", exp="queue", threads=1, permits=1, mode="bounded", dur=10, rep=1),
            dict(name="q_thread1_perm2", exp="queue", threads=1, permits=2, mode="bounded", dur=10, rep=1),
            dict(name="q_thread1_unbounded", exp="queue", threads=1, permits=1, mode="unbounded", dur=8, rep=1),
        ]
        results = []
        ensure_camera()
        for cfg in plan:
            print("RUN", cfg["name"], flush=True)
            last_err = None
            for attempt in range(3):
                try:
                    if attempt > 0:
                        prepare_fresh()
                    rec = run_case(cfg)
                    results.append(rec)
                    open(os.path.join(OUT, "results_quick.json"), "w", encoding="utf-8").write(json.dumps(results, ensure_ascii=False, indent=1))
                    print("OK", cfg["name"], rec["cfg_state"].get("推理线程数"), rec["cfg_state"].get("Semaphore 许可数"), rec["cfg_state"].get("背压 / 排队模式"), rec["snapA"].get("有效分析 FPS"), rec["snapA"].get("主进程 CPU"), flush=True)
                    break
                except Exception as ex:
                    last_err = repr(ex)
                    print("FAIL", cfg["name"], last_err, flush=True)
                    time.sleep(2)
            else:
                print("GIVEUP", cfg["name"], last_err, flush=True)
        print("DONE", len(results), flush=True)
        sys.exit(0)

    if mode == "test":
        cfg = dict(name="test_bounded_t1_p1", exp="test", threads=1, permits=1, mode="bounded", dur=5, rep=0)
        rec = run_case(cfg)
        print(json.dumps(rec, ensure_ascii=False, indent=1), flush=True)
        sys.exit(0)

    results = []
    if os.path.exists(RESULTS):
        try:
            results = json.load(open(RESULTS, encoding="utf-8"))
        except Exception:
            results = []
    plan = []
    for rep in (1, 2, 3):
        for t in (1, 2, 4):
            plan.append(dict(name=f"exp1_thread{t}_rep{rep}", exp="thread", threads=t, permits=4, mode="bounded", dur=30, rep=rep))
        for p in (1, 2, 4):
            plan.append(dict(name=f"exp2_perm{p}_rep{rep}", exp="queue", threads=1, permits=p, mode="bounded", dur=30, rep=rep))
        plan.append(dict(name=f"exp2_unbounded_rep{rep}", exp="queue", threads=1, permits=1, mode="unbounded", dur=8, rep=rep))

    for cfg in plan:
        if any(r.get("name") == cfg["name"] for r in results):
            continue
        print("RUN", cfg["name"], flush=True)
        last_err = None
        for attempt in range(2):
            try:
                if not prepare_fresh():
                    raise RuntimeError("camera not running")
                rec = run_case(cfg)
                results.append(rec)
                open(RESULTS, "w", encoding="utf-8").write(json.dumps(results, ensure_ascii=False, indent=1))
                print("OK", cfg["name"], rec["cfg_state"], rec["snapA"].get("有效分析 FPS"), rec["snapA"].get("主进程 CPU"), flush=True)
                break
            except Exception as ex:
                last_err = repr(ex)
                print("FAIL", cfg["name"], last_err, flush=True)
                time.sleep(2)
        else:
            print("GIVEUP", cfg["name"], last_err, flush=True)
    print("DONE", len(results), flush=True)
