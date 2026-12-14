# Архитектура «Волны»

Kotlin, Jetpack Compose, Hilt, Media3/ExoPlayer, Room, DataStore, OkHttp, kotlinx.serialization.
Исследования, на которых всё построено: `docs/research/wave.md`, `docs/research/ui.md`, `docs/research/youtube.md`.

## Контракты

Все модули общаются **только** через интерфейсы и модели из пакета `com.volna.music.domain`:

| Файл | Что внутри |
|---|---|
| `domain/model/Models.kt` | Track, Album, Artist, Playlist, Section, BrowseItem, AudioQuality, Account… |
| `domain/Repositories.kt` | AuthRepository, MusicRepository, StreamResolver, PlaybackReporter, NetworkMonitor, DownloadRepository, SettingsRepository |
| `domain/Wave.kt` | WaveEngine, WaveSettings, WaveSeed, PlaybackEvent, PlaybackEventBus, PlayerController, PlayerState, QueueSource |
| `di/AppModule.kt` | общий OkHttpClient, Json, `@AppScope` CoroutineScope, PlaybackEventBus |

Эти файлы меняет только координатор. Если контракт мешает — напиши запрос координатору (SendMessage `main`)
и пока обойдись адаптером внутри своего пакета.

## Модули и владельцы

| Модуль | Пакеты | Реализует |
|---|---|---|
| **auth/stream** | `data/auth`, `data/stream`, `ui/screens/login`, `ui/screens/diagnostics` | AuthRepository, StreamResolver, PlaybackReporter |
| **innertube** | `data/innertube` | MusicRepository |
| **player** | `player`, `data/download`, `data/network` | PlayerController, DownloadRepository, NetworkMonitor, MediaSessionService |
| **wave** | `wave` | WaveEngine |
| **ui** | `ui/theme`, `ui/navigation`, `ui/components`, `ui/screens/{home,search,collection,player,settings,artist,album,playlist,onboarding}`, `data/settings`, `MainActivity.kt` | весь интерфейс, SettingsRepository |

Правила:
1. Пиши только в своих пакетах. Hilt-привязки — в своём модуле `<твой пакет>/di/*Module.kt`.
2. Room — своя база на модуль (`WaveDatabase`, `DownloadsDatabase`, …), общей базы нет.
3. Новые зависимости — в `gradle/libs.versions.toml` и `app/build.gradle.kts` с комментарием `// модуль <имя>`.
4. `AndroidManifest.xml`: сервисы и receivers добавляет только модуль player; Activity для входа — auth/stream.
5. Тексты интерфейса — на русском, в `strings.xml` или прямо в Compose (допустимо).
6. Тесты обязательны: JVM unit-тесты (`app/src/test`) для логики, парсеров и алгоритмов.
7. Сборка: `export ANDROID_HOME=/opt/android-sdk; ./gradlew assembleDebug testDebugUnitTest --max-workers=2`.
   Параллельно собирают несколько агентов: **никогда** не запускай `./gradlew --stop` и не убивай java-процессы.
   При 429 от Maven Central — повтори с `--no-parallel`.
8. Временные фейки чужих интерфейсов (чтобы Hilt собирал граф в твоём worktree) клади только в
   `<твой пакет>/di/TempBindings.kt` с первой строкой `// TEMP: удалить при интеграции`. При интеграции они удаляются.
9. Точки входа между модулями: `ui/screens/login/LoginScreen(onDone)` и `ui/screens/diagnostics/DiagnosticsScreen(onBack)` —
   их реализует auth/stream, вызывает навигация ui. Сигнатуры не менять.
10. Сеть из контейнера идёт через прокси (`/root/.ccr/README.md`); проверку TLS не отключать.

## Кроссфейд

Настройки: `AppSettings.crossfadeSeconds` (0 — выкл, 1–12, по умолчанию 6) и `crossfadeSkipSameAlbum` (умный режим, по умолчанию вкл).

**Выбор архитектуры.** Основной ExoPlayer (очередь, MediaSession, трекер, prefetch, аудио-фокус, streamTech, таймер сна) остаётся единственным и всегда играет *входящий* трек. Уходящий трек доигрывает второй ExoPlayer — «призрак» (`GhostVoice`, без аудио-фокуса): за ~5 с до начала перехода он прогревается на тот же трек и позицию (`warm`), в момент перехода играет с той же секунды, его громкость затухает. Так сессия/уведомление/Magic Capsule/кнопки лайка/история видят одну сессию и правильный текущий трек без переключения плеера сессии; полный дубль очереди на двух плеерах отвергнут как хрупкий (синхронизация очереди, shuffle, волна, снапшоты).

