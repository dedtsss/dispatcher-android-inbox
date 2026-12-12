#!/usr/bin/env bash
set -Eeuo pipefail

repo_root=$(git rev-parse --show-toplevel)
cd "$repo_root"

[[ "${CI_PIPELINE_EVENT:-}" == manual ]] || { echo "Ожидался ручной Woodpecker запуск" >&2; exit 2; }
[[ "${CI_COMMIT_BRANCH:-}" == issue-7-drive-inbox ]] || { echo "Разрешена только ветка issue-7-drive-inbox" >&2; exit 2; }
head=$(git rev-parse HEAD)
[[ "$head" == "${CI_COMMIT_SHA:-}" ]] || { echo "SHA checkout не совпадает с CI_COMMIT_SHA" >&2; exit 2; }

lock_file=/run/locks/android-heavy.lock
artifact_root=/ci-artifacts
[[ -f "$lock_file" && -w "$lock_file" ]] || { echo "Нет подготовленного общего Hangar lock-файла" >&2; exit 2; }
[[ -d "$artifact_root" && -w "$artifact_root" ]] || { echo "Нет приватного каталога артефактов Catching на Hangar" >&2; exit 2; }
command -v flock >/dev/null
command -v adb >/dev/null
command -v avdmanager >/dev/null
command -v sdkmanager >/dev/null
[[ -c /dev/kvm && -r /dev/kvm && -w /dev/kvm ]] || { echo "Hangar agent не предоставил доступ к /dev/kvm" >&2; exit 2; }
memory_limit=$(cat /sys/fs/cgroup/memory.max 2>/dev/null || true)
[[ "$memory_limit" =~ ^[0-9]+$ ]] || { echo "Для шага не задан конечный cgroup memory limit" >&2; exit 2; }
(( memory_limit >= 4294967296 && memory_limit <= 6442450944 )) || { echo "Cgroup RAM должен быть ограничен диапазоном 4–6 GiB" >&2; exit 2; }
cpu_quota=$(awk 'NR == 1 { print $1 " " $2 }' /sys/fs/cgroup/cpu.max 2>/dev/null || true)
read -r quota period <<< "$cpu_quota"
[[ "$quota" =~ ^[0-9]+$ && "$period" =~ ^[0-9]+$ ]] || { echo "Для шага не задан конечный cgroup CPU quota" >&2; exit 2; }
(( quota * 10 >= period * 20 && quota <= period * 4 )) || { echo "Cgroup CPU должен быть ограничен диапазоном 2–4 CPU" >&2; exit 2; }
available_bytes=$(df -PB1 "$artifact_root" | awk 'NR == 2 { print $4 }')
[[ "$available_bytes" =~ ^[0-9]+$ ]] && (( available_bytes >= 1073741824 )) || { echo "Для APK и evidence требуется не менее 1 GiB свободного места" >&2; exit 2; }

exec 9<>"$lock_file"
echo "Ожидание общей блокировки Android build/emulator"
flock -w "${ANDROID_LOCK_WAIT_SECONDS:-7200}" 9 || { echo "Истекло ожидание общей блокировки Android" >&2; exit 3; }
echo "Получена общая блокировка; весь build и AVD остаются под ней"

run_id=${CI_PIPELINE_NUMBER:-manual}
[[ "$run_id" =~ ^[0-9]+$ || "$run_id" == manual ]] || { echo "Некорректный Woodpecker pipeline number" >&2; exit 2; }
run_dir="$artifact_root/${head}-${run_id}"
mkdir "$run_dir" || { echo "Каталог этого SHA уже существует; перезапись запрещена" >&2; exit 4; }
mkdir -p "$run_dir/evidence"
emulator_name="catching7-${head:0:12}"
emulator_pid=""
cleanup() {
  if [[ -n "$emulator_pid" ]]; then
    adb emu kill >/dev/null 2>&1 || true
    kill "$emulator_pid" >/dev/null 2>&1 || true
    wait "$emulator_pid" >/dev/null 2>&1 || true
  fi
}
trap cleanup EXIT

