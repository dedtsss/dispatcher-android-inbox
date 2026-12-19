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
seed_task=
collect() {
  if [[ -n "$seed_task" ]]; then
    # Abort only the synthetic app on this fresh, explicitly checked AVD.
    adb shell am force-stop "$pkg" >/dev/null 2>&1 || true
    kill "$seed_task" 2>/dev/null || true
    wait "$seed_task" 2>/dev/null || true
  fi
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

seed_class="$pkg.RecordingLifecycleTest#seedOfflineHandoffForProcessRestart"
expected_count=1
seed_limit=90
if [[ "${RESTART_WITH_LIFECYCLE_CONTEXT:-false}" == true ]]; then
  # The same six adjacent lifecycle tests, not the entire release suite.
  seed_class="$pkg.RecordingLifecycleTest"
  expected_count=6
  seed_limit=180
fi
# The listener holds the completed test runner until the shell actually kills the old app PID.
timeout "$((seed_limit + 5))"s adb shell am instrument -w -e class "$seed_class" \
  -e listener "$pkg.CaptureRestartStopListener" -e captureRestartExpectedCount "$expected_count" \
  "$runner" > "$evidence/seed.txt" 2>&1 &
seed_task=$!

deadline=$((SECONDS + seed_limit))
stopped=false
while kill -0 "$seed_task" 2>/dev/null && (( SECONDS < deadline )); do
  if boundary="$(timeout 10s adb shell sh -s "$pkg" "$expected_count" <<'ANDROID'
pkg=$1
expected_count=$2
path="/sdcard/Android/data/$pkg/files/catching-evidence/restart-ready.txt"
[ -f "$path" ] || exit 78
IFS=' ' read -r expected_pid tests work_id observed_elapsed < "$path" || exit 78
[ "$tests" = "$expected_count" ] && [ -n "$work_id" ] && [ -n "$observed_elapsed" ] || exit 79
pid=$(pidof "$pkg") || exit 80
[ -n "$pid" ] && [ "$pid" = "$expected_pid" ] || exit 80
device_boot=$(cut -d ' ' -f 1 /proc/uptime) || exit 79
# Linux uptime and Android elapsedRealtime() use the same boot-time clock.
case "$observed_elapsed" in ''|*[!0-9]*) exit 79 ;; esac
boot_seconds=${device_boot%.*}
boot_fraction=${device_boot#*.}
case "$boot_seconds" in ''|*[!0-9]*) exit 79 ;; esac
case "$boot_fraction" in [0-9][0-9]) ;; *) exit 79 ;; esac
snapshot_age_ms=$((boot_seconds * 1000 + ${boot_fraction#0} * 10 - observed_elapsed))
printf 'oldPid=%s\ndeviceBeforeForceStopBootSeconds=%s\nworkId=%s\nworkRunningObservedElapsedMs=%s\nsnapshotAgeMs=%s\npassedTests=%s\n' \
  "$pid" "$device_boot" "$work_id" "$observed_elapsed" "$snapshot_age_ms" "$tests"
# The uptime sample is rounded to a hundredth of a second.
[ "$snapshot_age_ms" -ge -9 ] && [ "$snapshot_age_ms" -le 3000 ] || exit 81
am force-stop "$pkg"
ANDROID
  )"; then
    printf '%s\n' "$boundary" > "$evidence/force-stop-boundary.txt"
    stopped=true
    break
  else
    rc=$?
    if [[ "$rc" != 78 ]]; then
      printf 'forceStopGuardExit=%s\n%s\n' "$rc" "$boundary" > "$evidence/force-stop-boundary.txt"
      break
    fi
  fi
  sleep 0.2
done
capture_logs restart-logcat-before-relaunch.txt
pull_phase restart-trace-seed-accepted.txt
pull_phase restart-trace-seed-before-force-stop.txt
pull_phase restart-ready.txt
if [[ "$stopped" != true ]]; then
  cat "$evidence/seed.txt"
  echo 'Нет подтверждения: живой старый PID с точной работой RUNNING не был остановлен' >&2
  exit 1
fi
# Android can return a nonzero instrumentation exit because force-stop intentionally kills it.
wait "$seed_task" || true
seed_task=
test -z "$(adb shell pidof "$pkg" | tr -d '\r' || true)"
adb shell dumpsys package "$pkg" | grep 'stopped=' > "$evidence/package-after-force-stop.txt"
grep -Fq 'stopped=true' "$evidence/package-after-force-stop.txt"

timeout 90s adb shell am instrument -w -e class \
  "$pkg.ProcessRestartTest#pendingAudioIsRecoveredOnceAfterForceStop" "$runner" | tee "$evidence/restart.txt"
grep -Fq 'OK (1 test)' "$evidence/restart.txt"
