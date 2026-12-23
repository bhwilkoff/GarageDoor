# GarageDoor: Agent Project Context

Read `docs/AGENT-RULES.md` before you change anything: it is the method every app shares, and it is edited only in the template. Claude Code and Gemini CLI load it with this file; other agents must open it. This file holds only what is true of GarageDoor.

A small personal utility: open, close, and see the state of a myQ
(Chamberlain) garage door from the iPhone lock screen. It is a
lightweight copy of UniversalAppTemplate, kept to the skills and docs
this job needs. The template stays the home of the full method.

**Route**: the official myQ Android app on an always-on Pixel, driven
by our own on-device agent that appears in Apple Home as a garage door
(Decision 004). Constraint: $0, no new hardware, no paid services.

## Why we build

Every feature in this app is built in service of human learning and
growth, not to replace thinking, but to deepen it. At each decision
point, ask: does this design invite the user to engage more fully,
think more critically, or connect more meaningfully? If a feature
makes a person more passive, reconsider it. If it opens a door to
curiosity or collaboration, prioritize it. The goal is never a slick
product. It is a tool that makes someone more human.

For a utility this size the test is mostly about honesty and control:
the door's real state is always visible, nothing moves the door that the
owner did not ask for, and a failure says so plainly. **Before
implementing any feature**, invoke `learning-orientation-design`.

This is **human-shaped software**: it takes the mechanical
work off people's hands and leaves them the deciding. Every round makes
three moves: **write** (values, features, and feedback live here),
**play** (the owner uses what you built on their real phone; you are
never the tester), **publish** (it goes onto the owner's phone and into
daily use, and that use drives the next round).

## Why and who (the owner's words)

> "It is just for me. I'd love for the other members of my family to be
> able to use it if possible, but that isn't a requirement right now. I
> just need a reliable way to open and close my garage door from my lock
> screen."

## What this app does

**Goal**: one tap from the iPhone lock screen (a Control, a lock-screen
widget, a Shortcut, or Siri) opens or closes the garage door, and the
door's current state is visible before and after.

**Platforms**: the iPhone is the target. Lock-screen and Control Center
controls exist only in native iOS (WidgetKit `ControlWidget`, iOS 18+,
backed by App Intents), so the iOS app is expected to be where the real
work lands. The web shell stays for a status page or a Shortcut-callable
endpoint if the chosen route needs one. The owner decides the platform
set once the route is chosen; record it in DECISIONS.md.

**The hard constraint**: myQ has no public API, and Chamberlain has
blocked unofficial clients before (late 2023). Any route that leans on
myQ's cloud is presumed revocable (Decision 002). The route decision is
the first open question in SCRATCHPAD.md.

## Where each platform's rules live

- `docs/platforms/apple.md`: any Swift work; `project.yml` and XcodeGen.
- `docs/platforms/web.md`: any web work.
- `docs/platforms/design-system.md`: changing the look on either platform.

## Rules true only here

- **All network calls through one shared client** (`js/api.js`, the Swift
  `APIClient` actor), never from views, widgets, or intents.
- **Secrets:** myQ, IFTTT, or any account credential or token lives in the
  iOS Keychain (shared with the widget extension through an access group)
  or a server's secret store. Never in `UserDefaults`, a plist, or a
  committed file. The owner keeps no keys: values move only through
  `tools/secrets.sh`. *Check: `tools/test_no_secrets.py`.*
- **The door never moves without an explicit tap or spoken request.** No
  automation that opens it on its own (location, schedule) unless the owner
  asks for it by name and DECISIONS.md records it.
- **Testing against the real door moves a real door.** Never trigger open
  or close without the owner's go-ahead for that run. Prefer a read-only
  status call or a stub client until the owner is standing there.
- **Show the state you know, and when you learned it.** A stale or unknown
  door state is shown as such, never as closed.
- **Widgets and Controls run in a separate process** with tight time and
  memory budgets. Keychain, App Groups, and the lock screen need a
  real-iPhone check before "done", and only the owner can confirm the door
  moved.
- **Look:** `design-tokens.json`, then `node tools/design_tokens.mjs`;
  `node tools/test_design_tokens.mjs` checks it. "Open" and "closed" use
  semantic colors, never brand ones.
- **Versions:** `AppVersion.xcconfig` (`tools/test_version_contract.py`).
  Identity is set once with `tools/set_app_identity.py`.
- **Zero ongoing cost unless the owner says otherwise.** A route that needs
  a paid subscription is the owner's call, stated with its price before it
  is built. *No check yet.*
- **Ask the owner only** which route to the door, what may cost money, and
  anything that moves the door.

## Before you work

`docs/AGENT-NOTES.md` has which skill fits which job, the debugging steps
for this app's layers, and the design tokens in full.

## Current state

`SCRATCHPAD.md`: active milestone and open questions. `DECISIONS.md`:
architecture decisions. `PARITY.md`: what exists on web and iOS. This file
stays under 8,000 bytes and repeats nothing from `docs/AGENT-RULES.md`
(`tools/test_agent_rules.py`).