[[ "$(id -u)" == 0 ]] || { echo "Образ Android SDK должен запускаться как root для ephemeral emulator runtime packages" >&2; exit 2; }
apt-get update > "$run_dir/evidence/apt-update.log" 2>&1
DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends \
  libxtst6 libnss3-dev libnspr4 libxss1 libasound2 libatk-bridge2.0-0 \
  libgtk-3-0 libgdk-pixbuf2.0-0 libpulse0 libglu1-mesa \
  > "$run_dir/evidence/apt-install.log" 2>&1

set +o pipefail
yes | sdkmanager --licenses > "$run_dir/evidence/android-licenses.log" 2>&1
sdk_status=${PIPESTATUS[1]}
set -o pipefail
(( sdk_status == 0 )) || { echo "Не приняты Android SDK licenses" >&2; exit 11; }
sdkmanager --install \
  "platforms;android-35" "platforms;android-36" "build-tools;35.0.0" "emulator" "platform-tools" \
  "system-images;android-35;google_apis;x86_64" \
  > "$run_dir/evidence/android-sdk.log" 2>&1 || {
    tail -n 80 "$run_dir/evidence/android-sdk.log" >&2
    exit 11
  }
command -v emulator >/dev/null
emulator -accel-check

export DISPATCHER_UNSIGNED_RELEASE=true
./gradlew --no-daemon --console=plain --max-workers=2 \
  testReleaseUnitTest lintRelease assembleRelease assembleDebug assembleDebugAndroidTest \
  > "$run_dir/evidence/gradle.log" 2>&1 || {
    tail -n 120 "$run_dir/evidence/gradle.log" >&2
    exit 10
  }
python3 scripts/ci/verify_room_schemas.py | tee "$run_dir/evidence/room-schemas.txt"

avdmanager create avd --force --name "$emulator_name" \
  --package "system-images;android-35;google_apis;x86_64" --device pixel_2 \
  > "$run_dir/evidence/avd-create.txt" <<<'no'
emulator -avd "$emulator_name" -no-window -no-audio -no-boot-anim -no-snapshot \
  -gpu swiftshader_indirect -memory 2048 -cores 2 -accel on \
  > "$run_dir/evidence/emulator.log" 2>&1 &
emulator_pid=$!
adb wait-for-device
timeout 300s bash -c 'until [[ "$(adb shell getprop sys.boot_completed | tr -d "\r")" == 1 ]]; do sleep 2; done'
set_offline() {
  adb shell svc wifi disable
  # Образ google_apis AVD не содержит telephony service, поэтому `svc data`
  # завершается ошибкой `Can't find service: phone`. Airplane mode отключает
  # сетевые transport независимо от наличия модема; проверка active network
  # ниже остаётся обязательной.
  adb shell cmd connectivity airplane-mode enable
  timeout 30s bash -c 'until [[ "$(adb shell settings get global airplane_mode_on | tr -d "\r")" == 1 ]]; do sleep 1; done'
  [[ "$(adb shell settings get global airplane_mode_on | tr -d "\r")" == 1 ]] || {
    echo "Не удалось подготовить AVD offline" >&2
    return 1
  }
  adb shell dumpsys connectivity > "$run_dir/evidence/connectivity-offline.txt"
  if grep -Eq 'NetworkAgentInfo\{[^}]*CONNECTED' "$run_dir/evidence/connectivity-offline.txt"; then
    echo "В AVD осталась активная сеть после отключения transport" >&2
    return 1
  fi
}
set_offline