**Поведение** (`Crossfade.kt`, `CrossfadeVoices.kt`, `PlayerControllerImpl.maybeCrossfade`):
- Условия старта: воспроизведение идёт, не `REPEAT_ONE`, не «таймер сна: до конца трека», есть следующий трек, не тот же альбом (умный режим), следующий «готов» (скачан или поток разрешён — `resolver.resolve` после `prefetch`), призрак прогрет. Иначе — обычный (gapless) переход.
- Длина перехода `CrossfadePlanner.fadeMs`: N, но не больше половины текущего и следующего трека (короткие треки < 2×N).
- Старт: `seekToNextMediaItem()` основного плеера с `LeaveKind.ENDED` — трекер считает это **дослушиванием (Completed)**, а не пропуском; ручной next/previous/выбор из очереди идёт прежним путём (Skipped) и мгновенно, без кроссфейда.
- Громкость — equal-power (`cos`/`sin`), шаг 40 мс; затухание начинается, когда входящий реально зазвучал (ожидание ≤ 2.5 с, затем переход отменяется).
- Пауза (`playWhenReady=false`, в т.ч. потеря фокуса/таймер сна) ставит на паузу и призрак, время перехода не тратится; возобновление продолжает с той же точки. Перемотка, ручной переход, смена очереди, ошибка — `CrossfadeEngine.cancel()`: призрак гасится, громкость входящего 1.
- Автомат `CrossfadeEngine` не зависит от Android (время подаётся извне) и покрыт тестами `CrossfadeTest`.
- Оркестровка вынесена в `CrossfadeCoordinator` (основной плеер + `GhostVoice` + часы `androidx.media3.common.util.Clock`): тесты `CrossfadePlaybackTest` гоняют два настоящих ExoPlayer на `FakeClock` с PCM-WAV (media3-test-utils).
- Призрак строится теми же `VolnaMediaSourceFactory`/DataSource-цепочкой и кэшем, что основной плеер (volna:// → файл/URL, Range-куски, заголовки), без аудио-фокуса. Позже расчётной точки старта больше 1 с или при ошибке призрака переход НЕ начинается — обычный gapless в конце трека (хвост не теряется). Лог — тег `Crossfade`.
- **Урок (тишина перед переходом):** раньше основной плеер уходил на следующий трек (громкость 0), а призрак только потом делал seek и запускался — ~0.5–1 с тишины. Теперь двухфазный старт: (1) призрак стартует с упреждением (+60 мс), основной продолжает звучать; (2) когда призрак реально играет (`isPlaying` и позиция сдвинулась, ≤ 800 мс, иначе обычный gapless), основной делает `seekToNextMediaItem` с громкостью 0. Повторный seek призрака — только при расхождении > 100 мс.
- **Урок (баг 0.2.1):** после собственного `seekToNextMediaItem()` ExoPlayer присылает второе асинхронное `onPositionDiscontinuity(DISCONTINUITY_REASON_SEEK_ADJUSTMENT)`; оно считалось ручной перемоткой и отменяло переход через ~мс после старта (призрак глушился, громкость входящего → 1). Теперь отмена только по `SEEK`/`SKIP`/`REMOVE`.

## Трафик и буфер (`player/source/BufferPolicy.kt`, `VolnaLoadControl.kt`)

- Настройка «Экономия трафика на мобильной сети» (`AppSettings.dataSaverMobile`, по умолчанию вкл). «Ограниченный» режим = мобильная сеть (не Wi‑Fi/Ethernet без metered) + настройка включена; иначе — как Wi‑Fi. Режим читается заново при каждом решении, переключение сети действует на лету.
- `VolnaLoadControl`: буфер вперёд по времени — 15 с (ограниченный) / 45 с; в волне первые 12 с трека — 5 с (огр.) / 8 с; у следующего трека подгружается ≤ 6 с (огр.) / 15 с сверх конца текущего; при ребуферинге догрузка минимум 3 с. Остальное (аллокатор, условия старта: 1.5 с / 3 с после ребуфера) — делегат `DefaultLoadControl`.
- `VolnaMediaSourceFactory` (ProgressiveMediaSource) задаёт `continueLoadingCheckIntervalBytes` = 32 КБ вместо 1 МБ — иначе лимит времени срабатывал бы только раз в ~минуту звука. Основной плеер и призрак используют одну фабрику.
- Range-куски: размер = байты на N секунд по битрейту (`StreamTicket.bytesPerSecond`): первый запрос после open() — 6 с (≥128 КБ), далее 10 с (огр.) / 20 с (≥256 КБ), не больше прежних 10 МБ. Защита от троттлинга (только Range) сохранена.
- Предзагрузка следующего трека (`prefetchNext` → `VolnaDataSourceFactory.prefetchHead` → `HeadPrefetcher`/`CacheWriter`): разрешение URL + заголовок и 3 с звука (огр.) / 10 с в кэш стриминга; целиком трек не качается.
- Тесты: `BufferPolicyTest`, `TrafficPlaybackTest` (ExoPlayer + локальный Range-сервер: трафик пропущенного на 5-й секунде трека до/после, отсутствие ребуферингов).
