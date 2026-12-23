# GarageDoor: agent notes

The longer material behind `AGENTS.md`. Its rules bind as if written there.

## Which skill

| When | Skill |
|---|---|
| **Method** | |
| Proposing or reviewing ANY feature, especially automation | `learning-orientation-design` |
| Starting any feature change | `feature-shipping-discipline` |
| Logging an architecture decision | `architectural-decision-log` |
| Feedback on how human-shaped the app is | `human-shaped-review` |
| A reviewer's demo video (Google OAuth, Marketplace, app review) | `review-demo-video` |
| **Design** | |
| Designing any view or control | `mobile-first-density-design` + `native-platform-first` |
| Any surface that loads state (door status, history) | `universal-feature-states` |
| **Reaching the door** | |
| Choosing or changing how the app talks to myQ, IFTTT, or local hardware | `third-party-revocation-resilience` |
| A small server or proxy (a Worker holding a token, a webhook relay) | `zero-cost-hosted-backend` |
| Signing in to a third-party account, OAuth, token storage | `authentication` + `ios-security` |
| Any key, password, token, or signing file | `secrets-without-bookkeeping` |
| Local hardware exposed to Apple Home (HomeKit accessory) | `homekit` |
| HTTP calls from Swift | `ios-networking` + `swift-concurrency` |
| **The lock screen** | |
| Shortcuts, Siri, and the actions a Control runs | `app-intents` |
| Lock-screen widgets and Control Center / lock-screen Controls | `widgetkit` |
| Showing a door in motion on the lock screen (Live Activity) | `activitykit` |
| **iOS app** | |
| Any SwiftUI view or app structure | `swiftui-patterns` |
| An iOS symptom (see `docs/platforms/apple.md`) | `ios-production-gotchas` |
| Screenshots and launch doors (cloud CI only) | `ios-simulator` |
| Unit tests for Core logic | `swift-testing` |
| **Web** | |
| Any web UI, routing, offline, or deploy work | `web-platform-patterns` |

## Debugging philosophy

**Do not iterate blindly on behavior you cannot observe.** When the root
cause is not clear from reading the code, the first move is diagnostics,
not another implementation attempt.

1. **Add observability before another implementation.** Write what you
   *expect* to see vs. what would *indicate* the bug.
2. **Isolate layers**: the control, the intent, the network client, the
   remote service, the door. The bug is in the layer whose actual output
   diverges from its expected output.
3. **Use `print` / `console.log`**: it lands in the console immediately.
4. **For invisible UI bugs, add a temporary on-screen overlay** so the
   numbers appear on the screenshot.
5. **Make diagnostics env-gated when the bug class recurs**
   (`APP_DIAG=1`); remove one-off diagnostics before declaring a fix done.
6. **Drive the app to a known state** with DEBUG-only launch doors
   (`apple/Core/Store/LaunchDoors.swift`, web `?view=`).

Widgets and Controls get a separate process with tight time and
memory budgets, and the simulator is lenient where a device is not.
Anything touching the Keychain, App Groups, or the lock screen needs a
real-iPhone check before "done."

**Testing against a real garage door moves a real door.** Never trigger
open or close during development without the owner's go-ahead for that
run. Prefer a read-only status call, or a stub client, until the owner
is standing there.

## Shared design system

**One source: `design-tokens.json`.** `node tools/design_tokens.mjs`
writes the web and Apple tokens; `node tools/test_design_tokens.mjs`
fails on drift or a text pair below WCAG AA. Never hand-edit a generated
file or a `BEGIN design-tokens` block. Brand colors are UI chrome only;
semantic colors (success, warning, error) carry meaning only, so "open"
and "closed" use semantic colors, not brand ones. UI icons come from SF
Symbols (the system's garage symbols) or inline SVG; emoji are never
chrome.
