# AGENTS.md

Краткая карта проекта для разработчиков и AI-агентов. Читать перед изменениями.

## Что это

Android TV-приложение «Камеры» для Xiaomi Mi TV 4s (Android 9, API 28).
Логинится на портал провайдера `forpost.gorcom.ru`, берёт список камер объекта
и показывает их сеткой. Видео — HTTP-FLV (H.264) через Media3/ExoPlayer.

Application ID / namespace: `dev.rikhubbatov.tvcameras`.

Ответы и комментарии в коде — на русском. Сообщения коммитов — Conventional Commits
на русском (`feat: ...`, `fix: ...`), коммитить и пушить только по явному разрешению.

## Стек

- Kotlin 2.1.21, Jetpack Compose (BOM 2025.06.01), `androidx.tv:tv-material` 1.0.1.
- Media3/ExoPlayer 1.6.1 (`media3-exoplayer`, `-rtsp`, `-hls`, `-ui`).
- OkHttp 4.12.0 для портала.
- AGP 8.13.2, Gradle 8.14.3, compileSdk 35, targetSdk 35, minSdk 21.
- Версии зависимостей — только в `gradle/libs.versions.toml`.

## Структура

```
app/src/main/
  assets/cameras.json          # запасной статический список потоков
  java/dev/rikhubbatov/tvcameras/
    MainActivity.kt
    data/PortalConfig.kt       # чтение portal.json (files/ приоритетнее assets/)
    data/PortalClient.kt       # логин, объекты, камеры, URL потока/снимка
    data/SnapshotFetcher.kt    # загрузка JPEG-кадров для сетки
    data/SettingsStore.kt      # выбранный объект и камеры (SharedPreferences)
    data/CameraRepository.kt   # статический список камер
    data/Camera.kt
    player/CameraPlayer.kt     # ExoPlayer: RTSP / HTTP-FLV / HLS / DASH
    ui/DashboardScreen.kt      # дашборд, сетка, фуллскрин, фокус D-pad
    ui/SettingsScreen.kt       # выбор объекта и камер плитками со снимками
    ui/RenameDialog.kt         # смена подписи камеры
    ui/Common.kt               # FocusPill, IconPill, tvPressable, cameraShortName
    ui/theme/Theme.kt
```

`portal.json` в репозитории нет. Он генерируется задачей `generatePortalConfig`
в `app/build/generated/portalAssets/portal.json` из `local.properties`
или переменных окружения (см. ниже). Каталог подключён как дополнительный `assets`.

## Сборка и запуск

Системная Java на машине разработки — JRE без компилятора, поэтому JDK задаётся явно:

```bash
export JAVA_HOME="$HOME/.jdks/corretto-17.0.17"
export ANDROID_HOME="$HOME/Android/Sdk"
./gradlew assembleDebug
```

APK: `app/build/outputs/apk/debug/app-debug.apk`.

Стиль кода проверяет ktlint (`org.jlleitschuh.gradle.ktlint`), версия — в
`gradle/libs.versions.toml`. Стиль задаётся `.editorconfig` (4 пробела, LF);
правило `function-naming` отключено, потому что Compose-функции по соглашению
пишутся с заглавной буквы. `ktlintCheck` вызывается автоматически перед сборкой:

```bash
./gradlew ktlintCheck    # проверить
./gradlew ktlintFormat   # отформатировать (импорты тоже сортирует)
```

Установка на ТВ (отладка по ADB должна быть включена):

```bash
adb connect <IP_ТВ>:5555
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n dev.rikhubbatov.tvcameras/.MainActivity
```

CI: `.github/workflows/build.yml` собирает debug APK на push в `master`/`main`,
на pull request и вручную (`workflow_dispatch`). В CI задаётся `ACTION_BUILD=1` —
`portal.json` генерируется с пустым логином, приложение откатывается на
`cameras.json`, секреты в сборку не попадают.

## Секреты

Никогда не коммитить `local.properties`, `portal.json`, ключи, cookie.

