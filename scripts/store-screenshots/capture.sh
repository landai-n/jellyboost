#!/bin/bash
# adb helpers for the Play listing captures. Source it, then call the functions:
#   source scripts/store-screenshots/capture.sh
#   demo_on                  # clean status bar (12:00, full battery, wifi, no notifications)
#   viewport phone           # 1080x1990 at 420 dpi, simulated on the tablet (9:16 once cropped)
#   viewport tablet          # back to the panel's own size and density
#   shot phone 01-home       # -> docs/store/assets/phone/01-home.png, status bar cropped
#   shot phone 06-player 0   # full-screen player: no status bar to crop
#   demo_off                 # restore the status bar
# viewport/demo state is restored by `capture_reset`, also run on shell exit.

ADB="${ADB:-/opt/homebrew/share/android-commandlinetools/platform-tools/adb}"
STORE_ASSETS="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../docs/store/assets" && pwd)"

demo_on() {
  "$ADB" shell settings put global sysui_demo_allowed 1
  "$ADB" shell am broadcast -a com.android.systemui.demo -e command enter >/dev/null
  "$ADB" shell am broadcast -a com.android.systemui.demo -e command clock -e hhmm 1200 >/dev/null
  "$ADB" shell am broadcast -a com.android.systemui.demo -e command battery -e level 100 -e plugged false >/dev/null
  "$ADB" shell am broadcast -a com.android.systemui.demo -e command network -e wifi show -e level 4 >/dev/null
  "$ADB" shell am broadcast -a com.android.systemui.demo -e command network -e mobile hide >/dev/null
  "$ADB" shell am broadcast -a com.android.systemui.demo -e command notifications -e visible false >/dev/null
}

demo_off() {
  "$ADB" shell am broadcast -a com.android.systemui.demo -e command exit >/dev/null
  "$ADB" shell settings put global sysui_demo_allowed 0
}

viewport() {
  case "$1" in
    phone) "$ADB" shell wm size 1080x1990 && "$ADB" shell wm density 420 ;;
    tablet) "$ADB" shell wm size reset && "$ADB" shell wm density reset ;;
    *) echo "viewport phone|tablet" >&2; return 1 ;;
  esac
}

# The ROM draws a multi-window handle in the status bar even in demo mode, so the bar (70 px on
# both viewports) is cropped off rather than shown.
shot() {
  local set="$1" name="$2" crop="${3:-70}" raw
  raw="$(mktemp -t store-shot)"
  mkdir -p "$STORE_ASSETS/$set"
  "$ADB" exec-out screencap -p > "$raw"
  python3 -I "$(dirname "${BASH_SOURCE[0]}")/finish.py" "$raw" "$STORE_ASSETS/$set/$name.png" "$crop"
  rm -f "$raw"
}

capture_reset() {
  "$ADB" shell wm size reset >/dev/null 2>&1
  "$ADB" shell wm density reset >/dev/null 2>&1
  demo_off >/dev/null 2>&1
}

trap capture_reset EXIT
