# Garage Door: Architecture & Technology Decisions

Entries capture the *why* behind choices, not the *what* (the code
already shows that). Each entry answers: **"what would the next
developer get wrong if they didn't know this?"** Lead with the rule,
follow with `**Why:**` and `**How to apply:**`. Append-only.

Invoke the `architectural-decision-log` skill when adding a new entry.
The full set of template decisions this copy inherits from lives in
UniversalAppTemplate's DECISIONS.md.

---

## 001: A lightweight copy of the template, iOS and web only

*Date: 2026-11-19*

This repository carries only the skills, tools, and docs a lock-screen
garage door control needs: web and iOS shells, the method skills, App
Intents, WidgetKit, ActivityKit, HomeKit, auth and Keychain, networking,
and revocation resilience. Android, macOS, tvOS, Windows, TV, store
submission, CI fleet, and course material were left out on purpose.

**Why**: a small personal utility gets lost in a 150-skill template,
and every unrelated skill is noise an agent has to read past.

**How to apply**: when a need arrives that this copy does not cover,
copy the one skill (or tool) from UniversalAppTemplate and add its row
to the AGENTS.md table. Don't re-add a platform without a decision here.

---

## 002: Every route to the door is presumed revocable

*Date: 2026-11-19 (carried from template Decision 051)*

