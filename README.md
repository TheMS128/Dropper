# Dropper

Передача файлов между телефоном и ПК по локальной сети. На ПК работает одна программа,
на телефоне нужен только браузер. Без облака, без кабеля, без мессенджеров.

```
┌────────── ПК (dropper.exe) ──────────┐          ┌──── Телефон ────┐
│ HTTP-сервер :8765                    │  Wi-Fi   │  браузер         │
│  /host  — страница с QR (только ПК)  │ ◄──────► │  /  — выбрать    │
│  inbox/  ← файлы с телефона          │          │       файлы,     │
│  outbox/ → файлы для телефона        │          │       скачать    │
└──────────────────────────────────────┘          └─────────────────┘
```

## Запуск

```powershell
.\gradlew run                                    # из исходников
java -jar build\libs\dropper-1.0.0.jar           # после .\gradlew jar
.\build\native\nativeCompile\dropper.exe         # после .\gradlew nativeCompile
```

Откроется страница с QR-кодом. Сканируете его камерой телефона, и всё готово. Если камера
не умеет читать QR, откройте на телефоне указанный адрес и введите PIN.

- **С телефона на ПК:** «Выбрать файлы» на телефоне, файлы появятся в `~\Dropper\inbox`.
- **С ПК на телефон:** перетащите файлы в окно страницы ПК (или нажмите на зону «На телефон»),
  они попадут в `~\Dropper\outbox`. Можно и просто скопировать их в эту папку.
  На телефоне нажмите «Обновить список».

**Папки при остановке.** Dropper убирает за собой то, что создал и что осталось пустым:
`.partial` с недокачанными частями, пустые `inbox` и `outbox`, а также саму папку `~\Dropper`,
если её создал этот запуск. Файлы не удаляются никогда: полученное остаётся в `inbox`,
неотправленное остаётся в `outbox`. Папку, указанную через `--dir` и существовавшую раньше,
Dropper не трогает.

Параметры: `--port`, `--dir`, `--ip`, `--timeout`, `--max-size`, `--no-browser` (см. `--help`).

При первом запуске Windows спросит про брандмауэр: разрешите **только частные сети**.

## Нативный .exe через GraalVM

1. Поставьте GraalVM с JDK 21 или новее. Подойдёт любой из вариантов:
   - Liberica NIK через winget (сборка GraalVM от BellSoft):
     ```powershell
     winget install BellSoft.LibericaNIK.23.JDK21
     ```
   - Oracle GraalVM for JDK 25: zip с graalvm.org; сверьте SHA-256 через `Get-FileHash`.
   - IntelliJ IDEA: Project Structure → SDK → Download JDK → GraalVM.

   Глобальные `JAVA_HOME` и `PATH` менять не нужно. Сборке достаточно `GRAALVM_HOME`:
   ```powershell
   [Environment]::SetEnvironmentVariable('GRAALVM_HOME', 'C:\путь\к\graalvm', 'User')
   ```
2. Поставьте компилятор MSVC. На Windows native-image работает только с ним: GCC, MinGW и Clang
   не поддерживаются. Нужны Build Tools, только командная строка, без IDE и без C#:
   ```powershell
   winget install Microsoft.VisualStudio.2022.BuildTools --override "--passive --wait --add Microsoft.VisualStudio.Workload.VCTools --includeRecommended"
   ```
3. Соберите в новом окне PowerShell:
   ```powershell
   .\gradlew nativeCompile
   ```
   Свежие версии native-image сами находят MSVC. Если он не найден, запустите сборку
   из «x64 Native Tools Command Prompt for VS 2022».
   Результат: `build\native\nativeCompile\dropper.exe`, один файл без JRE.

   Если проект лежит не на том диске, где системная папка TEMP (например, на `D:`),
   сборка упадёт с `'other' has different root`. Плагин native-image кладёт файл аргументов
   в TEMP и не может связать пути на разных дисках. Перед сборкой перенесите TEMP на диск проекта:
   ```powershell
   $env:TEMP = "D:\tmp"; $env:TMP = "D:\tmp"
   ```

Конфигурация для native-image уже в проекте, в двух форматах:
`reachability-metadata.json` для GraalVM 24+ и `resource-config.json` для GraalVM 21–23
(папка `src/main/resources/META-INF/native-image/dropper/dropper/`, веб-ресурсы).
Без рефлексии и AWT: QR рисуется в SVG, HTTP идёт через встроенный `com.sun.net.httpserver`.

## Совместимость

**Телефон.** Наш код на телефоне не исполняется, поэтому Dalvik и ART здесь ни при чём: нужен только браузер.
JS написан на ES5 (`var`, `XMLHttpRequest`, без `fetch` и стрелочных функций).

