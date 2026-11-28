# GarageDoor: Scratchpad

## Current state

- **Status**: working from the owner's lock screen (first real open
  2026-11-19 16:20, via the hub, myQ on the hidden display).
- **Active milestone**: M2, survive reboots without a computer.
- **Last session**: 2026-11-28 (see log).
- **Next actions**:
  1. Owner adds the second door in myQ; confirm it appears in Home under
     its myQ name and moves only itself.
  2. If Home shows No Response again, read the agent's log lines
     "No door on the hidden display (myQ shows ...)": they name the
     screen myQ was on. Unknown still: why myQ went to Opener Settings
     at 17:09 on 2026-11-27.
  3. Watch for Google's email confirming the package registration.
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

### 2026-11-20: the agent restarts its own hidden display
- **Found**: agent key unpaired (the first pairing went to the Mac key).
- **Did**: paired the agent key via `HOME=`; first self-restarts died
  with an empty log (agent hung up before the JVM started); the start
  command now waits for `DISPLAY`. Killed DisplayHost: the agent restored
  it in 3 s and read the door. Deleted the Mac copies of the key.
- **Then**: reboot test passed (working 53 s after unlock); owner
  opened and closed from the Home control. Wrote `android-agent/setup.sh`
  (rerun on the Pixel: pass) and `android-agent/README.md` for others.
- **Then**: on-device pairing (AdbPair: SPAKE2 matched first try),
  setup checklist with fixes and Share report, icon; package renamed to
  `org.humanshaped.garageagent`; release key (Keychain), CI workflow,
  GitHub secrets set, local signed release verified (Decision 007).
- **Then**: v1.0 released by CI (signed, verified); repo made public;
  package registered in Play Console (in review); key backed up to the
  login Keychain and iCloud Drive; Pixel moved to the v1.0 release.
- **Then**: owner re-added the door; v1.1 shipped (update notices,
  calmer screen, QR download). Installing 1.1 over 1.0 kept the Home
  pairing, permissions, and the agent's adb key (verified on the Pixel).
- **Then**: multi-door support (Decision 008), verified with a pretend
  second door from the owner's iPhone; ConfiguredName fixed identical
  labels in Home. 1.2 on the Pixel, test door off.
- **Then (13:50, owner away)**: Home showed No Response. The hidden
  display's own power group had slept on the screen timeout (state OFF,
  myQ drew nothing, agent read "no myQ door"). Probably hidden until now
  because taps from commands kept it awake; the 08:12 reboot made a fresh
  display. Woke it by hand (`input -d <id> keyevent KEYCODE_WAKEUP`), door
  read CLOSED. 1.3: DisplayHost wakes its display every 5 s if it is off.
  Installed over 1.2 from the Mac; agent restarted DisplayHost, read the door.
- **Then**: 3 h watch (14:47 to 17:43): hidden display never slept, so
  the watchdog never fired; what sets that group's sleep is still unknown.
  Owner: "Everyone should have access to this update." Tagged v1.3.
- **Left**: Pixel on 1.3, v1.3 released by CI, one real door, closed.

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
