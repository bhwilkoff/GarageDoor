#!/usr/bin/env python3
"""One spelling locale in everything a person reads on a screen.

WHY THIS IS MECHANICAL. In Archive Watch the owner found "programme" on a
label and assumed there was already a rule. There was not, so the words had
been drifting for as long as anyone had been writing them. A rule written
down and checked by nobody drifts again; this check is the part that does not.

This template's locale is US English. Change BRITISH below (or invert it) if
your app's locale differs; the point is ONE locale, linted.

WHAT IT CHECKS: string literals, on every platform, in the files a person's
eyes reach. Not comments and not design docs: a red suite over a comment
teaches people to ignore the suite.

WHAT IT ALLOWS: strings that match somebody else's data (search keywords that
must match either spelling), and framework identifiers. Each exception in
ALLOWED carries its reason.

    python3 tools/test_us_english.py
"""
import re, sys, pathlib, tempfile

ROOT = pathlib.Path(__file__).resolve().parent.parent

# British -> American, for words this project has actually produced. Kept
# small on purpose: a giant list from the internet fires on things like
# "practise"/"practice" where both spellings are correct in some sense, and a
# check that cries wolf is a check people disable.
BRITISH = {
    "programme": "program", "colour": "color", "behaviour": "behavior",
    "theatre": "theater",
    "centred": "centered", "licence": "license", "favourite": "favorite",
    "cancelled": "canceled", "cancelling": "canceling",
    "normalise": "normalize", "normalised": "normalized", "normalising": "normalizing",
    "synchronise": "synchronize", "synchronised": "synchronized",
    "organise": "organize", "organised": "organized",
    "recognise": "recognize", "recognised": "recognized",
    "authorise": "authorize", "authorised": "authorized", "authorisation": "authorization",
    "minimise": "minimize", "optimise": "optimize", "customise": "customize",
    "summarise": "summarize", "realise": "realize", "prioritise": "prioritize",
    "travelled": "traveled", "labelled": "labeled", "signalled": "signaled",
    "catalogue": "catalog", "whilst": "while", "amongst": "among",
    "apologise": "apologize", "analyse": "analyze",
    "initialise": "initialize", "initialised": "initialized", "initialising": "initializing",
}
WORD = re.compile(r"\b(" + "|".join(sorted(BRITISH, key=len, reverse=True)) + r")\b", re.I)

# Files whose string literals a person reads. Deliberately NOT everything:
# harness output and test names are read by us, not by them.
TARGETS = [
    ("swift", "apple/**/*.swift"),
    ("kotlin", "android/app/src/main/java/**/*.kt"),
    ("android-xml", "android/app/src/main/res/values/*.xml"),
    ("web", "*.html"),
    ("web-js", "js/*.js"),
    ("pulse", "pulse/*.js"),
    ("windows", "windows/AppName.App/**/*.axaml"),
    ("windows-cs", "windows/AppName.App/**/*.cs"),
    ("brightscript", "roku/components/**/*.brs"),
]

# THE EXCEPTIONS, each with the reason it exists. A bare list of allowed
# strings is how a real defect gets added to an allowlist by somebody in a
# hurry; a reason makes that awkward.
ALLOWED = [
    # ('"colour"', "why this string must keep the other spelling"),
]

STRING = re.compile(r'"(?:[^"\\\n]|\\.)*"')
COMMENT_START = ("//", "///", "*", "<!--", "#")
# A script is read whole: it has three quotes, a template literal spans lines,
# and `${ }` inside one holds code that may hold more strings. Comments and
# regex literals are matched only so that a quote inside one opens nothing.
JS_CODE = re.compile(
    r"""(?P<skip>//[^\n]*|/\*.*?\*/)"""
    r"""|(?P<text>"(?:[^"\\\n]|\\.)*"|'(?:[^'\\\n]|\\.)*')"""
    r"""|(?P<mark>[`{}/])""", re.S)
JS_CHUNK = re.compile(r"(?:[^`\\$]|\\.|\$(?!\{))*", re.S)    # template text
JS_REGEX = re.compile(r"/(?:\\.|\[(?:\\.|[^\]\\\n])*\]|[^/\\\n\[])+/")
# A slash after one of these (or at the start) opens a regex, not a division.
JS_BEFORE_REGEX = re.compile(r"(?:^|[-(,=:\[!&|?{};+*%<>~^]|\b(?:return|typeof|case))\s*\Z")


