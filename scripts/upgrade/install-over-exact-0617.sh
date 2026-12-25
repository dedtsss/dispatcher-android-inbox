#!/usr/bin/env bash
set -euo pipefail

package=ru.bruce.dispatcherinbox
runner="$package.test/androidx.test.runner.AndroidJUnitRunner"
old_url=https://github.com/dedtsss/dispatcher-android-inbox/actions/runs/50586829314/artifacts/17350787994
old_sha=ed2feb2bbe5e33334b7965a8263a405c4b22d5d27988d008b34750802928f646
old_source=5e0b4038e21390bec33abcaec8ba5bbb393da6c1
signer=873bc4580e6d0387a37a155f5c6a6adba71d10408f53fd9d1e8834d54045a645
build_tools=${ANDROID_BUILD_TOOLS:-"${ANDROID_HOME:?Нужен Android SDK}/build-tools/35.0.0"}
evidence=upgrade-evidence
work=${RUNNER_TEMP:-${TMPDIR:-/tmp}}/catching-published-v0617
old="$work/catching-0.6.17-release.apk"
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
gh api "repos/dedtsss/dispatcher-android-inbox/actions/artifacts/17350787994/zip" > "$work/old.zip"
printf '%s  %s\n' 548c7178bc2394280d0327659341eb39644395c52ec18c60f3bbcf73f07aea68 "$work/old.zip" | sha256sum --check
unzip -p "$work/old.zip" catching-0.6.17-release.apk > "$old"
unzip -p "$work/old.zip" source-head.txt | grep -Fxq "$old_source"
printf '%s  %s\n' "$old_sha" "$old" | sha256sum --check
verify_apk "$old" 23 0.6.17 published-v0617
{
  printf 'publishedRelease=%s\npublishedSource=%s\npublishedSha256=%s\n' "$old_url" "$old_source" "$old_sha"
  printf 'package=%s\nsignerSha256=%s\n' "$package" "$signer"
} > "$evidence/published-v0617-proof.txt"
[ "${1:-}" != --verify-baseline ] || exit 0

# Проверяем APK из того же каталога подписи/QA, который затем экспортируется без пересборки.
cmp "$new" release/catching-0.6.19-release.apk
grep -Fxq "${GITHUB_SHA:?Нужен source SHA CI}" release/source-head.txt
(cd release && sha256sum --check SHA256SUMS)
verify_apk "$new" 25 0.6.19 published-upgrade-candidate
{
  printf 'candidateSource=%s\n' "$GITHUB_SHA"
  printf 'candidateSha256=%s\n' "$(sha256sum "$new" | cut -d ' ' -f1)"
} >> "$evidence/published-v0617-proof.txt"

# Используем уже запущенный чистый AVD после исторических тестов.
test "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" = 1
scripts/ci/prepare-android-offline.sh "$evidence/published-v0617-offline.txt"
if adb shell pm path "$package" | grep '^package:'; then
  echo 'Проверка точного выпуска требует чистого AVD после исторических сценариев' >&2
  exit 1
fi

adb install "$old" | tee "$evidence/published-v0617-install.txt"
adb install apk/androidTest/debug/app-debug-androidTest.apk
adb shell dumpsys package "$package" > "$evidence/published-v0617-installed-before.txt"
grep -Eq '^[[:space:]]*versionCode=23([[:space:]]|$)' "$evidence/published-v0617-installed-before.txt"
grep -Eq '^[[:space:]]*versionName=0\.6\.17([[:space:]]|$)' "$evidence/published-v0617-installed-before.txt"
timeout 120s adb shell am instrument -w -e historicalDriveAccount true \
  -e class ru.bruce.dispatcherinbox.HistoricalSeedTest#seedWithHistoricalRoom "$runner" \
  | tee "$evidence/published-v0617-before-upgrade.txt"
grep -Fq 'OK (1 test)' "$evidence/published-v0617-before-upgrade.txt"

adb shell am force-stop "$package"
# Без промежуточного uninstall/clear или понижения версии.
adb install -r "$new" | tee "$evidence/published-v0617-replace.txt"
adb shell dumpsys package "$package" > "$evidence/published-v0617-installed-after.txt"
grep -Eq '^[[:space:]]*versionCode=25([[:space:]]|$)' "$evidence/published-v0617-installed-after.txt"
grep -Eq '^[[:space:]]*versionName=0\.6\.19([[:space:]]|$)' "$evidence/published-v0617-installed-after.txt"
timeout 120s adb shell am instrument -w -e historicalDuration true -e historicalDrive true -e historicalDriveAccount true \
  -e class ru.bruce.dispatcherinbox.MigrationTest "$runner" | tee "$evidence/published-v0617-verify.txt"
grep -Fq 'OK (1 test)' "$evidence/published-v0617-verify.txt"
adb shell am start -W -n "$package/.MainActivity" | tee "$evidence/published-v0617-start.txt"
grep -Fq 'Status: ok' "$evidence/published-v0617-start.txt"
adb shell pidof "$package" > "$evidence/published-v0617-pid.txt"
printf 'installOver=passed\npreservedRoom=queued,error,synced,original-sha256,checkpoint,settings\n' >> "$evidence/published-v0617-proof.txt"

# Только после install-over: штатные capture-тесты начинают с независимой чистой копии.
adb uninstall "$package"
adb uninstall "$package.test"
