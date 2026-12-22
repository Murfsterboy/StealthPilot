# Stealth Pilot

A personal Android app that puts your phone into **Stealth mode** when you walk into a zone
you've drawn on a map, and puts everything back when you leave:

- airplane mode on (no calls, texts or mobile data)
- Wi-Fi and Bluetooth off, plus Wi-Fi/Bluetooth *scanning* off, so the phone stops sending out signals
- Do Not Disturb (total silence, or alarms only)
- calls diverted to a number you choose, and the divert cancelled when you leave

GPS keeps working in airplane mode (it only receives), so the app still knows when you leave.
**Emergency calls (999 / 112) always work**, even in Stealth.

Zones never power the phone off: a switched-off phone can't notice it has left the zone and
turn itself back on. If you want it fully off, use the **Power off phone** button (see below).

## Install

1. On your phone, open this repo's **Releases** page and download `StealthPilot.apk` from
   **latest** (it's built automatically by GitHub Actions on every push).
2. Open it and allow "install unknown apps" if asked. New builds install over the old one.
3. Install **Shizuku** from the Play Store (free).

## One-time setup

### Start Shizuku (no computer needed, Android 11+)

1. Turn on Developer options: **Settings → About phone →** tap **Build number** 7 times.
2. Connect to any Wi-Fi network (Wireless debugging needs one; only while starting Shizuku).
3. Open **Shizuku → Start via Wireless debugging → Pairing**, and follow its steps: it asks you to
   open **Developer options → Wireless debugging → Pair device with pairing code** and type the
   code into Shizuku's notification.
4. Back in Shizuku, tap **Start**. It should say "Shizuku is running".

After every phone restart, open Shizuku and tap **Start** again (pairing is only needed once).
If Shizuku isn't running, Stealth Pilot still does Do Not Disturb, and tells you what it couldn't do.

### In Stealth Pilot

Work down the **Setup** list until every line has a ✅. Once Shizuku is allowed, one button
(**Allow everything at once using Shizuku**) can grant the rest. Then:

1. **+ Add zone**: search for a place or tap **Use where I am now**, tap the map to adjust the
   middle, set the radius (150–300 m suits most buildings), tick what should happen, **Save**.
2. **Call divert & emergency settings**: switch divert on, enter the number, and use
   **Test: turn divert on now** / **Cancel all diverts now** to check your network accepts it.
3. Optional: add the **Stealth** tile to Quick Settings (edit the tiles, drag it in).

## Using it

| You… | Stealth Pilot… |
|---|---|
| Walk into a zone | Turns on call divert (and waits a few seconds for the network to accept it), then Do Not Disturb, scanning off, Wi-Fi/Bluetooth off, airplane mode on |
| Tap **Back online** (notification, tile or app) | Switches everything back on for 15/30/60 min or until you leave (you choose in Settings), then Stealth resumes |
| Walk out | Puts every setting back exactly as it was, waits for mobile signal, cancels the divert |
| Tap **Start stealth now** (app or tile) | Stealth by hand, anywhere, until you end it |
| Tap **Power off phone** and confirm | Turns on call divert (if set up), then shuts down. **No calls, including 999 / 112, while off.** Press the power button to turn it on, then start Shizuku so settings can be restored |

The **Activity** list at the bottom of the main screen logs every step, which is useful if something didn't happen.

### Call divert

| Setting | Code sent | Notes |
|---|---|---|
| When unreachable (recommended) | `**62*number#`, cancel `##62#` | Diverts only while the phone is offline. If the battery dies in a zone, nothing gets stuck on. |
| All calls | `**21*number#`, cancel `##21#` | Use for zones without airplane mode. Cancelled when you tap Back online. |
| Cancel all diverts button | `##002#` | Safety net |

Diverted calls are usually charged like a normal call from your phone to that number. A few
budget networks block some divert types; the phone shows the network's reply after each code.

## How it works

- **Zones**: Android geofencing (Google Play services) wakes the app on entry; while you're in a
  zone it also checks GPS every minute so leaving is noticed promptly, even with every radio off.
- **Switching radios**: Shizuku runs a small helper with the same rights a computer has over USB
  (`cmd connectivity airplane-mode`, `svc wifi`, `svc bluetooth`, `svc data`, `settings put global …`).
  No root.
- **Call divert**: Android doesn't let background apps open screens, so the helper opens an
  invisible screen in the app that hands the divert code to the phone app.
- **Restoring**: the app remembers exactly what it changed (even across restarts) and only puts
  back those things. If Shizuku isn't running at that moment, it tells you and finishes the job
  as soon as Shizuku is started.

## Testing

Every push builds the APK and runs `.github/scripts/smoke-test.sh` on an Android 14 emulator with
Shizuku: manual Stealth, airplane mode/Wi-Fi/scanning on and off, Back online and Resume, the
call divert codes, and a GPS zone being entered and left. Screenshots are attached to each run
as `emulator-screenshots`.

## Build locally

JDK 17 and the Android SDK: `./gradlew assembleRelease` → `app/build/outputs/apk/release/app-release.apk`.