| Android | Работает? |
|---|---|
| 5.0+ (Chrome / WebView) | да |
| 4.4 | в приложении Chrome да; во встроенном браузере 4.4 выбор файлов сломан (баг WebView KitKat) |
| ≤ 4.3 | не поддерживается: нет выбора нескольких файлов и прогресса загрузки |
| iOS / iPadOS | работает в Safari, хоть и не было целью |

Сканер QR встроен в камеру не везде (примерно с Android 9, зависит от производителя). Если его нет,
есть Google Lens или вход по PIN.

**ПК.**

| Вариант | Windows |
|---|---|
| `dropper.exe` (GraalVM native-image) | 10 / 11 x64. Собран с `-march=compatibility`, поэтому старые CPU тоже подходят |
| `java -jar` | любая ОС, где есть JDK 21+: Windows 10/11, Linux, macOS |
| Windows 7 / 8.1 | официально нет: JDK 21 и GraalVM их не поддерживают |
| Windows XP | нет |

## Безопасность

| Угроза | Защита | Где в коде |
|---|---|---|
| Чужое устройство в той же Wi-Fi | 128-битный токен в QR; cookie `HttpOnly; SameSite=Strict` | `Auth`, `DropServer.root` |
| Подбор PIN | одноразовый PIN, блокировка после 5 ошибок до нажатия «Новый PIN» на ПК | `Auth.tryPin` |
| Чужой сайт в браузере телефона шлёт запросы (CSRF) | API требует заголовок `X-Dropper`, который без CORS не отправить | `DropServer.apiHeader` |
| Страница ПК открыта из сети | только с 127.0.0.1, проверка `Host` (против DNS rebinding) и ключ | `DropServer.host` |
| `..\..\Windows\x.dll`, `CON`, `evil.exe.` | только последний сегмент имени, запрещённые символы, зарезервированные имена | `FileNames.sanitize` |
| Подмена расширения через RTL: `photo` + U+202E + `gpj.exe` выглядит как `photoexe.jpg` | символы управления направлением текста удаляются | `FileNames.sanitize` |
| Перезапись существующих файлов | `Files.move` без REPLACE → `name (1).ext` | `DropServer.moveUnique` |
| Заполнение диска | лимит `--max-size`, недокачанные части удаляются | `DropServer.upload` |
| Запуск полученного .exe | Dropper ничего не открывает; файлу ставится Mark-of-the-Web (ZoneId=3), SmartScreen предупредит | `Platform.markOfTheWeb` |
| Забытый включённый сервер | автоостановка через 30 мин без активности, токены живут один запуск | `DropServer.checkIdle` |
| Скачивание с ПК чего-то кроме outbox | только обычные файлы в самой папке outbox, без симлинков | `DropServer.download` |

Не защищено: трафик идёт по HTTP. Внутри домашней Wi-Fi его шифрует WPA2/WPA3, но другое
устройство той же сети теоретически может подсмотреть передачу. Для публичной Wi-Fi используйте
мобильный хот-спот Windows: телефон и ПК окажутся в отдельной сети вдвоём.

## Тесты

```powershell
.\gradlew test
```

- `FileNamesTest`: очистка имён (обход каталога, зарезервированные имена, RTL, длина).
- `AuthTest`: токены, одноразовый PIN, блокировка.
- `DropServerTest`: настоящий сервер на свободном порту. Вход, загрузка, обход каталога,
  перезапись, лимит, Mark-of-the-Web (только на Windows), скачивание, защита страницы ПК,
  поддельный `Host`, остановка.

## CI и релизы (GitHub Actions)

**Каждый пуш в любую ветку и каждый pull request** запускает `.github/workflows/ci.yml`:
1. тесты на Linux и Windows;
2. сборку `dropper.exe` через GraalVM на Windows и smoke-тест (`.github/scripts/smoke-test.sh`):
   запуск, проверка, что страницы отдаются, остановка;
3. готовый `dropper.exe` сохраняется как артефакт прогона на 14 дней (вкладка Actions → прогон → Artifacts).

**Тег `v*`** запускает `.github/workflows/release.yml`: те же тесты и сборка, затем релиз на GitHub
с `dropper.exe` и его SHA-256. Текст релиза берётся из `.github/release-notes.md`.

Как выпустить версию:
1. В ветке поднимите `version` в `build.gradle.kts`, например до `1.1.0`, и слейте ветку в `main`.
2. На `main` поставьте и отправьте тег:
   ```powershell
   git tag -a v1.1.0 -m "Dropper 1.1.0"
   ```
   ```powershell
   git push origin v1.1.0
   ```
3. Через несколько минут релиз появится в Releases.

Тег должен совпадать с версией в `build.gradle.kts`, иначе сборка остановится с ошибкой.
Тег с дефисом (`v1.1.0-beta`) публикуется как pre-release.

Ветки: каждая фича и исправление делаются в своей ветке (`feature/...`, `fix/...`) и попадают
в `main` через pull request, после того как CI прошёл.
