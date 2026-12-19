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

capture_logs() {
  adb logcat -d -v epoch -s CatchingRestartTest CatchingRestartTrace CatchingCapture \
    WM-ForceStopRunnable WM-WorkerWrapper WM-Processor WM-SystemJobService WM-GreedyScheduler AndroidRuntime \
    | tail -n 600 > "$evidence/$1" || true
}
pull_phase() {
  adb pull "/sdcard/Android/data/$pkg/files/catching-evidence/$1" "$evidence/$1" || true
}
collect() {
  capture_logs restart-logcat.txt
  pull_phase restart-trace-first-new-process.txt
  pull_phase restart-pending-capture.txt
}
trap collect EXIT

test -z "$(adb shell pm path "$pkg" | tr -d '\r')"
adb install app/build/outputs/apk/debug/app-debug.apk
adb install app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell pm grant "$pkg" android.permission.RECORD_AUDIO
adb shell pm grant "$pkg" android.permission.POST_NOTIFICATIONS
scripts/ci/prepare-android-offline.sh "$evidence/network-before.txt"

if [[ "${RESTART_WITH_LIFECYCLE_CONTEXT:-false}" == true ]]; then
  # Воспроизводим тот же порядок шести проверок вокруг RUNNING seed, не весь набор релиза.
  timeout 180s adb shell am instrument -w -e class \
    "$pkg.RecordingLifecycleTest" "$runner" | tee "$evidence/seed.txt"
  grep -Fq 'OK (6 tests)' "$evidence/seed.txt"
else
  timeout 90s adb shell am instrument -w -e class \
    "$pkg.RecordingLifecycleTest#seedOfflineHandoffForProcessRestart" "$runner" | tee "$evidence/seed.txt"
  grep -Fq 'OK (1 test)' "$evidence/seed.txt"
fi

{
  date -u '+hostBeforeForceStop=%Y-%m-%dT%H:%M:%S.%NZ'
  # /proc/uptime uses boot time, as does SystemClock.elapsedRealtime().
  # No separate pull or log dump before force-stop; both would delay the stop.
  adb shell "printf 'oldPid='; pidof '$pkg' || true; printf 'deviceBeforeForceStopBootSeconds='; cut -d ' ' -f 1 /proc/uptime; am force-stop '$pkg'"
} > "$evidence/force-stop-boundary.txt"
capture_logs restart-logcat-before-relaunch.txt
pull_phase restart-trace-seed-accepted.txt
pull_phase restart-trace-seed-before-force-stop.txt
adb shell dumpsys package "$pkg" | grep 'stopped=' > "$evidence/package-after-force-stop.txt"
grep -Fq 'stopped=true' "$evidence/package-after-force-stop.txt"

timeout 90s adb shell am instrument -w -e class \
  "$pkg.ProcessRestartTest#pendingAudioIsRecoveredOnceAfterForceStop" "$runner" | tee "$evidence/restart.txt"
grep -Fq 'OK (1 test)' "$evidence/restart.txt"