Источники данных для `portal.json` (приоритет — `local.properties`):

| local.properties | Переменная окружения |
|---|---|
| `portal.baseUrl` | `PORTAL_BASE_URL` |
| `portal.login` | `PORTAL_LOGIN` |
| `portal.password` | `PORTAL_PASSWORD` |
| `portal.objectId` | `PORTAL_OBJECT_ID` |
| `portal.objectName` | `PORTAL_OBJECT_NAME` |

Если логин/пароль пустые, приложение откатывается на `cameras.json`.
Задача генерации отключена от build cache (`outputs.cacheIf { false }`), чтобы
секреты не попадали в удалённый кэш.

На устройстве конфиг можно переопределить без пересборки:

```bash
adb push portal.json /sdcard/portal.json
adb shell run-as dev.rikhubbatov.tvcameras sh -c 'cat /sdcard/portal.json > files/portal.json'
```

## Как устроен поток данных

1. `POST /login` (form-urlencoded: `yform_userForm`, `User[Login]`, `User[Password]`,
   `User[Remember]`, `submit=Войти`), сессия — cookie `PHPSESSIDFPST`.
2. `GET /account/view.html?object=<objectId>` — HTML, в нём JS-массив `'cameras': [...]`
   (только первая страница, 6 камер). Парсим не regex, а поиском с балансом скобок
   (`PortalClient.extractCamerasArray`). Ссылки `view.html?object=NN` в боковом меню —
   список объектов (`PortalClient.loadObjects`, `object=0` пропускаем).
3. `GET /account/default/cameras?object=<id>&page=N&pageSize=100&searchText=` — все камеры
   **заданного объекта** постранично (JSON `cameras`, `count`). Параметр `object`
   понимается напрямую, поэтому сессию переключать не нужно; `loadObjectCameras`
   листает страницы до `count`.
4. `GET /account/camera/<id>/url.html` → JSON `{"Error":false,"URL":"http://.../rtsp/..."}`.
   Ссылка — временный токен (новые соединения после ~2–3 минут уже не открываются),
   но **уже установленное соединение живёт долго** (проверено 5+ минут).
   Поэтому ссылку обновляем по ошибке плеера, а не по таймеру.
5. Поток — `video/x-flv`, H.264. В `CameraPlayer` для URL, содержащих `/rtsp/`,
   используется `ProgressiveMediaSource` + `DefaultExtractorsFactory` (FLV extractor).

## Ограничение железа: один видеодекодер

Xiaomi Mi TV 4s (MediaTek) объявляет в `/vendor/etc/media_codecs.xml`:

```xml
<MediaCodec name="OMX.MS.AVC.Decoder" type="video/avc">
    <Limit name="concurrent-instances" max="1" />
```

То есть одновременно декодировать можно **только один** H.264-поток.
Попытка запустить шесть плееров даёт
`Failed to initialize decoder: OMX.MS.AVC.Decoder, error 0xfffffff4` (−12, нет ресурса).

Поэтому архитектура такая:

- сетка показывает **JPEG-снимки** камер (обновление раз в 5 с);
- живое видео включается только в **фуллскрине**;
- перед созданием плеера выдерживается пауза `startDelayMs`
  (см. `CameraPlayer`), чтобы старый декодер успел освободиться;
- при ошибке плеера ссылка перезапрашивается с задержкой;
- на время фуллскрина и настроек обновление снимков приостанавливается.

Снимок кадра берётся по тому же токену, что и поток, но с заменой
`/rtsp/` → `/jh/` (так делает сам портал в `display.js`).
Токен живёт 3+ минуты, cookie на хосте камер не нужны;
`PortalClient` кэширует ссылки на 45 с, чтобы не дёргать `url.html`
на каждый снимок.

**Важно:** после запроса `/jh/` тот же токен перестаёт открывать `/rtsp/`
(шлюз отвечает пустым ответом). Поэтому фуллскрин всегда запрашивает
ссылку с `forceRefresh = true`, а снимки на паузе.

