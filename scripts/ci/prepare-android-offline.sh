#!/usr/bin/env bash
set -Eeuo pipefail

command -v adb >/dev/null
evidence_file=${1:-connectivity-offline.txt}
adb shell svc wifi disable
# google_apis AVD не содержит telephony service, поэтому `svc data disable`
# там завершается ошибкой. Airplane mode отключает transports и на AVD без модема.
adb shell cmd connectivity airplane-mode enable
timeout 30s bash -c 'until [[ "$(adb shell settings get global airplane_mode_on | tr -d "\r")" == 1 ]]; do sleep 1; done'
[[ "$(adb shell settings get global airplane_mode_on | tr -d '\r')" == 1 ]] || {
  echo "Не удалось включить airplane mode на Android" >&2
  exit 1
}
adb shell dumpsys connectivity > "$evidence_file"
if grep -Eq 'NetworkAgentInfo\{[^}]*CONNECTED' "$evidence_file"; then
  echo "В Android осталась активная сеть после отключения transport" >&2
  exit 1
fi
