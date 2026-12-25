#!/usr/bin/env bash
set -euo pipefail

package=ru.bruce.dispatcherinbox
runner="$package.test/androidx.test.runner.AndroidJUnitRunner"
old_url=https://github.com/dedtsss/dispatcher-android-inbox/releases/download/v0.6.15/catching-0.6.15-release.apk
old_sha=3c6b3e4ea1679a1f8072b647af3c9185ff49c042de9b96fff776353f9f017cd3
old_source=de27f435870c4ab11a5d1df978b3e0f1e1db4c6c
signer=873bc4580e6d0387a37a155f5c6a6adba71d10408f53fd9d1e8834d54045a645
build_tools=${ANDROID_BUILD_TOOLS:-"${ANDROID_HOME:?Нужен Android SDK}/build-tools/35.0.0"}
evidence=upgrade-evidence
work=${RUNNER_TEMP:-${TMPDIR:-/tmp}}/catching-published-v0615
old="$work/catching-0.6.15-release.apk"
new=apk/release/app-release.apk

verify_apk() {
  local apk=$1 code=$2 version=$3 label=$4
  "$build_tools/aapt" dump badging "$apk" > "$evidence/$label-badging.txt"
  grep -Fq "package: name='$package' versionCode='$code' versionName='$version'" "$evidence/$label-badging.txt"
  "$build_tools/apksigner" verify --verbose --print-certs "$apk" > "$evidence/$label-signer.txt"
  grep -Fxq "Signer #1 certificate SHA-256 digest: $signer" "$evidence/$label-signer.txt"
}

if [ "${1:-}" != --verify-baseline ]; then
  # Ни установка на подключённый телефон, ни удаление его данных отсюда не допускаются.
  [ "${GITHUB_ACTIONS:-}" = true ] && [ "${GITHUB_REPOSITORY:-}" = dedtsss/dispatcher-android-inbox ]
fi

mkdir -p "$evidence" "$work"
curl --fail --silent --show-error --location --proto '=https' --proto-redir '=https' \
  --retry 2 --max-time 90 --output "$old" "$old_url"
printf '%s  %s\n' "$old_sha" "$old" | sha256sum --check
verify_apk "$old" 21 0.6.15 published-v0615
{
  printf 'publishedRelease=%s\npublishedSource=%s\npublishedSha256=%s\n' "$old_url" "$old_source" "$old_sha"
  printf 'package=%s\nsignerSha256=%s\n' "$package" "$signer"
} > "$evidence/published-v0615-proof.txt"
[ "${1:-}" != --verify-baseline ] || exit 0

# Проверяем APK из того же каталога подписи/QA, который затем экспортируется без пересборки.
cmp "$new" release/catching-0.6.18-release.apk
grep -Fxq "${GITHUB_SHA:?Нужен source SHA CI}" release/source-head.txt
(cd release && sha256sum --check SHA256SUMS)
verify_apk "$new" 24 0.6.18 published-upgrade-candidate
{
  printf 'candidateSource=%s\n' "$GITHUB_SHA"
  printf 'candidateSha256=%s\n' "$(sha256sum "$new" | cut -d ' ' -f1)"
} >> "$evidence/published-v0615-proof.txt"

# Используем уже запущенный чистый AVD после исторических тестов.
test "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" = 1
scripts/ci/prepare-android-offline.sh "$evidence/published-v0615-offline.txt"
if adb shell pm path "$package" | grep '^package:'; then
  echo 'Проверка точного выпуска требует чистого AVD после исторических сценариев' >&2
  exit 1
fi

adb install "$old" | tee "$evidence/published-v0615-install.txt"
adb install apk/androidTest/debug/app-debug-androidTest.apk
adb shell dumpsys package "$package" > "$evidence/published-v0615-installed-before.txt"
grep -Eq '^[[:space:]]*versionCode=21([[:space:]]|$)' "$evidence/published-v0615-installed-before.txt"
grep -Eq '^[[:space:]]*versionName=0\.6\.15([[:space:]]|$)' "$evidence/published-v0615-installed-before.txt"
timeout 120s adb shell am instrument -w -e historicalDriveAccount true \
  -e class ru.bruce.dispatcherinbox.HistoricalSeedTest#seedWithHistoricalRoom "$runner" \
  | tee "$evidence/published-v0615-before-upgrade.txt"
grep -Fq 'OK (1 test)' "$evidence/published-v0615-before-upgrade.txt"

adb shell am force-stop "$package"
# Без промежуточного uninstall/clear или понижения версии.
adb install -r "$new" | tee "$evidence/published-v0615-replace.txt"
adb shell dumpsys package "$package" > "$evidence/published-v0615-installed-after.txt"
grep -Eq '^[[:space:]]*versionCode=24([[:space:]]|$)' "$evidence/published-v0615-installed-after.txt"
grep -Eq '^[[:space:]]*versionName=0\.6\.18([[:space:]]|$)' "$evidence/published-v0615-installed-after.txt"
timeout 120s adb shell am instrument -w -e historicalDuration true -e historicalDrive true -e historicalDriveAccount true \
  -e class ru.bruce.dispatcherinbox.MigrationTest "$runner" | tee "$evidence/published-v0615-verify.txt"
grep -Fq 'OK (1 test)' "$evidence/published-v0615-verify.txt"
adb shell am start -W -n "$package/.MainActivity" | tee "$evidence/published-v0615-start.txt"
grep -Fq 'Status: ok' "$evidence/published-v0615-start.txt"
adb shell pidof "$package" > "$evidence/published-v0615-pid.txt"
printf 'installOver=passed\npreservedRoom=queued,error,synced,original-sha256,checkpoint,settings\n' >> "$evidence/published-v0615-proof.txt"

# Только после install-over: штатные capture-тесты начинают с независимой чистой копии.
adb uninstall "$package"
adb uninstall "$package.test"
