# Honor Magic Capsule: откуда берутся медиа-кнопки и как показать «Нравится / Не нравится»

Дата исследования: 2026-12-12. Код проекта не менялся.

Шкала достоверности:
- **[ДОК]** подтверждено официальной документацией или исходниками Media3 (я их прочитал)
- **[ОТЗЫВ]** сообщения пользователей или разработчиков (GitHub, форумы), не официальные
- **[ДОГАДКА]** вывод по косвенным признакам, требует проверки на устройстве

## 0. Главное

1. **В проекте найден вероятный баг, который объясняет отсутствие лайк/дизлайка не только в капсуле, но и в системной панели.** `PlayerControllerImpl.updateButtons()` ставит кнопкам слоты `SLOT_BACK_SECONDARY` и `SLOT_FORWARD_SECONDARY` и больше никаких. Media3 переводит media button preferences в формат для платформенной сессии и уведомления функцией `CommandButton.getCustomLayoutFromMediaButtonPreferences`. Она берёт только кнопки со слотами `SLOT_BACK`, `SLOT_FORWARD` и `SLOT_OVERFLOW`. Кнопка с одними `*_SECONDARY` слотами отбрасывается **[ДОК, исходники]**. Значит, пока в слотах нет `SLOT_OVERFLOW`, SystemUI, уведомление и, вероятно, капсула Honor эти кнопки не получают. Это чтение кода, на устройстве я не проверял. Исправление: раздел 3.
2. **У Honor нет отдельного SDK, белого списка или `meta-data` для медиа-капсулы.** Капсула рисуется системой из активной MediaSession. Регистрация в Honor Developers не нужна **[ОТЗЫВ, косвенно ДОГАДКА]**. Подробности в разделе 1.
3. **Что именно капсула Honor делает с кастомными кнопками, публично не описано.** Ни в одной найденной документации или заметке нет ни подтверждения, ни опровержения. Единственное, что проверяется без догадок, это выставить кнопки правильно (раздел 3) и посмотреть на устройстве (раздел 4).

## 1. Механизм: откуда капсула берёт кнопки

### 1.1 Общий механизм Android 13+ (подтверждено)

- Начиная с Android 13 кнопки системных медиа-контролов строятся из состояния `Player`/`PlaybackState` сессии, а не из `Notification.Action` **[ДОК]**.
  Источник: https://developer.android.com/media/implement/surfaces/mobile
- Раскладка слотов (максимум 5 кнопок, в компактном виде показаны первые 3) **[ДОК]**:

  | Слот | Содержимое |
  |---|---|
  | 1 | Play / Pause / спиннер |
  | 2 | Custom, если в preferences есть кнопка `SLOT_BACK`; иначе Previous |
  | 3 | Custom, если есть кнопка `SLOT_FORWARD`; иначе Next |
  | 4, 5 | Custom-кнопки `SLOT_OVERFLOW` в порядке добавления |

- В легаси-терминах то же самое: слоты 4 и 5 занимают `PlaybackState.getCustomActions()`. Если в `PlaybackState` нет `ACTION_SKIP_TO_PREVIOUS` или `NEXT`, custom-действия могут занять и слоты 2 и 3 **[ДОК]**.
- Режим для старых приложений (до Android 13 или без `PlaybackState`) берёт действия из `Notification.Action` в `MediaStyle` **[ДОК]**.
- Для Media3 `MediaSessionService` автоматически публикует и `PlaybackState`, и MediaStyle-уведомление **[ДОК]**.

### 1.2 Что делает Honor (непроверенное)

- Магическая капсула на MagicOS 8+ показывает «музыкальный» режим. В ранних версиях в раскрытом виде были: предыдущий, пауза, следующий, лирика, закрыть. Про кнопки «Нравится» или «Избранное» упоминаний нет **[ОТЗЫВ]**.
  Источник (обзор поисковой выдачи форума): https://club.honor.com/cn/thread-29413553-1-1.html (лирика), https://club.honor.com/cn/thread-30115431-1-1.html (аудио-ритм, март 2026; про кнопки ничего не сказано).
