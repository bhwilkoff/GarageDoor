#!/usr/bin/env python3
"""Copy the site's files, and only those, into a folder to publish. Decision 017.

    python3 tools/stage_site.py _site     stage it
    python3 tools/stage_site.py --check   stage it nowhere that stays, and say what is wrong

Fails when the page asks for a file that would not be published, when a template's words are still on it,
or when its download is not the file the release workflow uploads.
"""
import re
import shutil
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
FILES = ["index.html", "manifest.json", "css/styles.css", "assets/icon.svg", "assets/apple-touch-icon.png",
         "assets/og.png", "assets/download-qr.svg"]
HOME = "https://bhwilkoff.github.io/GarageDoor/"
LEFTOVER = re.compile(r"App Name|AppName|Your tagline|example\.com", re.I)


def problems(site):
    found = []
    page = (site / "index.html").read_text()
    asked = re.findall(r'\b(?:href|src|content)="([^"#][^"]*)"', page)
    asked += [i["src"] for i in __import__("json").loads((site / "manifest.json").read_text())["icons"]]
    asked += re.findall(r"url\(([^)#]+)\)", (site / "css/styles.css").read_text())
    for link in asked:
        link = link.strip("'\"").removeprefix(HOME)
        if re.search(r"\.\w{2,5}$", link) and "://" not in link and " " not in link and not (site / link).is_file():
            found.append(f"the page asks for {link}, which is not published")
    for name in ("index.html", "manifest.json"):
        for word in LEFTOVER.findall((site / name).read_text()):
            found.append(f'{name} still says "{word}"')
    apk = re.search(r"releases/latest/download/([\w.-]+)", page)
    if not apk or apk[1] not in (ROOT / ".github/workflows/android-release.yml").read_text():
        found.append("the download is not the file android-release.yml uploads")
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
