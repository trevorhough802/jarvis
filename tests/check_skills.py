"""Checks remote/jarvis.json: valid file, and sample commands reach the skill they should.

Run: python3 tests/check_skills.py
Mirrors the app: Parsers.clean() tidies the command, then the first skill with a matching pattern wins.
"""
import json, re, sys, pathlib

ROOT = pathlib.Path(__file__).resolve().parent.parent
skills_file = json.loads((ROOT / "remote/jarvis.json").read_text())
cases = json.loads((ROOT / "tests/skill_routing.json").read_text())

ACTIONS = {"stop", "time", "date", "alarm", "timer", "open_app", "weather", "flashlight", "volume", "switch_model",
           "list_skills", "whats_new", "say", "ask_ai", "open_url", "intent", "media", "battery", "random", "ringer",
           "call", "text", "hang_up", "answer_call", "show_map", "hands", "briefing"}

GREET = re.compile(r"^(hey|hi|yo|sup|ok|okay|hello|so|um|uh|and)[,!. ]+", re.I)
WAKE = re.compile(r"^jarvis[,!. ]*", re.I)
def clean(t):
    t = t.strip()
    for _ in range(3):
        t = WAKE.sub("", GREET.sub("", t)).strip()
    t = re.sub(r"[,.]?\s*jarvis[?!.]*$", "", t, flags=re.I)
    return t.strip().rstrip("?.!").strip()

def java_to_python(p):  # Java/Kotlin named groups (?<q>...) are (?P<q>...) in Python
    return re.sub(r"\(\?<([a-zA-Z]\w*)>", r"(?P<\1>", p)

errors = []
ids = set()
compiled = []
for s in skills_file["skills"]:
    if s["id"] in ids: errors.append("duplicate id " + s["id"])
    ids.add(s["id"])
    if s["action"] not in ACTIONS: errors.append(f"{s['id']}: unknown action {s['action']}")
    pats = []
    for p in s["patterns"]:
        try: pats.append(re.compile(java_to_python(p), re.I))
        except re.error as e: errors.append(f"{s['id']}: bad pattern {p!r}: {e}")
    compiled.append((s, pats))

def route(text):
    for s, pats in compiled:
        for p in pats:
            m = p.search(text)
            if m:
                q = (m.groupdict().get("q") or "").strip().strip(",.?!").strip()
                return s["id"], q or text
    return None, text

passed = 0
for c in cases:
    said, want = c["say"], c["skill"]
    got, q = route(clean(said))
    want_q = c.get("query")
    if got != (want or None) or (want_q is not None and q.lower() != want_q.lower()):
        errors.append(f"{said!r}: expected {want} {('(' + want_q + ')') if want_q else ''}, got {got} ({q})")
    else:
        passed += 1

unused = ids - {c["skill"] for c in cases}
print(f"{len(ids)} skills, version {skills_file['version']}; {passed}/{len(cases)} routing checks passed")
if unused: print("skills without a routing check:", ", ".join(sorted(unused)))
for e in errors: print("FAIL", e)
sys.exit(1 if errors else 0)
