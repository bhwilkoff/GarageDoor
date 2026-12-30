#!/usr/bin/env python3
"""Copy the site's files, and only those, into a folder to publish. Decision 017.

    python3 tools/stage_site.py _site     stage it
    python3 tools/stage_site.py --check   stage it nowhere that stays, and say what is wrong

MEASURES (function): the published page has every file it asks for, no template word, the exact download that
android-release.yml uploads, and README sections that exist behind its links
IF RED (2): hold the merge; someone would meet a missing picture or a dead link
SEEN RED: index.html: `download/garage-agent.apk` -> `download/agent.apk`
"""
import json
import re
import shutil
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
FILES = ["index.html", "manifest.json", "css/styles.css", "assets/icon.svg", "assets/apple-touch-icon.png",
         "assets/og.png", "assets/download-qr.svg"]
HOME = "https://bhwilkoff.github.io/GarageDoor/"
REPO = "https://github.com/bhwilkoff/GarageDoor"
LEFTOVER = re.compile(r"App Name|AppName|Your tagline|example\.com", re.I)


def problems(site):
    found = []
    page = (site / "index.html").read_text()
    asked = re.findall(r'\b(?:href|src|content)="([^"#][^"]*)"', page)
    asked += [i["src"] for i in json.loads((site / "manifest.json").read_text())["icons"]]
    asked += re.findall(r"url\(([^)#]+)\)", (site / "css/styles.css").read_text())
    for link in asked:
        link = link.strip("'\"").removeprefix(HOME).split("?")[0]
        if re.search(r"\.\w{2,5}$", link) and "://" not in link and " " not in link and not (site / link).is_file():
            found.append(f"the page asks for {link}, which is not published")
    for name in ("index.html", "manifest.json"):
        for word in LEFTOVER.findall((site / name).read_text()):
            found.append(f'{name} still says "{word}"')
    named = re.search(r'cp "\$apk" dist/([\w.-]+\.apk)', (ROOT / ".github/workflows/android-release.yml").read_text())
    if not named or f'href="{REPO}/releases/latest/download/{named[1]}"' not in page:
        found.append("the download is not the file android-release.yml uploads")
    sections = {re.sub(r"[^\w -]", "", h.lower()).replace(" ", "-") for h in re.findall(r"^#+ (.+)$", (ROOT / "README.md").read_text(), re.M)}
    for anchor in re.findall(re.escape(REPO) + r'#([^"]+)"', page):
        if anchor not in sections:
            found.append(f"README.md has no section #{anchor}")
    return found


def stage(site):
    for name in FILES:
        (site / name).parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(ROOT / name, site / name)
    return problems(site)


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    if sys.argv[1] == "--check":
        with tempfile.TemporaryDirectory() as tmp:
            wrong = stage(Path(tmp))
    else:
        wrong = stage(Path(sys.argv[1]))
    for line in wrong:
        print(f"::error::{line}")
    if wrong:
        sys.exit(1)
    print(f"{len(FILES)} files, and the page asks for nothing else.")