## Правила для UI

- Навигация только D-pad: элементы должны быть `clickable`/focusable,
  фокус показывать явно (рамка + масштаб, см. `CameraTile`, `FocusPill`).
- Кнопки шапки — `FocusPill` (текст) и `IconPill` (иконка, например настройки).
- Сетка: число колонок растёт с числом камер (`ceil(sqrt(count))`, максимум 4).
  Пока плитки влезают по высоте — растягиваются на весь экран (пропорции не
  обязаны быть 16:9, кадр обрезается `ContentScale.Crop`). Если не влезают —
  включается прокрутка, плитки рисуются 16:9.
- Долгое нажатие OK: `Modifier.tvPressable` (клавиши OK/Enter + касание).
  `combinedClickable` не даёт long click с клавиатуры — не использовать.
- Не перекрывать фокус у `PlayerView`: `isFocusable = false`,
  `descendantFocusability = FOCUS_BLOCK_DESCENDANTS`.
- Первый элемент сетки получает фокус через `FocusRequester` (с задержкой на layout).
- В фуллскрине и настройках обязателен `BackHandler`.
- При открытии фуллскрина сетка не композируется, чтобы освободить плееры/декодеры.
- Не использовать `Modifier.weight` вне `ColumnScope`/`RowScope` (частая ошибка компиляции).

## Настройки на устройстве

- Кнопка-иконка «Настройки» в шапке (справа от часов) → список объектов
  (`loadObjects`, текущий объект первым) → выбор объекта (`loadObjectCameras`,
  параметр `object` явно, сессия портала не меняется) → плитки камер со
  снимками (5 колонок, миниатюры грузятся по мере прокрутки, не больше трёх
  параллельно) → «Сохранить».
- Короткое OK — отметить/снять камеру. Долгое OK — смена подписи
  (`RenameDialog`); пустая подпись возвращает автоматическое имя.
- Кнопка «Очистить» сбрасывает выбор, чтобы набрать избранное заново.
- Порядок отметки = порядок плиток; номер виден в углу плитки.
- Выбор хранится в `SharedPreferences` (`SettingsStore`, JSON):
  `objectId`, `objectName`, массив `cameras[{id, name, title}]`,
  где `title` — пользовательская подпись (`null`/пусто — автоматическая).
- Короткое имя для плитки срезает адрес объекта (`cameraShortName`):
  «Скворцова-Степанова ул., д. 15 [Калитка правая]» → «Калитка правая».
- Если настроек нет, дашборд берёт объект из `portal.json` и первые 6 камер
  (`PortalClient.loadCameras`).
- На главной нет текстовых подсказок: только шапка, сетка и иконка настроек.
- При смене объекта выбор камер сбрасывается. Сессия портала при этом
  не меняется: камеры запрашиваются с явным `object`, поэтому на сайте
  под тем же аккаунтом остаётся прежний объект.

## Конфигурация

- `objectId` — объект по умолчанию из ссылки портала `?object=NN`.
  Для «Скворцова-Степанова, 15» это `71`.
- `objectName` — подпись в шапке, пока пользователь не сохранил свои настройки.
- Статический режим: `cameras.json` (`id`, `name`, `url`, `type`).

## Известные ограничения и следующие шаги

- На экране настроек нет поиска по объектам: список из ~209 адресов
  листается пультом (сетка 2 колонки).
- Не поддерживаются MJPEG/WebRTC (портал их не использует).
- Аппаратный H.264-декодер на этом ТВ один (`concurrent-instances max=1`),
  поэтому живое видео — только в фуллскрине, остальные плитки — снимки.
  На ТВ с несколькими декодерами можно вернуть полноценную видеостену.
- Токены потоков могут протухать; `DashboardScreen` перезапрашивает URL
  по ошибке плеера, а `PortalClient` кэширует ссылки на 45 с.
- Лицензия ещё не выбрана — добавить перед публикацией.
