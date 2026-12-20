# Catching 0.6.14 — исправления и подготовка Hangar CI

Основа review-дерева: PR #8, commit `65620f53b41d1c3aedc04358b15aa150117ba900`; package `ru.bruce.dispatcherinbox`, `0.6.14`/code `20`. Рабочий checkout и его незакоммиченный WIP не изменялись.

## Исправления

- Android Actions `45740469727` завершился ошибкой Room `JsonDecodingException` при чтении пустого JSON-схемы. Ошибка чтения подтверждена; само по себе это не доказывает, что причиной была именно гонка. Текущая конфигурация debug/release направляла KAPT в один каталог, а `mustRunAfter` не сериализует отдельные Gradle invocations. Room Gradle Plugin 2.7.2 разводит schema outputs по `debug` и `release`; сохранённые версии 3 и 4 находятся в обоих каталогах. `verify_room_schemas.py` строго требует читаемые схемы 3/4/5, корректные версии и одинаковый `identityHash` вариантов.
- UI instrumentation: ввод на главном экране теперь ищет видимую кнопку и ждёт сфокусированный включённый `EditText`; фикстуры очереди создаются с актуальными timestamp, а селектор архива остаётся прокручиваемым. Lifecycle проверяет время от реально отображённой галочки до закрытия; сохранность ровно одной записи, исходных байтов, очереди и M4A не ослаблена.
- `WorkRebootRecoveryTest` сохраняет проверки offline seed, настоящего системного reboot, Room/WorkManager ID, очереди и checksum оригинала. Подготовка теперь включает режим полёта, выключает Wi-Fi/data, ждёт фактического отсутствия active network и повторно проверяет offline после reboot без переключения сети CI-скриптом.

## Hangar workflow (review-only до допуска инфраструктуры)

`.woodpecker.yml` фильтрует только ручное событие для `issue-7-drive-inbox`; push и pull request не запускают Android pipeline. Один шаг удерживает общий `flock` на время Gradle, эмулятора и reboot-сценария, ограничивает Gradle двумя workers, AVD — двумя cores/2048 MiB, и прекращает работу, если agent не имеет конечных cgroup лимитов CPU/RAM, KVM, SDK tools или приватного artifact mount. В Gradle задаётся `DISPATCHER_UNSIGNED_RELEASE=true`; нет keystore, signer secrets, OAuth, GitHub token, APK upload, release, manifest update или обращения к реальному Drive аккаунту. APK копируются в host storage только после успешных проверок, в каталог, уникальный для source SHA и pipeline number; перезапись запрещена, файлы после записи read-only.

Pipeline пока не запускался. Этот файл не доказывает, что репозиторий подключён к Woodpecker, доверенный режим, точные host mounts, KVM passthrough, cgroup limits и стабильная авторизация реально настроены. При отсутствии любого условия скрипт остановится до сборки или на раннем preflight; обход ограничений не предусмотрен. Android/Gradle/SDK/JVM/emulator на рабочих машинах не запускались.

## Текущий статус

Это точечный review patch, не доказательство готовности к выпуску. Нет зелёного Android CI на этом исходнике, подписанного APK, проверки штатного updater или физической приёмки. PR #8 остаётся открытым и несмерженным. Основной экран и остальные принятые UI-пожелания ещё предстоит отдельно сверить с макетом и исходными комментариями после закрытия этапа А.
