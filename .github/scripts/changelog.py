"""Turn `git log --merges` output into lines like "#7 Run the command when you stop talking"."""
import re, sys

for rec in sys.stdin.read().split("\x1e"):
    rec = rec.strip()
    if not rec:
        continue
    subject, _, body = rec.partition("\x1f")
    m = re.match(r"Merge pull request #(\d+)", subject)
    if not m:
        continue
    title = next((l.strip() for l in body.splitlines() if l.strip()), "")
    print(f"#{m.group(1)} {title}")
