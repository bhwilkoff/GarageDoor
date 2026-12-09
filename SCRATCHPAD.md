# GarageDoor: Scratchpad

## Current state

- **Status**: working from the owner's lock screen (first real open
  2026-11-19 16:20, via the hub, myQ on the hidden display).
- **Active milestone**: M2, survive reboots without a computer.
- **Last session**: 2026-12-09 (see log).
- **Next actions**:
  1. Owner adds the second door in myQ; confirm it appears in Home under
     its myQ name and moves only itself.
  2. If Home shows No Response again, read the agent's log lines
     "No door on the hidden display (myQ shows ...)" and "Closing a
     pop-up over myQ": they name what myQ was showing.
  3. Owner confirms Home shows Closed, then opens and closes once from the lock screen on 1.6 (the
     command path changed; not moved by the agent this session).
  4. Watch for Google's email confirming the package registration.
- **Reaching the Pixel**: start the SDK adb server from the Terminal
  panel (`adb connect <ip>:<port>`); Bash in the desktop app gets "No
  route to host" on the LAN.
- **Open questions**:
  1. Family members: Apple Home sharing, when wanted.

---

## Out of scope

- Android, macOS, tvOS, Windows, smart-TV builds: not carried in this
  copy. Pull them from UniversalAppTemplate if ever wanted.
- App Store distribution: personal install first. If TestFlight or the
  store is wanted later, pull `cloud-appstore-submission` and
  `apple-app-store-cli-submission` from the template.

---

## Session log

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
- **Left**: Pixel on 1.6, v1.6 released, door CLOSED. Owner to confirm
  Home shows Closed and to open and close once from the lock screen.