- Разработчик open-source плеера YAQMC на Honor GT Pro: «личным приложениям регистрироваться не нужно, система рендерит капсулу сама». Он проверил через adb, что капсула, карточка в шторке и экран блокировки появляются, как только у `MediaSessionService` реально создано `MediaStyle`-уведомление в foreground. Ему пришлось явно вызвать `addSession(session)` в `onCreate()`, иначе Media3 не публиковал уведомление, и капсула не появлялась **[ОТЗЫВ]**.
  Источник: https://github.com/YAQMC/YAQMC/issues/32
- Вывод для нас: капсула, карточка в шторке и экран блокировки питаются тем же источником (MediaSession плюс MediaStyle-уведомление), никакого отдельного канала для сторонних приложений нет **[ДОГАДКА, опирается на предыдущий пункт]**.
- Отдельный путь у Honor есть, но не для музыки: «живые» капсулы для задач (такси, доставка, таймер) используют ключи `notification.live.*` в extras уведомления и системную библиотеку `framework-magic`. Это реверс-инжиниринг, не публичный API, и он про карточку задачи, не про медиа-кнопки **[ОТЗЫВ]**.
  Источники: https://github.com/lingion/sleepy/pull/185 (в самом PR отмечено, что протокол взят из чужого проекта и подтверждён только на устройстве с MagicOS/Android 17 по его словам), https://github.com/Oyama-Mahiro-onimai/MagicCapsule (рефлексия на `framework-magic`, `CapsuleData` и др.; опциональный `uses-library`).
  Как использовать это для лайка: **не стоит**. Это нестабильно между версиями MagicOS (в Sleepy PR сказано, что MagicOS при строгом разборе может отбросить весь подпакет при неожиданных ключах), и такая карточка заменила бы медиа-капсулу, а не дополнила её.
- Официальную документацию на developer.honor.com по «灵动胶囊», «实况窗», Magic Capsule для сторонних приложений **я не нашёл** (поисковик отдал только форумы и GitHub). Это не доказывает, что её нет, но означает, что утверждений «подтверждено документацией Honor» в этом отчёте нет вообще.
- Для сравнения: на Xiaomi HyperOS боковые кнопки в медиа-карточке строго из `PlaybackState.getCustomActions()`, это видно по Xposed-модулю, который их вырезает для NetEase Music и QQ Music: https://github.com/AliangHam/hyper_music_buttons (класс `MediaActionsKt.createActionsFromState`, поля `custom0`/`custom1`) **[ОТЗЫВ, но про Xiaomi, не про Honor]**. Вероятно, у NetEase и QQ там кнопки «喜欢»/«歌词»: это объяснило бы, зачем модуль их прячет. Про Honor аналогичных данных нет.

### 1.3 Что известно о других плеерах в капсуле Honor

