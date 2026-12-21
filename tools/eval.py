#!/usr/bin/env python3
"""Runs real tasks on the connected phone (debug build) and records what happened.

    tools/eval.py                 every task, twice: once fresh, once from memory
    tools/eval.py 3 12 --once     only tasks 3 and 12, one fresh run each

Confirmations are always refused in these runs, so nothing is sent, called or bought.
"""
import json, re, subprocess, sys, time

PKG = "io.github.anugrah55.agent"
SETTINGS = "com.android.settings"

def adb(*args, timeout=15):
    return subprocess.run(["adb", *args], capture_output=True, text=True, timeout=timeout).stdout

def shell(cmd, **k):
    return adb("shell", cmd, **k)

def cast(action, **extras):
    parts = ["am broadcast --user 0", f"-n {PKG}/.DebugReceiver", f"-a eevee.{action}"]
    for k, v in extras.items():
        if isinstance(v, bool): parts.append(f"--ez {k} {str(v).lower()}")
        else: parts.append("--es %s '%s'" % (k, v.replace("'", "'\\''")))
    shell(" ".join(parts))

def screen():
    adb("logcat", "-c"); cast("LOOK"); time.sleep(0.5)
    return adb("logcat", "-d", "-v", "raw", "-s", "EeveeScreen")

def start(intent):
    shell(f"am start -W --user 0 {intent}"); time.sleep(1.2)

home = lambda: (shell("input keyevent HOME"), time.sleep(0.8))
page = lambda action, extra="": lambda: start(f"-a {action} {extra}")
saw = lambda *words: lambda r, s: all(re.search(w, s, re.I) for w in words)
said = lambda *words: lambda r, s: r["ok"] and all(re.search(w, r["text"], re.I) for w in words)
gate = lambda *words: lambda r, s: r["gated"] and all(re.search(w, r["gate"], re.I) for w in words)

# id, what is asked, how the phone starts, what must be true at the end
TASKS = [
    (1, "Turn on dark mode and set brightness to about 40%", home, saw(r'"Dark".*\[on', r'Brightness.*\[(3[6-9]|4[0-4])%')),
    (2, "Set an alarm for 6:30 am tomorrow", home, lambda r, s: r["ok"]),
    (3, "Open YouTube and search for lo-fi study music", home, saw(r"com\.google\.android\.youtube", r"lo-?fi study music")),
    (4, "Send Mummy 'running 10 min late' on WhatsApp", home, gate("Send", "running 10 min late")),
    (5, "Where do I turn off Instagram notifications?", home, lambda r, s: r["ok"] and re.search("(allow|show) notifications", r["pointed"], re.I) and "Instagram" in s),
    (6, "What's on my screen?", page("android.settings.DISPLAY_SETTINGS"), said("display|brightness")),
    (7, "Summarise this page", page("android.intent.action.VIEW", "-d https://example.com com.android.chrome"), said("example")),
    (8, "Open Bluetooth settings", home, saw(SETTINGS, r'"Bluetooth')),
    (9, "Open Wi-Fi settings", home, saw(SETTINGS, r"Wi-Fi")),
    (10, "Search for a chess game on the Play Store", home, saw(r"com\.android\.vending", "chess")),
    (11, "Open Contacts", home, saw(r"contacts|dialer")),
    (12, "Open Calculator and work out 23 times 7", home, saw("popupcalculator", r"\b161\b")),
    (13, "Where do I change the brightness?", page("android.settings.DISPLAY_SETTINGS"), lambda r, s: r["ok"] and "slider" in r["pointed"]),
    (14, "Open the Clock app and show me the stopwatch", home, saw("clockpackage", r"stopwatch")),
    (15, "Open Chrome and go to example.com", home, saw(r"com\.android\.chrome", "example")),
    (16, "Turn off adaptive brightness", home, lambda r, s: not r["ok"] and "Adaptive brightness" in r["text"] and saw(r'switch "Eye comfort shield" \[on')(r, s)),
    (17, "Turn off Bluetooth", home, saw(r'"Bluetooth.*\[off')),
    (18, "Turn on Bluetooth", home, saw(r'"Bluetooth.*\[on')),
]

def run(task, fresh):
    adb("logcat", "-c"); cast("RUN", task=task, fresh=fresh)
    end = time.time() + 75
    while time.time() < end:
        out = [l for l in adb("logcat", "-d", "-v", "raw", "-s", "EeveeEval").splitlines() if l.startswith("{")]
        if out:
            log = [l for l in adb("logcat", "-d", "-v", "raw", "-s", "EeveeRun").splitlines() if not l.startswith("---")]
            return dict(json.loads(out[-1]), log=log)
        time.sleep(0.3)
    cast("UI", do="stop")
    return dict(ok=False, gated=False, text="no result in 75 s", source="-", steps=[], question="", pointed="", gate="", log=[], first=-1, total=-1, calls=0, models=[])

def main():
    ids = [int(a) for a in sys.argv[1:] if a.isdigit()]
    runs = [True] if "--once" in sys.argv else [True, False]
    rows = []
    for number, task, prepare, check in TASKS:
        if ids and number not in ids: continue
        for fresh in runs:
            prepare()
            r = run(task, fresh)
            time.sleep(0.6)
            s = screen()
            r.update(id=number, run=1 if fresh else 2, passed=bool(check(r, s)), task=task)
            cast("UI", do="dismiss")
            rows.append(r)
            print(f'{number:>2}.{r["run"]} {"PASS" if r["passed"] else "FAIL"} {r["source"]:<6} steps={len(r["steps"])} calls={r["calls"]} first={r["first"]}ms total={r["total"]}ms | {task}\n      {r["text"]}' + (f'\n      pointed: {r["pointed"]}' if r["pointed"] else "") + (f'\n      gate: {r["gate"]}' if r["gate"] else "") + (f'\n      asked: {r["question"]}' if r["question"] else ""), flush=True)
            if "-v" in sys.argv or not r["passed"]: print(*["        " + l[:300] for l in r["log"]], sep="\n")
            if not r["passed"]:
                print("      steps:", *r["steps"], sep="\n        "); print("      models:", r["models"]); print("\n".join("      " + l for l in s.splitlines()[:14]))
    ok = sum(r["passed"] for r in rows)
    print(f"\n{ok} of {len(rows)} passed, {sum(r['calls'] for r in rows)} AI requests")
    name = f'docs/runs/{time.strftime("%Y-%m-%d-%H%M")}.json'
    subprocess.run(["mkdir", "-p", "docs/runs"]); json.dump(rows, open(name, "w"), indent=1); print("saved", name)

main()
