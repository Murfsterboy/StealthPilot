#!/usr/bin/env bash
# Drives Stealth Pilot on an Android 14 emulator. Run by .github/workflows/build.yml.
#  1. Screens open without crashing
#  2. Manual stealth without Shizuku: Do Not Disturb on, then restored
#  3. With Shizuku: airplane mode + Wi-Fi off, then restored; call divert codes sent and cancelled
#  4. A GPS zone: walking in turns Stealth on, walking out turns it off
#  5. The Power off button shuts the phone down
set -uo pipefail

PKG=com.stealthpilot
OUT=screenshots
UI="python3 .github/scripts/ui.py"
mkdir -p "$OUT"
FAILED=0

step() { echo; echo "== $*"; }
shot() { adb exec-out screencap -p > "$OUT/$1.png" && echo "screenshot: $1"; }
fail() { echo "::error::$*"; FAILED=1; }
gset() { adb shell settings get global "$1" | tr -d '\r'; }
open_main() { adb shell am start -n "$PKG/.MainActivity" >/dev/null; sleep 2; }
check_crash() {
  if adb logcat -d -b crash | grep -q "$PKG"; then
    adb logcat -d -b crash
    fail "Stealth Pilot crashed ($1)"
  fi
}
# Puts the emulator's GPS at lat/lng a few times, so the location provider picks it up.
gps() { for _ in 1 2 3; do adb emu geo fix "$2" "$1" >/dev/null; sleep 2; done; }

step "Install and allow everything"
adb logcat -c || true
# A slow emulator can put "Pixel Launcher isn't responding" over the app and block every tap.
adb shell settings put global hide_error_dialogs 1
adb shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS >/dev/null
adb install -r StealthPilot.apk || { echo "::error::install failed"; exit 1; }
for p in ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION ACCESS_BACKGROUND_LOCATION POST_NOTIFICATIONS CALL_PHONE READ_PHONE_STATE; do
  adb shell pm grant $PKG android.permission.$p
done
adb shell cmd notification allow_dnd $PKG
adb shell dumpsys deviceidle whitelist +$PKG
adb shell settings put system screen_off_timeout 1800000
adb shell svc power stayon true
adb shell svc wifi enable
gps 51.5007 -0.1246

step "Main screen"
open_main
$UI wait "Stealth is off" 20 || fail "main screen didn't show 'Stealth is off'"
shot 01-main
check_crash "main screen"

step "Settings screen"
$UI tap "Call divert & emergency settings" || fail "no settings button"
$UI wait "Back online (emergency)" 10 || fail "settings screen didn't open"
shot 02-settings
adb shell input keyevent KEYCODE_BACK; sleep 1
check_crash "settings"

step "Manual stealth without Shizuku (Do Not Disturb only)"
open_main
$UI tap "Start stealth now" || fail "no start button"
$UI wait "Stealth is ON" 30 || fail "stealth didn't turn on"
sleep 3
[ "$(gset zen_mode)" != "0" ] || fail "Do Not Disturb wasn't turned on (zen_mode=$(gset zen_mode))"
adb shell dumpsys notification --noredact | grep -q "Stealth on" || fail "no Stealth notification"
shot 03-manual-on
$UI tap "End stealth" || fail "no end button"
$UI wait "Stealth is off" 30 || fail "stealth didn't turn off"
sleep 2
[ "$(gset zen_mode)" = "0" ] || fail "Do Not Disturb wasn't restored (zen_mode=$(gset zen_mode))"
shot 04-manual-off
check_crash "manual stealth"

step "Install and start Shizuku"
URL=$(curl -sfL -H "Authorization: Bearer ${GH_TOKEN:-}" https://api.github.com/repos/RikkaApps/Shizuku/releases/latest \
  | python3 -c 'import sys,json; print(next(a["browser_download_url"] for a in json.load(sys.stdin)["assets"] if a["name"].endswith(".apk")))')
echo "Shizuku: $URL"
curl -sfL -o shizuku.apk "$URL" && adb install -r shizuku.apk || fail "couldn't install Shizuku"
SHIZUKU_DIR=$(adb shell pm path moe.shizuku.privileged.api | tr -d '\r' | sed 's/^package://; s/base\.apk$//')
ABI=$(adb shell getprop ro.product.cpu.abi | tr -d '\r')
LIBDIR=$( [ "$ABI" = "x86_64" ] && echo x86_64 || echo "$ABI" )
adb shell "${SHIZUKU_DIR}lib/${LIBDIR}/libshizuku.so" || adb shell "${SHIZUKU_DIR}lib/x86_64/libshizuku.so" || true
sleep 5

step "Allow Stealth Pilot to use Shizuku"
adb shell am force-stop $PKG
open_main
$UI wait "Shizuku" 10
$UI tap "Allow" exact || fail "no Shizuku Allow button"
sleep 2
shot 05-shizuku-dialog
$UI tap "Allow all the time" || $UI tap "ALLOW ALL THE TIME" || $UI tap "Allow" exact || fail "couldn't tap Shizuku's permission dialog"
sleep 2
open_main
shot 06-setup-done
$UI has "⚠️" && fail "something in Setup still isn't allowed"

step "Set up call divert"
$UI tap "Call divert & emergency settings" || fail "no settings button"
$UI tap "Divert calls in Stealth mode" || fail "no divert switch"
$UI tap "Number to divert to" || fail "no number field"
adb shell input text 07700900123
adb shell input keyevent KEYCODE_BACK
$UI tap "Wait before going offline" && $UI tap "5 seconds" || true
shot 07-divert-settings
adb shell input keyevent KEYCODE_BACK; sleep 1

