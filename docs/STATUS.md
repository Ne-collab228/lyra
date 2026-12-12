# Lyra — состояние работ (для координатора)

Репозиторий: Ne-collab228/volna-music (приватный), рабочая ветка `claude/youtube-music-app-wbslzi`.
Приложение: Lyra (applicationId com.volna.music), версия 0.2.0. Ключ подписи — локально в keystore/ (НЕ в git).
Сборка: export ANDROID_HOME=/opt/android-sdk; ./gradlew assembleDebug assembleRelease testDebugUnitTest --max-workers=2

## Правила пользователя
- Sonnet — для всего; Haiku — только поиск по коду; Opus-агент — максимум один (уже использован: «Моя волна»).
- Перед финалом — ревью отдельным агентом Sonnet (сделано, исправления в работе).
- Push-уведомление после каждого завершения агента. Оценки времени — короткие.
- Показывать результат UI перед дальнейшей работой.

## Сделано и влито
Исследования (wave, ui, youtube, device-report, honor-magic-capsule), модули auth/stream, innertube, player, wave v2 (Sonnet),
ui, интеграция, редизайн «Аура», чёрная тема по умолчанию + яркая «Моя волна», логотип Lyra, исправления ревью (player/downloads/streams,
включая лайк/дизлайк в слотах Media3 для шторки/капсулы). 358 тестов зелёные.

## В работе (агенты в worktree, ещё не влиты)
- Исправления ревью auth/settings/UI + синхронизация с YouTube при каждом открытии (ON_START, троттлинг 5 мин) + проверка «лайк → плейлист лайков YouTube» — worktree .claude/worktrees/agent-fix-ui (ветка worktree-agent-fix-ui).
- Opus: «Моя волна» — цели симуляции (рост ≥+0.10, восстановление после дрейфа, лимит нового), try/catch в коллекторе шины, идемпотентный importFromAccount — worktree agent-a4583689210847f90. Ветка Sonnet-версии волны worktree-agent-aa4f347f84cdc9e74 (3 красных теста) в основную НЕ вливать.

## Дальше
1. Влить fix-ui и волну Opus, собрать, прогнать тесты.
2. assembleRelease с подписью (keystore/), отправить пользователю APK Lyra.
3. Пользователь проверяет на Honor X6c (NIC-LX1): вход, звук, лайк→YouTube, кнопки в шторке и Magic Capsule, чёрная тема.

## Известные ограничения
- Возрастные треки и Premium 256 kbps: авторизованные клиенты не работают (sig/n-дешифровка сломана в NewPipe) — будущая задача: решать JS-челлендж в WebView (как yt-dlp EJS).
- Основная цепочка звука: VISIONOS → IOS_PRODUCER → NEWPIPE (проверено на телефоне 8/10), обход региональных блокировок через альтернативный videoId.

## Обновление 2026-12-12 05:45
- Слиты: auth/settings/UI + синхронизация при открытии (8b9c299), «Моя волна» от Opus (fda2e78).
- Тесты: 376, красные 2 теста симуляции волны (`tasteDriftRecovers`, `hitRateBeatsRandomAndDiversityIsKept`) — каталог симуляции слишком мал (см. docs/wave-simulation.md).
- Пользователю отправлен подписанный Lyra 0.2.0 (release, com.volna.music).
- В работе: агент Sonnet «реалистичная симуляция» (пороги не смягчать), агент Sonnet ревью диапазона 34e3c95..fda2e78.

## Обновление 2026-12-12 ~07:00 (перед лимитом)
- Слиты: исправления ревью (6e9db94), хранилище лайков LikeStateStore (356114c), реалистичная симуляция (e6bc727), анимации + застревание обложки + палец вверх (a785479). Полная сборка после a785479 НЕ проверена (была прервана) — первым делом `./gradlew assembleDebug testDebugUnitTest`.
- Известно красные: `tasteDriftRecovers` (28% vs 39%), `hitRateBeatsRandomAndDiversityIsKept` (окон с ослаблением 14% vs ≤5%, доля артиста 8.7% vs 8%).
- TODO мелкое: `ui/components/LikeButton.kt` — `Icons.Rounded.ThumbUpOffAlt` рисуется залитым; заменить на `Icons.Outlined.ThumbUp` (и дизлайк на `Icons.Outlined.ThumbDown` в FullPlayer/TrackMenu), обновить эталоны.
- ГЛАВНЫЙ баг с телефона: «Моя волна» играет 15–17 треков подряд только из лайков, новое появляется лишь после серии пропусков. Причина (по симуляции): обучение по артистам, а не по жанру/стилю; лайки перевешивают пропуски. План: сессионная модель тегов/жанров (пропуски/дослушивания сразу сдвигают весь стиль в сессии), стартовый пул смешанный (radioByTrack по 1–2 лайкам параллельно), доля треков из лайков в DEFAULT ≤30%.
  - Незавершённая работа агента: ветка `wip/wave-liked-only` (WaveDiagnostics, WaveLiveProbeTest — живой прогон источников через music.youtube.com, раздел «Волна» в диагностике). Не проверена, не собрана.
- После этого: ревью Sonnet свежих изменений → Lyra 0.2.1 (assembleRelease, scripts/check-release-apk.sh, versionCode 3).
- Кадры анимаций: docs/screenshots/motion/ (пользователю ещё не показаны).
