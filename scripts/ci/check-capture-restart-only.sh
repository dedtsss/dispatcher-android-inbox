#!/usr/bin/env bash
set -Eeuo pipefail

if [[ "${GITHUB_ACTIONS:-}" != true || "${GITHUB_REPOSITORY:-}" != dedtsss/dispatcher-android-inbox || "${GITHUB_EVENT_NAME:-}" != workflow_dispatch ]]; then
  echo 'Сценарий запускается только по явной команде в GitHub Actions своего репозитория' >&2
  exit 1
fi
case "${GITHUB_REF:-}" in
  refs/heads/qa/catching-restart-*) ;;
  *) echo 'Целевая проверка разрешена только в отдельной ветке qa/catching-restart-*' >&2; exit 1 ;;
esac
test "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" = 1

pkg=ru.bruce.dispatcherinbox
runner="$pkg.test/androidx.test.runner.AndroidJUnitRunner"
evidence=restart-only-evidence
mkdir -p "$evidence"
printf '%s\n' "${GITHUB_SHA:?Нужен проверенный SHA}" > "$evidence/source-head.txt"
sha256sum app/build/outputs/apk/debug/app-debug.apk \
  app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk > "$evidence/debug-apks.sha256"

collect() {
  adb logcat -d -s CatchingRestartTest WM-ForceStopRunnable WM-WorkerWrapper AndroidRuntime \
    | tail -n 250 > "$evidence/restart-logcat.txt" || true
  adb pull "/sdcard/Android/data/$pkg/files/catching-evidence/restart-pending-capture.txt" \
    "$evidence/restart-pending-capture.txt" || true
}
trap collect EXIT

test -z "$(adb shell pm path "$pkg" | tr -d '\r')"
adb install app/build/outputs/apk/debug/app-debug.apk
adb install app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell pm grant "$pkg" android.permission.RECORD_AUDIO
adb shell pm grant "$pkg" android.permission.POST_NOTIFICATIONS
scripts/ci/prepare-android-offline.sh "$evidence/network-before.txt"

timeout 90s adb shell am instrument -w -e class \
  "$pkg.RecordingLifecycleTest#seedOfflineHandoffForProcessRestart" "$runner" | tee "$evidence/seed.txt"
grep -Fq 'OK (1 test)' "$evidence/seed.txt"

adb shell am force-stop "$pkg"
adb shell dumpsys package "$pkg" | grep 'stopped=' > "$evidence/package-after-force-stop.txt"
grep -Fq 'stopped=true' "$evidence/package-after-force-stop.txt"

timeout 90s adb shell am instrument -w -e class \
  "$pkg.ProcessRestartTest#pendingAudioIsRecoveredOnceAfterForceStop" "$runner" | tee "$evidence/restart.txt"
grep -Fq 'OK (1 test)' "$evidence/restart.txt"
