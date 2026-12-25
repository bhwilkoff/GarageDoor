#!/usr/bin/env python3
"""The iPhone/iPad deployment floor has not drifted above the one the app chose.

A floor is chosen by the HARDWARE it buys — measured by test-building at each
candidate floor, not by adoption share — and raising it cuts devices off with
no error anywhere: the store simply stops offering the app to them. (iOS 26
dropped the iPhone XS, XS Max and XR; iOS 18 still runs on them, and on every
phone iOS 17 does.) This holds the choice in CI.

Reads every IPHONEOS_DEPLOYMENT_TARGET in the adopting app's .xcodeproj and
xcconfig files, skipping build configurations that are tvOS- or macOS-only
(a Top Shelf extension's IPHONEOS setting is not a floor) and app extension
targets: an extension with a higher floor than its app cuts no device off, the
older iOS just does not load it (the Wallet delivery extension needs iOS 26).

Config (env):
  IOS_MAX_FLOOR   highest allowed major version (default 18)

No Xcode project yet (a fresh template) -> a clear note and exit 0.
Run: python3 tools/test_ios_floor.py
"""
import os
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
MAX_MAJOR = int(os.environ.get("IOS_MAX_FLOOR", "18"))
SKIP_DIRS = {".git", "build", "DerivedData", "node_modules", "android", "windows", "Pods"}
KEY = "IPHONEOS_DEPLOYMENT_TARGET"


def sources():
    """Every project file and xcconfig within two levels of the repo root."""
    out = []
    for pattern in ("*.xcodeproj/project.pbxproj", "*/*.xcodeproj/project.pbxproj",
                    "*.xcconfig", "*/*.xcconfig"):
        for p in ROOT.glob(pattern):
            if not SKIP_DIRS.intersection(p.relative_to(ROOT).parts):
                out.append(p)
    return sorted(set(out))


def ios_config(body: str) -> bool:
    """Is this build configuration one that ships to iPhone/iPad?"""
    plats = re.search(r'SUPPORTED_PLATFORMS = "?([^;"]+)"?;', body)
    if plats:
        return "iphoneos" in plats.group(1)
    sdk = re.search(r"SDKROOT = (\w+);", body)
    # `auto` is a universal (multi-destination) config, which includes iOS.
    return not sdk or sdk.group(1) in ("iphoneos", "auto")


def extension_configs(text: str) -> set:
    """IDs of the build configurations that belong to app extension targets."""
    lists = dict(re.findall(r"(\w+) /\*[^*]*\*/ = \{\s*isa = XCConfigurationList;\s*"
                            r"buildConfigurations = \((.*?)\);", text, re.S))
    out = set()
    for body in re.findall(r"isa = PBXNativeTarget;(.*?)\n\t\t\};", text, re.S):
        kind = re.search(r'productType = "([^"]+)";', body)
        owner = re.search(r"buildConfigurationList = (\w+)", body)
        if kind and owner and re.search(r"app-extension|extensionkit-extension", kind.group(1)):
            out.update(re.findall(r"(\w+) /\*", lists.get(owner.group(1), "")))
    return out


def floors(text: str) -> list:
    configs = re.findall(r"(?:(\w+) /\*[^*]*\*/ = \{\s*)?isa = XCBuildConfiguration;(.*?)\n\t\t\};",
                         text, re.S)
    if not configs:                                    # an xcconfig
        return [float(v) for v in re.findall(rf"^\s*{KEY}\s*=\s*([0-9.]+)", text, re.M)]
    out = []
    extensions = extension_configs(text)
    for ident, body in configs:
        m = re.search(rf"{KEY} = ([0-9.]+);", body)
        if m and ios_config(body) and ident not in extensions:
            out.append(float(m.group(1)))
    return out


def ok(values) -> bool:
    return bool(values) and all(v < MAX_MAJOR + 1 for v in values)


fails = 0


def check(name, cond):
    global fails
    print(("PASS " if cond else "FAIL ") + name)
    fails += not cond


cfg = (lambda t, extra="": f"isa = XCBuildConfiguration;\n {extra}"
       f"{KEY} = {t};\n\t\t}};")
check(f"control: a target at {MAX_MAJOR + 8}.0 is refused",
      not ok(floors(cfg(f"{MAX_MAJOR}.0") + "\n" + cfg(f"{MAX_MAJOR + 8}.0"))))
check("control: no targets at all is refused", not ok(floors("")))
check("control: a tvOS-only extension's IPHONEOS setting is not a floor",
      ok(floors(cfg(f"{MAX_MAJOR}.0") + "\n"
                + cfg("99.0", 'SUPPORTED_PLATFORMS = "appletvos appletvsimulator";\n '))))
check("control: a universal (SDKROOT = auto) config's floor is read",
      floors(cfg("17.0", "SDKROOT = auto;\n ")) == [17.0])


def project(app, extension, kind="com.apple.product-type.extensionkit-extension"):
    """A two-target project.pbxproj, cut to the lines this test reads."""
    out = ""
    for n, (product, floor) in enumerate((("com.apple.product-type.application", app), (kind, extension))):
        out += (f"\t\tT{n} /* t */ = {{\n\t\t\tisa = PBXNativeTarget;\n"
                f"\t\t\tbuildConfigurationList = L{n} /* list */;\n"
                f"\t\t\tproductType = \"{product}\";\n\t\t}};\n"
                f"\t\tL{n} /* list */ = {{\n\t\t\tisa = XCConfigurationList;\n"
                f"\t\t\tbuildConfigurations = (\n\t\t\t\tC{n} /* Release */,\n\t\t\t);\n\t\t}};\n"
                f"\t\tC{n} /* Release */ = {{\n\t\t\tisa = XCBuildConfiguration;\n"
                f"\t\t\t{KEY} = {floor};\n\t\t}};\n")
    return out


newer, chosen = f"{MAX_MAJOR + 8}.0", f"{MAX_MAJOR}.0"
check("control: an app extension's higher floor is not the app's floor",
      floors(project(chosen, newer)) == [float(MAX_MAJOR)])
check("control: an iMessage extension's higher floor is not the app's floor",
      floors(project(chosen, newer, "com.apple.product-type.app-extension.messages")) == [float(MAX_MAJOR)])
check("control: an app above the floor is refused whatever its extension says",
      not ok(floors(project(newer, chosen))))
check("control: a second target that is not an extension is still held",
      not ok(floors(project(chosen, newer, "com.apple.product-type.framework"))))
check("control: an xcconfig floor is read", floors(f"{KEY} = 17.0\n") == [17.0])

files = sources()
projects = [p for p in files if p.suffix == ".pbxproj"]
if not projects:
    print(f"NOTE no .xcodeproj in {ROOT.name} yet — nothing to hold (this test "
          f"starts enforcing once the Apple app exists)")
    sys.exit(1 if fails else 0)

found = {str(p.relative_to(ROOT)): floors(p.read_text()) for p in files}
values = [v for vs in found.values() for v in vs]
if not values and "ios" not in os.environ.get("APP_STORE_PLATFORMS", "ios"):
    print("NOTE this app does not ship iOS (APP_STORE_PLATFORMS) — nothing to hold")
    sys.exit(1 if fails else 0)
check(f"every iOS deployment target is {MAX_MAJOR}.x or lower "
      f"({ {k: sorted(set(v)) for k, v in found.items() if v} })", ok(values))
sys.exit(1 if fails else 0)