debug_apk=app/build/outputs/apk/debug/app-debug.apk
test_apk=app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
unsigned_apk=app/build/outputs/apk/release/app-release-unsigned.apk
for apk in "$debug_apk" "$test_apk" "$unsigned_apk"; do [[ -s "$apk" ]] || { echo "Не найден ожидаемый APK: $apk" >&2; exit 12; }; done
"$ANDROID_HOME/build-tools/35.0.0/aapt" dump badging "$unsigned_apk" > "$run_dir/evidence/unsigned-package.txt"
grep -q "package: name='ru.bruce.dispatcherinbox' versionCode='20' versionName='0.6.14'" "$run_dir/evidence/unsigned-package.txt"
if "$ANDROID_HOME/build-tools/35.0.0/apksigner" verify "$unsigned_apk" >/dev/null 2>&1; then
  echo "Release APK неожиданно подписан; это должен быть unsigned output" >&2
  exit 12
fi
"$ANDROID_HOME/build-tools/35.0.0/apksigner" verify --verbose --print-certs "$debug_apk" > "$run_dir/evidence/debug-certificate.txt"
"$ANDROID_HOME/build-tools/35.0.0/apksigner" verify --verbose --print-certs "$test_apk" > "$run_dir/evidence/test-certificate.txt"
debug_cert=$(grep -Eo 'SHA-256 digest: [[:xdigit:]]+' "$run_dir/evidence/debug-certificate.txt" | head -n1)
test_cert=$(grep -Eo 'SHA-256 digest: [[:xdigit:]]+' "$run_dir/evidence/test-certificate.txt" | head -n1)
[[ -n "$debug_cert" && "$debug_cert" == "$test_cert" ]] || { echo "debug APK и test APK подписаны по-разному" >&2; exit 12; }
printf '%s\n' "$debug_cert" > "$run_dir/evidence/debug-signer-sha256.txt"

adb install -r "$debug_apk"
adb install -r "$test_apk"
adb shell pm grant ru.bruce.dispatcherinbox android.permission.RECORD_AUDIO
adb shell pm grant ru.bruce.dispatcherinbox android.permission.POST_NOTIFICATIONS

# Отдельный install-over сценарий: тестовая фикстура создаёт записи, исходный
# debug APK закрывается, затем устанавливается поверх с сохранением app data.
runner=ru.bruce.dispatcherinbox.test/androidx.test.runner.AndroidJUnitRunner
timeout 120s adb shell am instrument -w -e class \
  'ru.bruce.dispatcherinbox.HistoricalSeedTest#seedWithHistoricalRoom' "$runner" \
  | tee "$run_dir/evidence/install-over-seed.txt"
grep -q 'OK (1 test)' "$run_dir/evidence/install-over-seed.txt"
adb shell am force-stop ru.bruce.dispatcherinbox
adb install -r "$debug_apk" | tee "$run_dir/evidence/install-over.txt"
grep -q 'Success' "$run_dir/evidence/install-over.txt"
timeout 120s adb shell am instrument -w -e class \
  'ru.bruce.dispatcherinbox.MigrationTest#actualInstallOverPreservesData' "$runner" \
  | tee "$run_dir/evidence/install-over-verify.txt"
grep -q 'OK (1 test)' "$run_dir/evidence/install-over-verify.txt"

suite='ru.bruce.dispatcherinbox.DriveConnectionTest,ru.bruce.dispatcherinbox.CaptureIntegrationTest,ru.bruce.dispatcherinbox.AssistantIntegrationTest,ru.bruce.dispatcherinbox.LocalCommitUiTest,ru.bruce.dispatcherinbox.QueueArchiveUiTest,ru.bruce.dispatcherinbox.AssistantSurfaceUiTest,ru.bruce.dispatcherinbox.RecordingLevelUiTest,ru.bruce.dispatcherinbox.TabTransitionTest,ru.bruce.dispatcherinbox.UpdateRecoveryTest,ru.bruce.dispatcherinbox.UpdateResultRecoveryTest,ru.bruce.dispatcherinbox.RecordingLifecycleTest'
timeout 900s adb shell am instrument -w -e class "$suite" \
  ru.bruce.dispatcherinbox.test/androidx.test.runner.AndroidJUnitRunner \
  | tee "$run_dir/evidence/instrumentation.txt"