step "Manual stealth with Shizuku: airplane mode, Wi-Fi, divert"
open_main
[ "$(gset airplane_mode_on)" = "0" ] || fail "airplane mode was already on"
$UI tap "Start stealth now" || fail "no start button"
for _ in $(seq 1 30); do [ "$(gset airplane_mode_on)" = "1" ] && break; sleep 2; done
[ "$(gset airplane_mode_on)" = "1" ] || fail "airplane mode wasn't turned on"
[ "$(gset wifi_scan_always_enabled)" = "0" ] || fail "Wi-Fi scanning wasn't turned off"
adb shell dumpsys wifi | grep -q "Wi-Fi is disabled" || fail "Wi-Fi wasn't turned off"
open_main
shot 08-stealth-on
$UI has "Call divert ON" || fail "call divert wasn't sent (see activity log screenshot)"
sleep 10; open_main   # the phone app's divert reply pops up over the app
$UI tap "Back online now" || fail "no Back online button"
for _ in $(seq 1 30); do [ "$(gset airplane_mode_on)" = "0" ] && break; sleep 2; done
[ "$(gset airplane_mode_on)" = "0" ] || fail "Back online didn't turn airplane mode off"
open_main
$UI wait "Back online (emergency)" 20 || fail "status didn't show Back online"
shot 09-back-online
$UI tap "Resume stealth" || fail "no Resume button"
for _ in $(seq 1 30); do [ "$(gset airplane_mode_on)" = "1" ] && break; sleep 2; done
[ "$(gset airplane_mode_on)" = "1" ] || fail "Resume didn't turn airplane mode back on"
open_main
$UI tap "End stealth" || fail "no End button"
for _ in $(seq 1 30); do [ "$(gset airplane_mode_on)" = "0" ] && break; sleep 2; done
[ "$(gset airplane_mode_on)" = "0" ] || fail "airplane mode wasn't restored"
sleep 5
adb shell dumpsys wifi | grep -q "Wi-Fi is enabled" || fail "Wi-Fi wasn't restored"
[ "$(gset wifi_scan_always_enabled)" != "0" ] || fail "Wi-Fi scanning wasn't restored"
for _ in $(seq 1 12); do open_main; $UI has "Call divert OFF" && break; sleep 8; done
$UI has "Call divert OFF" || fail "call divert wasn't cancelled"
open_main
shot 10-stealth-off
check_crash "Shizuku stealth"

step "GPS zone: walk in"
gps 51.5007 -0.1246
open_main
$UI tap "+ Add zone" || fail "no Add zone button"
sleep 4
$UI tap "Use where I am now" || fail "no location button"
sleep 4
shot 11-zone-editor
$UI tap "Name, e.g." && adb shell input text Office && adb shell input keyevent KEYCODE_BACK
$UI tap "Save" exact || fail "no Save button"
open_main
ZONE_OK=0
for _ in $(seq 1 24); do
  adb emu geo fix -0.1246 51.5007 >/dev/null
  open_main
  if $UI has "Stealth is ON"; then ZONE_OK=1; break; fi
  sleep 10
done
shot 12-in-zone
if [ $ZONE_OK = 1 ]; then
  for _ in $(seq 1 30); do [ "$(gset airplane_mode_on)" = "1" ] && break; sleep 2; done
  [ "$(gset airplane_mode_on)" = "1" ] || fail "in the zone but airplane mode is off"
else
  fail "entering the zone didn't turn Stealth on within 4 minutes"
fi

step "GPS zone: walk out"
ZONE_OK=0
for _ in $(seq 1 24); do
  adb emu geo fix -0.1400 51.5200 >/dev/null   # about 2 km away
  open_main
  if $UI has "Stealth is off"; then ZONE_OK=1; break; fi
  sleep 10
done
open_main
shot 13-left-zone
[ $ZONE_OK = 1 ] || fail "leaving the zone didn't turn Stealth off within 4 minutes"
for _ in $(seq 1 30); do [ "$(gset airplane_mode_on)" = "0" ] && break; sleep 2; done
[ "$(gset airplane_mode_on)" = "0" ] || fail "airplane mode wasn't restored after leaving"
check_crash "zone"

step "Activity log"
adb shell am start -n "$PKG/.MainActivity" >/dev/null; sleep 2
for _ in 1 2 3 4 5; do adb shell input swipe 540 1800 540 400 300; done
shot 14-activity-log
adb logcat -d -s StealthPilot | tail -80

step "Power off button (last: it shuts the emulator down)"
open_main
$UI tap "Power off phone" || fail "no Power off button"
$UI wait "Power off the phone?" 10 || fail "no confirmation"
shot 15-power-off-confirm
$UI tap "Cancel" exact || $UI tap "CANCEL" exact || fail "no Cancel button"
open_main
$UI tap "Power off phone" || fail "no Power off button"
$UI tap "Power off" exact || $UI tap "POWER OFF" exact || fail "no confirm button"
OFF=0
for _ in $(seq 1 45); do
  [ "$(timeout 5 adb get-state 2>/dev/null)" = "device" ] || { OFF=1; break; }
  sleep 2
done
[ $OFF = 1 ] || fail "the phone didn't power off"

exit $FAILED