Достоверных данных не найдено: ни скриншотов, ни описаний кнопок Spotify, YouTube Music, 网易云 или QQ Music именно в капсуле Honor. Единственное: обзор Magic6 Pro говорит, что в раскрытой капсуле «можно play, pause, менять треки» для Spotify и YouTube (https://musicphotolife.com/2024/05/honor-magic6-pro-review/, **[ОТЗЫВ]**, слабый источник). Ничего не утверждаю.

## 2. Можно ли показать лайк/дизлайк и сколько слотов

- В системной панели Android 13+ на кнопки сверх prev/play/next отведено **2 слота** (4 и 5), и они видны только в раскрытом виде, в компактном только 1-3 **[ДОК]**.
- Лайк и дизлайк туда помещаются ровно, если оба в `SLOT_OVERFLOW`. Порядок в списке = порядок слева направо **[ДОК]**.
- Они **не заменяют** prev/next, пока не заданы `SLOT_BACK`/`SLOT_FORWARD`. Если задать их, кнопка встанет на место prev или next **[ДОК]**. Документация Media3 прямо предостерегает: custom-команда должна быть новым поведением, а не подменой стандартного управления.
- Иконка: для Media3 это константа `CommandButton.ICON_*` (у нас `ICON_THUMB_UP_FILLED/UNFILLED`, `ICON_THUMB_DOWN_*`). Это не битмап: SystemUI сам подбирает ресурс. Если нужной константы нет, есть `setCustomIconResId`. Имя (`setDisplayName`) идёт в contentDescription **[ДОК]**.
- Известная особенность 1.9+ (баг #3495, открыт на момент проверки): кнопки prev/next **в слотах** `SLOT_BACK`/`SLOT_FORWARD` попадают в легаси-контроллеры как custom actions (`androidx.media3.session.PLAYER_COMMAND_7/9`), а стандартные skip-действия убираются. Нас это не касается, пока мы не кладём prev/next в preferences **[ОТЗЫВ/ДОК, задача на GitHub]**. Источник: https://github.com/androidx/media/issues/3495
- Сколько кнопок покажет именно капсула Honor, неизвестно **[ДОГАДКА: те же 2, если капсула читает PlaybackState; ни одной, если у капсулы жёстко зашит набор prev/play/next]**.

## 3. Рецепт для Media3 1.11.x (у проекта 1.11.1)

Текущий код (`PlayerControllerImpl.updateButtons`):

```kotlin
.setSlots(CommandButton.SLOT_BACK_SECONDARY)     // дизлайк
.setSlots(CommandButton.SLOT_FORWARD_SECONDARY)  // лайк
```

Предлагаемая правка. Ключевой момент: **добавить `SLOT_OVERFLOW`** (второй и последующие слоты работают как запасные варианты для контроллеров, понимающих secondary-слоты, например Android Auto или Wear; платформенный путь берёт кнопку именно по `SLOT_OVERFLOW`):

```kotlin
private fun updateButtons() {
    val s = session ?: return
    val t = currentTrack()
    val like = t?.let { likeOverrides[it.videoId] ?: it.likeStatus } ?: LikeStatus.NONE
    val key = t?.videoId to like
    if (key == lastButtonsKey) return
    lastButtonsKey = key

    val dislikeBtn = CommandButton.Builder(
        if (like == LikeStatus.DISLIKE) CommandButton.ICON_THUMB_DOWN_FILLED
        else CommandButton.ICON_THUMB_DOWN_UNFILLED
    )
        .setDisplayName("Не нравится")
        .setSessionCommand(SessionCommand(ACTION_DISLIKE, Bundle.EMPTY))
        // Порядок: первый подходящий слот. Secondary для Auto/Wear, overflow для SystemUI/уведомления.
        .setSlots(CommandButton.SLOT_BACK_SECONDARY, CommandButton.SLOT_OVERFLOW)
        .build()

    val likeBtn = CommandButton.Builder(
        if (like == LikeStatus.LIKE) CommandButton.ICON_THUMB_UP_FILLED
        else CommandButton.ICON_THUMB_UP_UNFILLED
    )
        .setDisplayName("Нравится")
        .setSessionCommand(SessionCommand(ACTION_LIKE, Bundle.EMPTY))
        .setSlots(CommandButton.SLOT_FORWARD_SECONDARY, CommandButton.SLOT_OVERFLOW)
        .build()

    // Порядок в списке определяет порядок в слотах 4 и 5: дизлайк, лайк.
    s.setMediaButtonPreferences(ImmutableList.of(dislikeBtn, likeBtn))
}
```

Если `setSlots` вообще убрать, у кнопки с `SessionCommand` слот по умолчанию `SLOT_OVERFLOW` (см. `CommandButton.Builder`) **[ДОК, исходники]**; это самый простой вариант. Второй вариант чуть лучше только если вам нужны secondary-слоты для Auto/Wear.

Что уже правильно в проекте и менять не нужно:
- `onConnect` добавляет `SessionCommand(ACTION_LIKE/DISLIKE)` в доступные команды. Без этого `copyWithUnavailableButtonsDisabled` отключит кнопки. Для контроллеров, которые подключаются позже, чем вызван `setMediaButtonPreferences`, в документации Media3 рекомендуется то же самое сделать в `onPostConnect` (комментарий в `DefaultMediaNotificationProvider.getMediaButtons`) **[ДОК]**. У нас команды объявлены в `onConnect` для всех контроллеров, этого достаточно.
- `onCustomCommand` обрабатывает оба действия.
- Обновление иконки: `setMediaButtonPreferences(...)` при смене трека или статуса лайка. Media3 перерисует и `PlaybackState`, и уведомление. Заменой пары кнопок на «противоположную» это и рекомендует документация (раздел «Update media button preferences after a user interaction») **[ДОК]**. Кэш `lastButtonsKey` не даёт рассылать одно и то же.
- Не клади prev/next в preferences (баг #3495).

Не используй для этого отдельные `Notification.Action` в собственном провайдере: SystemUI Android 13+ их игнорирует, если есть `PlaybackState`, а капсула, судя по общей картине, питается сессией **[ДОК + ДОГАДКА]**.

Диагностическое логирование (временно): в `onConnect` и `onCustomCommand` писать `controller.packageName`. Так видно, кто подключается (SystemUI, пакет Honor и т. п.) и приходят ли нажатия от капсулы **[ДОГАДКА, что легаси/платформенные контроллеры тоже проходят `onConnect`; проверить логом]**.

## 4. Проверка на устройстве

Модель **NIC-LX1 это Honor X6c** (4G, 6.61", Helio G81 Ultra), а не 400 Lite (у 400 Lite ABR-NX1). Источники: https://deviceatlas.com/device-data/devices/honor/nic-lx1/87078938 и список https://moreshopping.com/products/honor-x6c-dual-sim-4g-128gb-memory-6gb-ram-nic-lx1; ОС в выдаче указана как Android 15 / MagicOS 9 (один источник говорит Android 14) **[ОТЗЫВ, проверить в «Настройки > О телефоне»]**. «Android 16 Live Updates» к этому телефону отношения не имеет: Android 15, а Honor не заявляет про Live Updates; плюс промоутируемые уведомления не предназначены для MediaStyle (в официальной статье про progress-centric notifications речь только о поездках, доставке, навигации: https://developer.android.com/about/versions/16/features/progress-centric-notifications) **[ДОК про назначение; про MagicOS 10 данных нет]**.

Шаги:
1. Собери приложение с правкой раздела 3, запусти воспроизведение.
2. Системная панель: опусти шторку, раскрой медиа-карточку. **Ожидание:** prev, play/pause, next и две кнопки лайка/дизлайка справа (слоты 4-5). Если их нет, значит дело ещё в приложении, а не в капсуле, и капсулу пока проверять рано.
3. Экран блокировки: те же кнопки.
4. Капсула: свернуть приложение, дождаться капсулы, нажать на неё, посмотреть раскрытый вид. Проверить два состояния: у нового трека (лайк пустой) и после лайка (иконка `FILLED`).
5. Нажатие: нажать лайк в системной панели, затем в капсуле. В логе должно быть `onCustomCommand` с `controller.packageName`. Если нажатие в панели работает, а в капсуле кнопок нет, то капсула не показывает custom-кнопки.
6. Что видит система. Через adb (если включена отладка по USB):
   - `adb shell dumpsys media_session | grep -A 30 com.volna.music` покажет `PlaybackState` и список `custom actions` (должно быть 2 штуки: дизлайк и лайк). Если их там нет, значит не сработала правка слотов.
   - `adb shell dumpsys notification --noredact | grep -B2 -A 40 com.volna.music` покажет `actions=` уведомления (ожидаем prev, play, next, дизлайк, лайк).
   - `adb shell dumpsys activity services com.volna.music | grep startForegroundCount` (приём из YAQMC issue) для проверки, что foreground реально включён.
7. Настройки капсулы в MagicOS: «Настройки > Домашний экран и обои (или «Рабочий стол») > Динамическая капсула» (путь зависит от версии, ищи по слову «Капсула»), проверить, что для приложения разрешены уведомления и «Музыка» включена. Сравнить с другим плеером (например, Spotify или YouTube Music) для контроля: если его капсула показывает ровно те же кнопки без лайка, это политика капсулы.

## 5. Если капсула показывает только prev/next

Порядок действий (от простого к сложному):

1. Убедиться, что шаги 2-3 выше проходят (в шторке и на локскрине кнопки есть). Если нет, чинить приложение.
2. Если шторка показывает кнопки, а капсула нет, это, скорее всего, **ограничение MagicOS** (капсула рисует фиксированный набор или читает только слоты 1-3) **[ДОГАДКА]**. Сторонний обход через публичный API неизвестен.
3. Компромисс «лайк вместо next/prev в капсуле» (через `SLOT_BACK`/`SLOT_FORWARD`) меняет и системную панель, где потеряется prev или next. Не рекомендуется: нарушает рекомендацию Media3 не подменять стандартные команды. Если пользователь всё же хочет, можно ставить `SLOT_FORWARD` у лайка, а next оставлять на гарнитуре и в приложении, но это решение продукта.
4. Не использовать рефлексию на `framework-magic` и ключи `notification.live.*` (раздел 1.2): нестабильно, непубличный API, дублирует карточку.
5. Отправить фидбэк в Honor (荣耀俱乐部 / «Помощь» на устройстве) с просьбой показывать custom actions MediaSession в капсуле; приложить `dumpsys media_session`.
6. Проверить, не мешает ли кнопка Spotify-подобным способом: у крупных плееров, судя по отсутствию жалоб на форумах, ничего особенного не делается, но и подтверждений нет.

## 6. Что я не смог подтвердить

- Какие кнопки именно показывают Spotify, YouTube Music, NetEase Cloud Music и QQ Music в капсуле Honor (нет надёжных источников).
- Официальной документации Honor Developers по медиа-капсуле нет в найденном (ни регистрации, ни meta-data, ни белого списка; отсутствие в поиске не доказательство отсутствия).
- На какие версии MagicOS распространяются Android 16 Live Updates: данных нет; для X6c на Android 15 не актуально.
- Работа правки из раздела 3 на реальном устройстве: чтение исходников Media3 (ветка `release`, на момент чтения соответствует 1.11.1), не запуск.

## Источники

- https://developer.android.com/media/implement/surfaces/mobile (слоты системных медиа-контролов, Media3)
- https://developer.android.com/media/media3/session/control-playback (media button preferences, custom commands)
- https://github.com/androidx/media/blob/release/libraries/session/src/main/java/androidx/media3/session/CommandButton.java (`getCustomLayoutFromMediaButtonPreferences`, константы слотов)
- https://github.com/androidx/media/blob/release/libraries/session/src/main/java/androidx/media3/session/DefaultMediaNotificationProvider.java (`getMediaButtons`)
- https://github.com/androidx/media/blob/release/libraries/session/src/main/java/androidx/media3/session/MediaSessionLegacyStub.java (преобразование в `PlaybackState` custom actions)
- https://github.com/androidx/media/issues/3495 (skip-кнопки в слотах и легаси-контроллеры)
- https://github.com/YAQMC/YAQMC/issues/32 (Honor GT Pro, капсула из MediaSession, регистрация не нужна)
- https://github.com/AliangHam/hyper_music_buttons (Xiaomi, кнопки из `PlaybackState.getCustomActions`)
- https://github.com/Oyama-Mahiro-onimai/MagicCapsule, https://github.com/lingion/sleepy/pull/185 (реверс `framework-magic`, `notification.live.*`)
- https://club.honor.com/cn/thread-30115431-1-1.html, https://club.honor.com/cn/thread-29413553-1-1.html (форум Honor, капсула и музыка)
- https://deviceatlas.com/device-data/devices/honor/nic-lx1/87078938 (NIC-LX1 = Honor X6c)
- https://developer.android.com/about/versions/16/features/progress-centric-notifications (Android 16 progress-centric notifications)
