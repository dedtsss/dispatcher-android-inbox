#!/usr/bin/env bash
set -euo pipefail

[ "${GITHUB_ACTIONS:-}" = true ] && [ "${GITHUB_REPOSITORY:-}" = dedtsss/dispatcher-android-inbox ]
test "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" = 1
test "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 35
test "$(adb shell settings get global airplane_mode_on | tr -d '\r')" = 1

pkg=ru.bruce.dispatcherinbox
mkdir -p evidence
status=0
timeout 150s adb shell am instrument -w -e syntheticProjectionQa true \
  -e class "$pkg.ProjectionConsentDeviceTest,$pkg.ScreenshotDraftTest" \
  "$pkg.test/androidx.test.runner.AndroidJUnitRunner" | tee projection-system.txt || status=$?
adb pull "/sdcard/Android/data/$pkg/files/catching-evidence/projection-consent-phases.txt" evidence/ || true
adb pull "/sdcard/Android/data/$pkg/files/catching-evidence/projection-fixture-frame.png" evidence/ || true
adb logcat -d -s CatchingProjectionQA:I CatchingProjection:I MediaProjectionManagerService:I AtomicFile:W > evidence/projection-consent-logcat.txt
test "$status" = 0
grep -Fq 'OK (2 tests)' projection-system.txt
grep -Fq 'PASS real-android-dialog-and-real-frame; no-save-no-send' evidence/projection-consent-phases.txt
test -s evidence/projection-fixture-frame.png
test "$(grep -Fc 'terminal=FRAME_READY' evidence/projection-consent-logcat.txt)" = 1
test "$(grep -Fc 'terminal=DECLINED' evidence/projection-consent-logcat.txt)" = 1
test "$(grep -Fc 'terminal=' evidence/projection-consent-logcat.txt)" = 2
grep -Fq 'stage_durable_draft' evidence/projection-consent-logcat.txt