def script_strings(src):
    """(offset, text) for every string and every run of template text."""
    open_braces = []                    # True where the brace is a `${`
    pos, in_template = 0, False
    while pos < len(src):
        if in_template:
            chunk = JS_CHUNK.match(src, pos)
            yield pos, chunk.group(0)
            pos = chunk.end()
            if src.startswith("${", pos):
                open_braces.append(True)
                pos += 2
            else:
                pos += 1
            in_template = False
            continue
        m = JS_CODE.search(src, pos)
        if not m:
            return
        pos = m.end()
        mark = m.group("mark")
        if m.group("text"):
            yield m.start(), m.group("text")
        elif mark == "`":
            in_template = True
        elif mark == "{":
            open_braces.append(False)
        elif mark == "}":
            in_template = bool(open_braces) and open_braces.pop()
        elif mark == "/" and JS_BEFORE_REGEX.search(src[max(0, m.start() - 40):m.start()]):
            regex = JS_REGEX.match(src, m.start())
            pos = regex.end() if regex else pos


def script_literals(src):
    lines = src.split("\n")
    for start, text in script_strings(src):
        first = src.count("\n", 0, start) + 1
        for i, part in enumerate(text.split("\n"), first):
            yield i, part, lines[i - 1]


def literals(path):
    src = path.read_text(errors="ignore")
    if path.suffix == ".js":
        yield from script_literals(src)
        return
    # In BrightScript an apostrophe starts a comment.
    comment = COMMENT_START + ("'",) if path.suffix == ".brs" else COMMENT_START
    for i, line in enumerate(src.split("\n"), 1):
        st = line.lstrip()
        if st.startswith(comment):
            continue
        if path.suffix in (".html", ".xml"):
            # Prose in markup is the text between tags, not a quoted literal.
            text = re.sub(r"<[^>]+>", " ", line)
            yield i, text, line
        else:
            for m in STRING.finditer(line):
                yield i, m.group(0), line


def main():
    failures = []
    checked = 0
    for label, pattern in TARGETS:
        for path in ROOT.glob(pattern):
            if "build/" in str(path) or "/Tests/" in str(path) or path.name.endswith(".test.js"):
                continue
            for lineno, text, raw in literals(path):
                checked += 1
                for m in WORD.finditer(text):
                    word = m.group(0)
                    if any(a[0].strip('"').lower() == word.lower()
                           and a[0] in raw for a in ALLOWED):
                        continue
                    rel = path.relative_to(ROOT)
                    failures.append((f"{rel}:{lineno}", word,
                                     BRITISH[word.lower()], text.strip()[:90]))

    # NEGATIVE CONTROL. Every assertion above is a regex over files found by a
    # glob, and a glob that matches nothing passes silently — which is how a
    # check goes green for a year while checking nothing.
    if checked < 50:
        print(f"FAIL: only {checked} strings were examined — the globs are "
              f"matching almost nothing, so this check proves nothing.")
        return 1
    probe = "the programme is a colour behaviour"
    if len(WORD.findall(probe)) != 3:
        print("FAIL: control — the matcher does not find known British spellings.")
        return 1
    planted = ("// don't read the colour\n"
               "a('the colour'); b(\"a behaviour\"); s.replace(/'/g, '')\n"
               "c(`one\n${x} programme`)  // a theatre\n"
               "d(`a ${y ? `the licence` : ''} ${z.map(v => `<li>${v} whilst</li>`)}`)\n"
               "e = s => /'/.test(s); f('catalogue')")
    with tempfile.TemporaryDirectory() as tmp:
        script = pathlib.Path(tmp, "planted.js")
        script.write_text(planted)
        read = [(i, w) for i, text, _ in literals(script) for w in WORD.findall(text)]
    if read != [(2, "colour"), (2, "behaviour"), (4, "programme"),
                (5, "licence"), (5, "whilst"), (6, "catalogue")]:
        print(f"FAIL: control — a script's strings in all three quotes, and only "
              f"its strings, must be read: {read}")
        return 1
    print(f"  ok   control — {checked} strings examined; the matcher finds "
          f"{len(WORD.findall(probe))} of 3 planted spellings")

    if failures:
        print(f"\nFAIL: {len(failures)} British spelling(s) in text a person reads:\n")
        for where, got, want, ctx in failures:
            print(f"  {where}\n      '{got}' -> '{want}'   {ctx}")
        print("\n  AGENTS.md: one spelling locale, linted. If a string must")
        print("  keep a British spelling because it matches somebody else's data,")
        print("  add it to ALLOWED in this file WITH THE REASON.")
        return 1

    print("PASS: every user-facing string is US English")
    return 0


if __name__ == "__main__":
    sys.exit(main())
