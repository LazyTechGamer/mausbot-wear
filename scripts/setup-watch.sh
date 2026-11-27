#!/usr/bin/env bash
# Optional "MausBot classic" mode only: stores a MausBot Bot API key on the watch over adb.
#   bash scripts/setup-watch.sh <watch ip:port> [key-file]
# With a key file the key is read from it; otherwise you are asked for it (input hidden).
# The key travels over adb's stdin only: never in a command line, log or screenshot.
# Optional: URL=https://host:port BOT=<bot id> bash scripts/setup-watch.sh ...  (defaults come from config.properties)
set -euo pipefail
DEV=${1:?usage: bash scripts/setup-watch.sh <watch ip:port> [key-file]}
ADB=${ADB:-adb}
if [ -n "${2:-}" ]; then KEY=$(tr -d '\r\n' < "$2"); else read -r -s -p "MausBot Bot API key: " KEY; echo; fi
[ -n "$KEY" ] || { echo "No key given." >&2; exit 1; }
EXTRA=""
[ -n "${URL:-}" ] && EXTRA="$EXTRA --es url $URL"
[ -n "${BOT:-}" ] && EXTRA="$EXTRA --es bot $BOT"
"$ADB" -s "$DEV" shell am force-stop org.lazytechgamer.mauswatch   # if the app is open, Android would skip setup
"$ADB" -s "$DEV" logcat -c
printf '%s\n' "$KEY" | "$ADB" -s "$DEV" shell "read k; am start -n org.lazytechgamer.mauswatch/.SetupActivity $EXTRA --es key \"\$k\"" >/dev/null
unset KEY
sleep 2
if "$ADB" -s "$DEV" logcat -d -s MausWatch | grep -q MAUSWATCH_SETUP_OK; then
  echo "Watch is set up for MausBot classic."
else
  echo "Setup did not confirm. Check the watch screen, then run: $ADB -s $DEV logcat -d -s MausWatch" >&2; exit 1
fi