Whichever service reaches the door (myQ's cloud, IFTTT, a local board),
keep it behind one client seam so it can be swapped without touching
the control, widget, or intents, and design the fallback before the
route is load-bearing.

**Why**: Chamberlain shut out unofficial myQ clients in late 2023, and
apps built on that API stopped working overnight. A garage control that
silently fails is worse than none: someone thinks the door closed.

**How to apply**: `third-party-revocation-resilience`. The intents and
widgets call a `DoorService` protocol in `apple/Core`; each route is one
implementation. A failed command surfaces as an error on the control
and in the app, never as a success.

---

## 003: Debug/state env hooks ship in the app, as production no-ops

*Date: 2026-11-19 (carried from template Decision 018)*

The app honors launch hooks (`APP_START_TAB`, `APP_DIAG=1`) that drive
it to a known screen or turn on diagnostics. All are no-ops in Release.

**Why**: screenshots and debugging both need a known state without a
code change.

**How to apply**: `apple/Core/Store/LaunchDoors.swift` on iOS, query
params on web. A door-moving action is never a launch hook.

---

<!-- Add new entries below this line. Lead with the rule. Number
     sequentially. -->

## 004: Reach the door by driving the official myQ app on a home Pixel

*Date: 2026-11-19*

The door is reached through the genuine myQ Android app, signed in on
the owner's always-on Pixel 8a, operated by our own agent app on the
same phone (an accessibility service reads the state text and taps the
door button; myQ's own notifications add state events). The agent
publishes itself to Apple Home as a garage door, so iOS's lock-screen
control, Siri, widgets, and remote access via the HomePods do the rest.

**Why**: every unofficial myQ client that broke was imitating the app
(spoofed identity, extracted App Check tokens), which Chamberlain can
revoke at will; the real app on a real phone is the one client they
cannot block without blocking customers. The owner ruled out buying
hardware (ratgdo) or paying for services: "We are not going to buy any
new hardware or pay for any services." The Pixel and the HomePods were
already in the house.

**How to apply**: the read-only spike (2026-11-19, myQ 5.324.0) found
stable ids: `device_name`, `device_status` ("Closed for 23 hours"), and
the button as content-desc "device state icon". Match on those, never
on screen coordinates. Turn off auto-update for myQ on the Pixel and
re-run the selector check before accepting a new version. The Pixel is
also used for app testing, so the agent brings myQ forward only for a
command or status check and then returns to the previous app. Any
unreadable screen (signed out, update prompt, unknown layout) reports
the door as unknown, never closed. Fallback channel if Apple Home fails:
a free Cloudflare Worker relay plus our own ControlWidget, behind the
same agent. The agent's Android project lives in `android-agent/`;
this is a home appliance, not an Android port of the app.

## 005: The Pixel agent is its own HomeKit accessory, written from scratch

*Date: 2026-11-19*

`android-agent/` is a dependency-free Android app that implements HAP
over IP itself (SRP-6a, Ed25519, X25519, HKDF-SHA512, ChaCha20-Poly1305,
TLV8, encrypted sessions, events, pairing management) and advertises
`_hap._tcp` through Android's own NsdManager. Apple Home pairs with it
directly; the HomePods give remote access and the lock-screen control.

**Why**: no always-on computer is needed, nothing to pay for, no
third-party code on the device that holds the myQ session, and Home's
secure-accessory rules (Face ID before opening) come free. Homebridge
on the Pixel (Termux + Node) was two processes and a multicast lock to
babysit; one APK is one thing to keep alive.

**How to apply**:
- Every crypto primitive has a published vector test, and a loopback
  controller pairs, verifies, writes, and gets events; all run on the
  Pixel (`./gradlew connectedDebugAndroidTest`). Never on a Mac
  simulator or emulator (owner rule).
- `connectedDebugAndroidTest` uninstalls the app afterwards, which wipes
  the pairing and setup code. Once the owner's iPhone is paired, run
  tests with `adb shell am instrument` against an installed test APK,
  or not at all.
- Real-door tests go through `RealDoorCli` under `app_process` (its own
  process; `am instrument` would force-stop the agent, and Android
  leaves a force-stopped accessibility service unbound). It refuses to
  pair while the agent is already paired.
- Uptime: a sticky foreground service restarts the process after a
  crash; a boot receiver starts it after reboot; a watchdog re-enables
  the accessibility service when it is enabled but unbound (needs the
  one-time `pm grant ... WRITE_SECURE_SETTINGS`). A force-stop removes
  the service from the enabled list on this Android; once the service
  has run, the agent re-adds it anyway (`a11yWanted`), because an
  accidental force-stop must not silently kill the door. Uninstall to
  turn it off for good. Measured 2026-11-19: back 2 s after `am crash`,
  about 45 s after `am force-stop` plus any start of the app.
- A stale (over 30 min) or faulted reading is reported to Home as
  "No Response" (HAP -70402), never as closed. A command answers 204
  only after myQ shows it accepted the tap.
- While a command runs, the HomeKit target stays what was asked for;
  myQ's status text lags the tap by about a second and would otherwise
  flicker the tile.

## 006: myQ lives on a hidden display; the real screen is never used

*Date: 2026-11-19*

`DisplayHost` runs as the shell user (app_process) and creates a virtual
display flagged trusted, always-unlocked, own-focus, and
steal-top-focus-disabled. myQ runs there permanently. The agent reads it
through `getWindowsOnAllDisplays` and taps with gestures bound to that
display id. Nothing appears on, or takes focus from, the Pixel's screen.

**Why**: the owner uses the Pixel for app testing: "There absolutely no
way that I can use the pixel for testing if you are grabbing the screen
every 15 minutes." myQ's manifest has no screenless entry (no widget,
Device Controls, tile, car service, or exported receiver; checked
5.324.0), so myQ must run somewhere; a display nobody sees is the
answer. Side benefits: a locked Pixel no longer matters, and state is
read live (once a minute, plus myQ's own notifications) instead of by
polling the real screen.

**How to apply**:
- Checks never take the real screen. If the hidden display is down, the
  state goes stale and Home shows No Response; only an explicit command
  falls back to the real screen.
- Apple Home sends garage door commands as timed writes (`PUT /prepare`,
  then a write carrying `pid`), even without the `tw` permission. Without
  /prepare support the hub drops the connection and the tap does nothing
  (the first failed lock-screen attempt, 2026-11-19).
- A repeat of a command already running is acknowledged at once, not
  queued (iOS sent OPEN twice a second apart).
- DisplayHost restarts without a computer through the agent's own paired
  adb key (`AdbSelf`, loopback adb over TLS; owner approved permanent
  shell access, paired 2026-11-20). The key lives only in the agent's
  vault. Two traps: desktop adb 1.0.41 ignores `ANDROID_USER_HOME`, so
  pair a separate key with `HOME=<dir> adb pair`, never the default; and
  the start command must wait until DisplayHost prints `DISPLAY` before
  the agent hangs up, or the child dies during startup.
- Never run `uiautomator` on the Pixel while the agent is live: it
  unbinds accessibility services while it runs.

## 007: Distribute on GitHub Releases under org.humanshaped.garageagent, not the Play Store

*Date: 2026-11-20*

Garage Agent ships as a signed APK on GitHub Releases, built by
`.github/workflows/android-release.yml` from a version tag. Its package
is `org.humanshaped.garageagent`, so it sits with the other apps built
with the Human Shaped method. Setup needs no computer: the agent pairs
its own key with wireless debugging from a code the owner types
(`AdbPair.kt`), then grants its own permissions.

**Why**: Play's accessibility policy excludes automation tools, and a
policy strike there can end the owner's whole developer account, which
carries other apps. GitHub costs nothing and the app is free to install.
Android developer verification (2027) needs only this package and key
registered under the owner's already verified identity.

**How to apply**:
- One release key, forever (RELEASING.md). Losing it strands every user
  on their current version; back it up with its password.
- The package name and key are part of every user's Apple Home pairing:
  changing either means reinstalling and re-adding the door.
- The workflow refuses to publish an APK not signed with the release key
  (certificate SHA-256 pinned in the workflow).
- The setup screen is the help desk: each check says what it is, why it
  matters, and offers the one fix; Share report is what an issue asks for.

## 008: More than one door: matched by myQ name, one service per door on the same accessory

*Date: 2026-11-20*

Every door on myQ's home screen becomes its own Garage Door Opener
service on the one HomeKit accessory. A door is identified by its name in
myQ, read from the same card as its status and button. The first door
keeps identifiers 10 to 15; door n uses n*100 + 10 to 15. Each service
has a writable ConfiguredName.

**Why**: matching by position would let myQ reordering its list move the
wrong door. Services on the existing accessory (rather than turning it
into a bridge) keep the owner's first door, its lock-screen control, and
any automations exactly as they were. Home ignores Name on the services
of a multi-service accessory and labels them all with the accessory's
name, so ConfiguredName is what makes the doors distinguishable
(observed on the owner's iPhone, 2026-11-20).

**How to apply**:
- Slots are remembered by name and never reused (`nextSlot`), so a new
  door can't inherit a removed door's name or room in Home.
- Duplicate names, or a card without its name and button beside the
  status, mean refusing every command, with the reason on screen.
- A door myQ stops showing reports No Response; after ten minutes the
  app offers to remove it. The first door is never removed.
- The pretend door lives in slot 9, apart from real slots, and is
  switched only from adb (`TestDoorReceiver`, DUMP permission).
- About three cards fit on myQ's home screen; myQ leaves off-screen
  cards out of the accessibility tree.

---

## 009: A reading counts only from myQ's home screen, and the agent climbs a recovery ladder until it gets one

The agent trusts a door reading only when myQ shows its home screen
(door cards under the bottom tab bar). Any other screen starts a recovery
ladder: tap myQ's Home tab, start myQ's screen fresh (`CLEAR_TASK` on the
hidden display), then force-stop and cold-start myQ through the agent's
own adb (at most every five minutes). If accessibility cannot see the
hidden display at all, the agent makes a new one (at most every two
minutes).

**Why**: on 2026-11-27 myQ moved to Opener Settings at 17:09 and stayed
there until the owner restarted it at 10:12 the next morning. That screen
labels the opener's serial number with the same `device_status` id the
home screen uses for the door, so the agent believed it saw a door with
an unreadable status and never tried to recover. Separately, after the
agent restarts (an update, a crash, an accessibility rebind),
accessibility can stop reporting windows on a display created earlier,
which leaves the agent blind with myQ sitting on its home screen. Both
were reproduced on the Pixel and fixed in 1.4. Owner: "This service
should never be unavailable to me. It should never go down."

**How to apply**:
- Never treat a view id alone as proof of a door; myQ reuses ids across
  screens. New readings go through `Screen.atHome`.
- Every recovery step logs what myQ was showing, so the next outage can
  be explained from the log.
- `adb_wifi_enabled` reads as 0 to apps on current Android; look for the
  wireless debugging port before concluding it is off.
- `uiautomator dump` disconnects the agent's accessibility service; use
  it for diagnosis only, and expect the agent to rebuild its display.

## 010: The agent closes myQ's pop-ups itself, and taps the door only on an uncovered home screen

When anything covers myQ's home screen on the hidden display, the agent
closes it by a button whose whole label means "not now" (Dismiss, Not
now, No thanks, Later, Skip, Cancel, then Close, Got it, OK, Continue,
Wait), and presses Back on the hidden display when no such button exists.
Next to any mention of a door, garage, gate, or opener it uses only the
plainly negative labels, never OK or Continue. It never looks for pop-up
buttons on myQ's home screen itself. Before tapping a door it reads the
screen again; if a pop-up took the tap, it closes the pop-up and taps
once more, only while myQ still shows the door where it started.

**Why**: myQ 5.326 (installed 2026-12-03) shows "Are you enjoying this
app?" over the home screen. It is its own window, accessibility hides the
door cards under it, and a fresh start or a force-stop brings it straight
back, so the 1.4 ladder could never get past it and Home showed No
Response. Owner: "I do not want to have to babysit this setup." Whole-label
matching is what keeps "Yes, rate it now" and "No, send feedback" from
matching; the door-word rule is what keeps a "Close the door?" question
from ever being answered yes.

**How to apply**:
- A new myQ pop-up whose dismiss button has another label: add the label
  to `Popups.dismiss` (or `safeNearDoor` if it can never mean yes). The log
  line "Closing a pop-up over myQ" or "pressing Back" names what was shown.
- Never retry a door tap unless a pop-up was closed and the door's status
  is unchanged; a second tap on a door already moving stops or reverses it.
- `screencap -d <SurfaceFlinger display id>` (from `dumpsys SurfaceFlinger
  --display-id`, the "garage-myq" line) photographs the hidden display
  without disturbing the agent, unlike `uiautomator dump`.

## 011: Home devices connect only once there is a reading, and are asked to reconnect when the door comes back

After a start, the agent opens its HomeKit port and advertises only after
its first door reading (or 60 seconds, whichever comes first). When a door
goes from no reading (a fault, or older than 30 minutes) back to a real
one, it closes every Home connection that subscribed to nothing, at most
once every ten minutes, so those devices reconnect and read the door again.

**Why**: on 2026-12-09, after 1.5 was installed, Apple Home still showed
No Response while the agent read the door as closed. The agent's own log
showed why: every Home device reconnected at 07:06, during the half
minute before the first reading, downloaded the accessory with no door
state, and never subscribed or read again, so the event at 07:07 went to
no one. Installing 1.6 with the gate: all devices connected after the
reading, read the door, and sent 21 subscriptions within a second.

**How to apply**:
- Anything that delays the first reading delays Home connecting, by at
  most a minute; that is the intended trade.
- A Home device with no subscriptions is normal for an idle iPhone, so
  closing it costs nothing: it reconnects when it next needs the door.
- To see whether Home is listening, look for `PUT /characteristics` with
  `"ev":true` in the agent's log after `Session verified`.

## 012: A door is moving when myQ animates its button, and every reading is fresh

The agent clears its accessibility cache before each reading of myQ, and
treats any change in the door button's look (its id, description, state,
or text, recorded just before the tap) as myQ having taken the command.
While the button is animated but the status line still shows the old
state, the agent reports the door as opening or closing toward the
command. Accepting a tap waits up to 8 seconds (Home stops waiting at 10).

**Why**: on 2026-12-09 the owner opened and closed the door from Home
and saw No Response during both moves. Both taps worked, but the agent
said "myQ did not accept the tap" after 6 seconds. Photographs of the
hidden display showed why: myQ 5.326 turns the button into a moving
arrow at once, but its status line kept saying "Open for 4 minutes" for
8 seconds into a close and switched to "Closing" only after about 15. myQ's
Compose home screen also sends no accessibility events while the door
moves, so cached nodes went stale and the agent did not even see the
status change. Owner: "I think we need the helper application to be able
to read the opening and closing animation."

**How to apply**:
- Never read myQ without `clearCache()` first; event-driven freshness
  does not hold on the hidden display.
- The log line "myQ shows the door moving (button: ...)" records the
  animated button's look; use it if myQ changes the animation.
- `adb shell am broadcast -n org.humanshaped.garageagent/.TestDoorReceiver
  --es door open|close` runs the same command Home sends (shell only).

## 013: One request, at most one tap, and only while Home is still waiting

**Decided**: 2026-12-23, after a code audit. Replaces the one retry in
Decision 010.

**The rule**: a command taps the door once or not at all. It does not tap
once Home has been told the request failed (8 seconds after the request
is the latest first tap), or once a newer request for that door has
replaced it. A new request also interrupts a scheduled check and the
watching phase of an earlier command.

**Why**: the accept wait timed out without cancelling the queued work, so
a door reported as failed could open minutes later. The retry after a
pop-up could tap a door that was already moving, which stops or reverses
it, because myQ's status line lags by up to 15 seconds. Waiting out that
lag would put any second tap after Home had given up.

**How to apply**: all of this is `Commands.kt`, which has no Android in
it and is tested in `src/test`. A tap a pop-up swallowed is reported as
failed, and the person asks again.

## 014: A damaged file, a stranger on the Wi-Fi, or a rename never ends the service

**Decided**: 2026-12-23, after a code audit.

**The rule**: the HomeKit server refuses bodies over 64 KB, keeps at most
8 connections that have not proven who they are, and drops them when
silent for 3 minutes. Saved secrets are written twice, fsynced; if neither
copy reads, both are set aside and the app says to pair again. That is
decided only after the Android Keystore proves it is working: when it is
the Keystore that fails, the files stay where they are. When one
door vanishes from myQ as one appears, the owner is asked whether it was
renamed; the agent never decides that itself.

**Why**: one request with a huge Content-Length killed the process, an
empty file crashed every start, and a rename with two doors stranded the
first door's tile for good.

**How to apply**: `HapRefusalTest`, `VaultTest`, and `DoorMatchTest`. A
wrong guess about a rename would let an old automation move a different
door, so that choice stays a tap.

## 015: An unwatched door reads No Response in two minutes, and a pop-up about a door is never agreed to

**Decided**: 2026-12-23, after a second audit. Extends Decisions 010 and
013.

**The rule**: when the accessibility service is gone, the last reading
stands for two minutes and then every door reads No Response, the same as
when the hidden display is gone. A pop-up is about a door when its text,
other than a button's own label, names a door as myQ names it or says open
or close in any form, as well as door, garage, gate, or opener. A window
under such a pop-up is treated the same. There the agent presses only the
plainly negative labels, and otherwise Back.

**Why**: with the service off nothing reported a fault, so Home could be
told "closed" from a reading up to 30 minutes old. The door-word rule
missed a question that calls the door by its own name: "Bay 1 has been
open for 10 minutes", with Close and Keep open, would have been answered
with Close.

**How to apply**: `PopupTest`, and `blindFault` in `ReportTest`. A pop-up
the agent now leaves alone is closed by Back. Add its button to
`Popups.safeNearDoor` only if it can never mean yes.

The words a window puts only in a description count too. Android's own
"Close app" button on an "isn't responding" box does not, so the agent can
still press Wait. A status the agent cannot read keeps the time of the
last one it could, and every log entry is one line, which is what Share
report masks.

## 016: The checklist folds what is done, and only a person's own step is red

**Decided**: 2026-12-24, after a design audit. Extends Decision 007.

**The rule**: a finished row is one line, its title and Done, and a tap
opens why it matters and any extra button. A row says Needs you only when
a person can act on it; otherwise it says Working or After step N. The
first Needs you row is repeated at the top with its own button, and not
described twice. Anything that removes a door or a pairing asks first. A
status, its words, and its buttons are decided together in `Checklist.kt`.

**Why**: the finished screen was two tall screens of explanation, steps
nobody could act on were red, and a Done row could still ask to be fixed.
Decision 007 asks each check to say what it is and why it matters, which
folding keeps.

**How to apply**: `ChecklistTest` for what each state says, and
`ScreenTest`, which CI runs on an emulator, for folding, headings, and
dialogs. `ScreenTest` clears the Apple Home pairing: never run it on the
phone that runs the door.

## 017: The web is one page with no script, published by name, and it says nothing about anyone's home

**Decided**: 2026-12-30. The owner: "Make a one-page site." Replaces the
template's unused web shell. Amends the web half of Decision 001.

**The rule**: `index.html` says what Garage Agent does, links the download,
and names what it needs and its limits. It has no script, no sign-in, and no
second page. `tools/stage_site.py` copies a named list of files, and only
those are published, to https://bhwilkoff.github.io/GarageDoor/ by
`.github/workflows/pages.yml`. The page never shows a real door, address,
network, phone model, or device name. The door on it is drawn, not a
screenshot.

**Why**: the person reading has a myQ opener and is usually holding the
iPhone, while the app belongs on their other phone. So, the page leads with
one download and a code the Android phone can scan. The drawing is the app's
own icon, and its lock-screen button lifts the door, because that is the
whole product. The look starts from the icon's blue, #2B5D8C.

**How to apply**:
- The page has three setup steps, and `README.md` has them all. Never copy the
  rest here, or the two will disagree.
- One link to the repository, Show me how, to the full steps. The code is on
  the same page. A second link to it only sent people to the wrong one.
- The page scrolls as a document. The full-height layout in
  `docs/platforms/web.md` is for an app with fixed bars, and this has none.
- "Closed" and "Open" in the drawing wear the semantic success and warning
  colors, as `AGENTS.md` asks.
- A new file the page uses goes in `FILES` in `tools/stage_site.py`, which
  fails when the page asks for something it does not publish.

---

## 018: There is no Apple code here; the iPhone side is Apple's Home app

**Decided**: 2026-12-30. The owner, about the unused iPhone app shell copied
from the template: "Remove it." Amends the iOS half of Decision 001.

**The rule**: this repository holds the Android agent and the web page.
`apple/`, `project.yml`, and the iOS floor test are gone. Do not add an
iPhone app, widget, or control without a new decision.

**Why**: the lock screen, Siri, and remote access come from Home once the
agent is an accessory (Decisions 004 and 005), so the shell was never built
or installed. It still counted as screens waiting for pictures that could
never be taken.

**How to apply**: the Swift parts of Decisions 002 and 003 (`DoorService`,
`LaunchDoors.swift`) no longer name real files; their rules still hold for
the agent and the web. The relay fallback in Decision 004 needs its own
control, so it starts with bringing the Apple shell back from
UniversalAppTemplate. The template still syncs `docs/platforms/apple.md`;
leave it, or the next sync adds it again.
