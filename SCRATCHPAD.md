# GarageDoor: Scratchpad

## Current state

- **Status**: working from the owner's lock screen (first real open
  2026-11-19 16:20, via the hub, myQ on the hidden display).
- **Active milestone**: M2, survive reboots without a computer.
- **Last session**: 2026-12-23, audit fixes in review (see log).
- **Next actions**:
  1. Owner adds the second door in myQ; confirm it appears in Home under
     its myQ name and moves only itself.
  2. If Home shows No Response again, read the agent's log lines
     "No door on the hidden display (myQ shows ...)" and "Closing a
     pop-up over myQ": they name what myQ was showing.
  3. Optional: allow `adb shell am broadcast ... TestDoorReceiver --es door:*`
     in .claude/settings.local.json so the agent can run door tests itself. (the
     command path changed; not moved by the agent this session).
  4. Watch for Google's email confirming the package registration.
- **Reaching the Pixel**: start the SDK adb server from the Terminal
  panel (`adb connect <ip>:<port>`); Bash in the desktop app gets "No
  route to host" on the LAN.
- **Open questions**:
  1. Family members: Apple Home sharing, when wanted.

---

## Out of scope

- macOS, tvOS, Windows, smart-TV builds: not carried in this copy. Pull
  them from UniversalAppTemplate if ever wanted. (Android is the agent.)
- App Store distribution: personal install first. If TestFlight or the
  store is wanted later, pull `cloud-appstore-submission` and
  `apple-app-store-cli-submission` from the template.

---

## Session log

### 2027-01-01: commands from Home refused; our own screenshot runs caused it
- **Found**: agent 1.7. Log: "Command refused: accessibility service is off"
  (12:32 PM), with the service stopping and connecting every few seconds. A
  fleet screenshot run was using `uiautomator` on the Pixel, which suspends
  accessibility services.
- **Did**: stopped the runs. The service then stayed bound. No restart,
  pairing and data kept. The template is gaining a guard for this.
- **Left**: in 1.7 "obstruction detected" clears only when a close from Home
  succeeds, so open and then close once from Home. Never run screen tools that
  use `uiautomator` on the hub phone.

### 2026-12-30: removed the unused iPhone app shell
- **Found**: `apple/` was never built; its two views were the only screens
  still owed a picture.
- **Did**: removed it, `project.yml`, and the iOS floor test (Decision 018).
- **Left**: `.claude/settings.json` still turns on the Swift skill plugins.

### 2026-12-24: design audit fixes to the setup screen (1.8, not released)
- **Found**: a design audit's list, confirmed in the code: a failed
  pairing said Done, Check now was usually dropped, door removal and
  pairing reset did not ask, and myQ signed out said Done.
- **Did**: the checklist is decided in `Checklist.kt` (Decision 016); CI
  also runs `ScreenTest` on an emulator. A pull request for the owner.
- **Left**: nothing run on the Pixel or the door. Before a 1.8 tag:
  check on a phone that signing in to myQ from **Open myQ to sign in**
  also signs in the hidden screen, then retake `docs/images/` from the
  released build (they still show the old screen).

### 2026-12-23: audit fixes (1.8, not released)
- **Found**: an audit's list, confirmed in the code. The worst: a command
  reported as failed could move the door later, the pop-up retry could
  stop a moving door, and one LAN request could crash the agent.
- **Did**: three stacked pull requests (command safety and tests; server,
  files, adb, and renames; report, headline, and docs). Decisions 013 and
  014. CI now builds the app and runs its tests.
  A fourth, from a review of those three: a pairing reset advertised the
  accessory twice, and a Keystore hiccup could drop the Home pairing.
  A fifth, from a second audit (Decision 015): with the accessibility
  service off an old reading kept standing, and a pop-up naming the door
  could be answered with Close.
- **Left**: nothing run on the Pixel or the door. Before a 1.8 tag:
  install on the Pixel, run `connectedDebugAndroidTest` only if the Home
  pairing may be lost, and have the owner open and close from Home while
  watching the door.

### 2026-11-28: 17-hour outage; 1.4 recovers myQ by itself
- **Found**: Home No Response from 11-27 17:09 until the owner restarted
  myQ at 10:12 on 11-28. Usage events: myQ moved to Opener Settings
  (GatewayActivity) on the hidden display and stayed. Phone, Wi-Fi,
  DisplayHost (up since the 11-20 boot), agent, adb key all fine; adb
  timeout already 0. Opener Settings labels the serial number with id
  `device_status`, so the agent read a "door" with an unknown status and
  never recovered.
- **Did**: 1.4 (Decision 009): readings only from myQ's home screen;
  ladder of Home tab, fresh start, force-stop restart; a new hidden display
  when accessibility can't see it (found when installing 1.4 left the agent
  blind); adb port looked up before believing wireless debugging is off.
  Reproduced Opener Settings on the Pixel twice (tap on the card's
  settings icon): recovered in 3 s and 70 s. Door not moved.
- **Left**: Pixel on 1.4 (local release build, release key), door CLOSED.

### 2026-12-09: myQ's rating pop-up; 1.5 closes pop-ups itself
- **Found**: Home No Response. myQ 5.326 (installed 12-03) shows "Are
  you enjoying this app?" as its own window over the home screen;
  accessibility sees only that window, and fresh starts and force-stops
  bring it back, so the 1.4 ladder looped forever.
- **Did**: 1.5 (Decision 010): closes pop-ups by whole-label "not now"
  buttons (only negative labels near door words), Back on the hidden
  display as the next ladder step, a signed-out message, and a re-read
  before every door tap with one retry only if a pop-up took the tap and
  the door's status is unchanged. Installed over 1.4 with the real pop-up
  up: closed it with DISMISS in 45 s, door read CLOSED. Sent myQ to its
  settings screen: Back brought it home in 1 s. Door not moved.
- **Then**: v1.5 released. Owner: Home still No Response. Home devices
  had reconnected before the first reading, got no door state, and never
  subscribed. 1.6 (Decision 011): HomeKit opens after the first reading;
  unsubscribed connections are dropped when a door becomes readable
  again. Installed: 21 subscriptions within a second, no errors.
- **Then**: owner opened and closed from Home: worked, but No Response
  during motion. Agent rejected working taps: myQ animates the button
  (`animated_state`) at once while the status line lags up to ~15 s, and
  its Compose screen sends no accessibility events, so reads were stale.
  1.7 (Decision 012): `clearCache()` before every read; a changed button
  look counts as accepted; door reported opening/closing while animated.
  Owner test from Home: OPEN accepted in 0.8 s, OPENING at once, open at
  14 s; CLOSE accepted in 0.8 s, CLOSING at once, closed at 24 s; no
  error replies to Home.
- **Left**: Pixel on 1.7, v1.7 released, door CLOSED.