grep -q 'OK (' "$run_dir/evidence/instrumentation.txt"
timeout 360s adb shell am instrument -w -e class ru.bruce.dispatcherinbox.ProcessRestartTest ru.bruce.dispatcherinbox.test/androidx.test.runner.AndroidJUnitRunner | tee "$run_dir/evidence/restart.txt"
grep -q 'OK (' "$run_dir/evidence/restart.txt"
timeout 360s adb shell am instrument -w -e class ru.bruce.dispatcherinbox.SyncReliabilityTest ru.bruce.dispatcherinbox.test/androidx.test.runner.AndroidJUnitRunner | tee "$run_dir/evidence/sync-reliability.txt"
grep -q 'OK (' "$run_dir/evidence/sync-reliability.txt"
adb logcat -d > "$run_dir/evidence/logcat-after-suite.txt"
adb pull /sdcard/Android/data/ru.bruce.dispatcherinbox/files/catching-evidence \
  "$run_dir/evidence/app" >/dev/null

# Отдельные вызовы процесса до и после настоящего adb reboot.
timeout 120s adb shell am instrument -w -e class \
  'ru.bruce.dispatcherinbox.WorkRebootRecoveryTest#seedBeforeReboot' \
  ru.bruce.dispatcherinbox.test/androidx.test.runner.AndroidJUnitRunner \
  | tee "$run_dir/evidence/reboot-seed.txt"
grep -q 'OK (' "$run_dir/evidence/reboot-seed.txt"
adb pull /sdcard/Android/data/ru.bruce.dispatcherinbox/files/catching-evidence \
  "$run_dir/evidence/reboot-seed" >/dev/null
adb reboot
adb wait-for-device
timeout 300s bash -c 'until [[ "$(adb shell getprop sys.boot_completed | tr -d "\r")" == 1 ]]; do sleep 2; done'
# Повторно проверить offline после перезапуска, не доверяя сохранению настроек AVD.
set_offline
timeout 120s adb shell am instrument -w -e class \
  'ru.bruce.dispatcherinbox.WorkRebootRecoveryTest#verifyAfterRebootWithoutManualSchedule' \
  ru.bruce.dispatcherinbox.test/androidx.test.runner.AndroidJUnitRunner \
  | tee "$run_dir/evidence/reboot-verify.txt"
grep -q 'OK (' "$run_dir/evidence/reboot-verify.txt"
adb pull /sdcard/Android/data/ru.bruce.dispatcherinbox/files/catching-evidence \
  "$run_dir/evidence/reboot-verify" >/dev/null

adb shell dumpsys jobscheduler > "$run_dir/evidence/reboot-jobs.txt"
adb shell dumpsys package ru.bruce.dispatcherinbox > "$run_dir/evidence/installed-package.txt"
payload_bytes=$(( $(stat -c %s "$debug_apk") + $(stat -c %s "$test_apk") + $(stat -c %s "$unsigned_apk") ))
evidence_bytes=$(du -sb "$run_dir" | awk '{ print $1 }')
(( evidence_bytes + payload_bytes + 1048576 <= 264431309 )) || { echo "APK и evidence превысят 264431309 bytes; APK не копируются в host storage" >&2; exit 13; }
mkdir -p "$run_dir/apk"
cp "$debug_apk" "$run_dir/apk/app-debug.apk"
cp "$test_apk" "$run_dir/apk/app-debug-androidTest.apk"
cp "$unsigned_apk" "$run_dir/apk/app-release-unsigned.apk"
printf '%s\n' "$head" > "$run_dir/source-head.txt"
(cd "$run_dir" && sha256sum apk/*.apk > SHA256SUMS)
find "$run_dir" -type f -print0 | sort -z | xargs -0 sha256sum > "$run_dir/MANIFEST.sha256"
stored_bytes=$(du -sb "$run_dir" | awk '{ print $1 }')
(( stored_bytes <= 264431309 )) || { echo "Внутренняя ошибка оценки бюджета artifact directory" >&2; exit 13; }
chmod -R a-w "$run_dir"
echo "SUCCESS: exact source $head; unsigned APKs and synthetic reboot evidence saved to private Hangar path."
