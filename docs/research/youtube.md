# YouTube Music для «Волны»: исследование (декабрь 2026)

Дата исследования: 2026-12-11. Источники: исходники yt-dlp (master, релиз 2026.12.06), InnerTubeX (MetrolistGroup/innertubex v0.14.0 от 2026-12-09 — движок Metrolist), ytmusicapi, NewPipeExtractor v0.27.1, плюс практические проверки из контейнера (код в `docs/research/proto/`).

Обозначения: **[ПРОВЕРЕНО]** — запускал из контейнера; **[ИСТОЧНИК]** — взято из кода/changelog открытых клиентов, не проверено мной; **[НЕ ПРОВЕРЕНО]** — гипотеза.

---

## 0. Краткие выводы

1. **Метаданные (поиск, next/радио, browse) работают как раньше** через `WEB_REMIX` на `music.youtube.com/youtubei/v1/*`. Актуальная версия клиента: `1.20261207.01.00` (сервер принимает; у yt-dlp/InnerTubeX в коде `1.20260707.12.00` — тоже работает, версию можно не гнаться за свежей). [ПРОВЕРЕНО]
2. **Гость в 2026 сильно урезан** [ПРОВЕРЕНО из контейнера, IP датацентра]: поиск отдаёт только Videos/Artists/Profiles/Podcasts (нет фильтров Songs/Albums), `FEmusic_home` — только «Podcasts to get you started», `FEmusic_moods_and_genres` → HTTP 404, в `FEmusic_explore` нет кнопки Moods & genres. Для Songs/Albums/Home/Moods нужен вход в аккаунт (подтверждается issue music-assistant #7129: «signed out → no Songs»). Это не проверено под логином — делаем вывод по источникам.
3. **Аудиопоток — главный риск, и он реален.** PoToken/SABR-принуждение дошло до прямых URL:
   - Без `visitorData` любой `/player` из датацентра = `LOGIN_REQUIRED «Sign in to confirm you’re not a bot»`. **С `visitorData` (в `context.client.visitorData` + заголовок `X-Goog-Visitor-Id`) ответ становится `OK` и содержит прямые URL без `n`-параметра и без шифра** (клиенты VISIONOS, ANDROID_VR). [ПРОВЕРЕНО]
   - Но **сами googlevideo-URL для большинства треков отдавали HTTP 403** (кроме одного «белого» ролика dQw4w9WgXcQ) — и в моём прототипе, и в NewPipeExtractor v0.27.1 (он тоже взял `c=VISIONOS`). Вероятная причина — принудительный GVS PoToken / репутация IP датацентра; **отделить одно от другого из контейнера не удалось** (PoToken мне сгенерировать не разрешили, см. §3.6). [ПРОВЕРЕНО: 403; причина — НЕ ПРОВЕРЕНО]
   - На телефоне (домашний/мобильный IP, залогиненный аккаунт, `visitorData` из WebView) поведение, по свидетельству Metrolist (рабочий релиз 14.x), другое: VisionOS direct → SABR → TV и т.д. Надёжность стека нужно подтверждать на устройстве (см. §8).
4. Для работающего трека **скачивание целиком возможно только Range-чанками** (один GET без Range тротлится до скорости воспроизведения: 3.4 МБ за 107 с; чанками по 10 МБ — 0.6 с). [ПРОВЕРЕНО]
5. **Рекомендация**: взять **InnerTubeX 0.14.0 (JitPack)** как основу стриминга (несколько клиентов, SABR/UMP, QuackJS-дешифровка в чистом Kotlin, PoToken-провайдер) + собственные тонкие модели/парсеры для UI Волны; NewPipeExtractor v0.27.1 — как независимый запасной экстрактор. Обе библиотеки GPL-3.0 (учесть лицензию приложения). Подробности — §5, §8.

---

## 1. InnerTube API для YouTube Music

### 1.1 База и заголовки

- Хост: `https://music.youtube.com/youtubei/v1/<endpoint>?prettyPrint=false` (ytmusicapi добавляет `&alt=json&key=AIzaSyC9XL3ZjWddXya6X74dJoCTL-WEYFDNX30`, но ключ не обязателен — мои запросы без него проходят). [ПРОВЕРЕНО]
- Метод POST, `Content-Type: application/json`.
- Заголовки (как у InnerTubeX): `User-Agent: Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0`, `Origin: https://music.youtube.com`, `X-Origin` тот же, `Referer: https://music.youtube.com/`, `X-Goog-Api-Format-Version: 1`, `X-YouTube-Client-Name: 67`, `X-YouTube-Client-Version: <версия>`, `X-Goog-Visitor-Id: <visitorData>`, `Accept-Language`.
- Тело: `{"context":{"client":{"clientName":"WEB_REMIX","clientVersion":"1.20261207.01.00","hl":"ru","gl":"RU","visitorData":"..."}}, ...поля эндпоинта}`. Пустые `hl`/`gl` слать нельзя (HTTP 400) — опускать поле (changelog InnerTubeX 0.13.1).
- `visitorData`: получить `POST /youtubei/v1/visitor_id` (тело — только context) → `responseContext.visitorData`; приходит URL-кодированным (`%3D%3D`), кодировать/декодировать единообразно (я `unquote`). Также приходит в `responseContext.visitorData` любого ответа. [ПРОВЕРЕНО]

### 1.2 Эндпоинты

| Задача | Endpoint | Тело (кроме context) | Статус |
|---|---|---|---|
| Поиск | `search` | `{"query":"...","params":"<фильтр>"}`; продолжение: `continuation=<token>&ctoken=<token>` в query | гость: ПРОВЕРЕНО (без Songs) |
| Подсказки | `music/get_search_suggestions` | `{"input":"daft p"}` | ПРОВЕРЕНО; путь `contents[0].searchSuggestionsSectionRenderer.contents[].searchSuggestionRenderer.suggestion.runs` |
| Плеер | `player` | `{"videoId","contentCheckOk":true,"racyCheckOk":true,"playbackContext":{...}}` | ПРОВЕРЕНО (см. §3) |
| Радио / очередь | `next` | `{"videoId":"X","playlistId":"RDAMVMX","params":"wAEB","isAudioOnly":true,"tunerSettingValue":"AUTOMIX_SETTING_NORMAL"}` | ПРОВЕРЕНО: 50 треков |
| Очередь по id | `music/get_queue` | `{"videoIds":[...]}` или `{"playlistId":"..."}` | ИСТОЧНИК |
| Browse | `browse` | `{"browseId":"..."}` / `{"browseId","params"}` / `{"continuation"}` | ПРОВЕРЕНО частично |
| Лайк трека | `like/like`, `like/dislike`, `like/removelike` | `{"target":{"videoId":"X"}}` (для альбома/плейлиста `{"target":{"playlistId":"..."}}`) | ИСТОЧНИК (ytmusicapi), нужен логин |
| Библиотека/«сохранить трек» | `feedback` | `{"feedbackTokens":["..."]}` (токены из ответов под логином, `menu...toggleMenuServiceItemRenderer`) | ИСТОЧНИК |
| Правка плейлиста | `browse/edit_playlist` | `{"playlistId":"PL..","actions":[{"action":"ACTION_ADD_VIDEO","addedVideoId":"X"}]}`; `ACTION_REMOVE_VIDEO` требует `setVideoId`+`removedVideoId`; `ACTION_ADD_PLAYLIST` (`addedFullListId`), `ACTION_SET_PLAYLIST_NAME` и т.д. | ИСТОЧНИК |
| Создать/удалить плейлист | `playlist/create`, `playlist/delete` | `{"title","description","privacyStatus":"PRIVATE","videoIds":[..]}` / `{"playlistId"}` | ИСТОЧНИК |
| Подписка на артиста | `subscription/subscribe`, `subscription/unsubscribe` | `{"channelIds":["UC.."]}` | ИСТОЧНИК |
| Удалить из истории | `feedback` | `{"feedbackTokens":[<из FEmusic_history>]}` | ИСТОЧНИК |
| Аккаунт | `account/account_menu` | `{}` | ИСТОЧНИК |
| Резолв ссылки | `navigation/resolve_url` | `{"url":"https://music.youtube.com/watch?v=..."}` — InnerTubeX использует, чтобы найти новый videoId переизданного трека | ИСТОЧНИК |
| Слова песен | browse по `browseId` из вкладки `next` | вкладка Lyrics: `MPLYt_...` | ПРОВЕРЕНО id в ответе next |

### 1.3 Клиент WEB_REMIX и другие clientName/версии (по коду на 2026-12)

| Клиент | clientName | id | clientVersion (yt-dlp / InnerTubeX) | Примечание |
|---|---|---|---|---|
| YT Music web | `WEB_REMIX` | 67 | `1.20260707.12.00` (я использовал `1.20261207.01.00` — ок) | метаданные, login |
| Web | `WEB` | 1 | `2.20260708.00.00` | |
| Mobile web | `MWEB` | 2 | `2.20260708.05.00` | |
| Android | `ANDROID` | 3 | `21.26.364` | |
| iOS | `IOS` | 5 | `21.26.4` | UA `com.google.ios.youtube/21.26.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)` |
| TV | `TVHTML5` | 7 | `7.20260707.07.00` / downgraded `5.20260707` | |
| Android Music | `ANDROID_MUSIC` | 21 | `5.34.51` | для гостя `LOGIN_REQUIRED` [ПРОВЕРЕНО] |
| Android VR | `ANDROID_VR` | 28 | `1.65.10` (старее: 1.61.48, 1.43.32) | см. §3 |
| VisionOS | `VISIONOS` | 101 | `1.02` | см. §3 |
| iOS Producer | `IOS_PRODUCER` | 92 | `0.147.945` (yt-dlp) / `0.10` (InnerTubeX) | только muxed itag 18 |
| Web Embedded | `WEB_EMBEDDED_PLAYER` | 56 | | для гостя «unavailable» [ПРОВЕРЕНО] |
| TV Simply Embedded | `TVHTML5_SIMPLY_EMBEDDED_PLAYER` | 85 | `2.0` | «YouTube is no longer supported in this application or device» [ПРОВЕРЕНО] |

### 1.4 Ключевые browseId

| browseId | Что | Результат проверки (гость) |
|---|---|---|
| `FEmusic_home` | Главная | гость: одна полка «Podcasts to get you started» [ПРОВЕРЕНО]; под логином — рекомендации [ИСТОЧНИК] |
| `FEmusic_explore` | Обзор | гость: кнопки New releases / Charts / Podcasts + полки Trending, New music videos [ПРОВЕРЕНО] |
| `FEmusic_new_releases` | Новые релизы | `gridRenderer` → `musicTwoRowItemRenderer` [ПРОВЕРЕНО] (`FEmusic_new_releases_albums` → 404 для гостя) |
| `FEmusic_charts` | Чарты | 4 карусели [ПРОВЕРЕНО] |
| `FEmusic_moods_and_genres` | Настроения и жанры | **404 для гостя** [ПРОВЕРЕНО]; категория: `FEmusic_moods_and_genres_category` + `params` [ИСТОЧНИК] |
| `FEmusic_liked_videos` | Понравившиеся (также `VLLM`) | логин |
| `FEmusic_history` | История | логин |
| `FEmusic_library_landing` | Библиотека | логин |
| `FEmusic_liked_playlists`, `FEmusic_liked_albums`, `FEmusic_library_corpus_artists`, `FEmusic_library_corpus_track_artists` | Подразделы библиотеки | логин [ИСТОЧНИК, ytmusicapi] |
| `VL<playlistId>` | Плейлист | `VLPL..` в результатах поиска [ПРОВЕРЕНО] |
| `MPREb_...` | Альбом; `UC...` — артист | [ИСТОЧНИК] |
| `FEmusic_tastebuilder`, `VLRDPN`, `FEmusic_new_releases_videos` | вспомогательные | [ИСТОЧНИК] |

Гостевые `FEmusic_liked_videos/history/library_landing` возвращают 200 с «sign-in» заглушкой. [ПРОВЕРЕНО]

### 1.5 Параметры поиска

- Формат ytmusicapi: `"EgWKAQ" + <тип> + <суффикс>`; тип: songs `II`, videos `IQ`, albums `IY`, artists `Ig`, playlists `Io`, profiles `JY`, podcasts `JQ`, episodes `JI`; суффикс `AWoMEA4QChADEAQQCRAF`.
- **В декабре 2026 с этим суффиксом гость получает 0 строк (`messageRenderer "No results for"`)**; суффикс из чипов ответа — `AWoIEAQQBRAVEBE%3D`; рабочие чипы гостя: Videos `EgWKAQIQAWoIEAQQBRAVEBE%3D`, Artists `EgWKAQIgAWoIEAQQBRAVEBE%3D` (Profiles `...JYAWoI...`, Podcasts `...JQAWoI...`). Songs/Albums с новым суффиксом (`EgWKAQIIAWoIEAQQBRAVEBE%3D`) для гостя тоже пусто. [ПРОВЕРЕНО]
- **Правило для приложения: никогда не хардкодить params — брать из `chipCloudChipRenderer.navigationEndpoint.searchEndpoint.params` ответа неотфильтрованного поиска**, и кэшировать на сессию. Под логином ожидаются чипы Songs/Videos/Albums/Artists/Playlists… (не проверено).
- Пути в ответе поиска: `contents.tabbedSearchResultsRenderer.tabs[0].tabRenderer.content.sectionListRenderer.contents[]` → `musicCardShelfRenderer` (top result) / `musicShelfRenderer.contents[].musicResponsiveListItemRenderer` / `itemSectionRenderer`. Поле `videoId`: `playlistItemData.videoId` или `flexColumns[0]...text.runs[0].navigationEndpoint.watchEndpoint.videoId`; тип: `watchEndpoint.watchEndpointMusicSupportedConfigs.watchEndpointMusicConfig.musicVideoType` (`MUSIC_VIDEO_TYPE_ATV` — студийный трек, `_OMV` — клип, `_UGC` — пользовательское).
- Продолжение: `musicShelfRenderer.continuations[0].nextContinuationData.continuation`; новые ответы: `continuationItemRenderer.continuationEndpoint.continuationCommand.token`.

### 1.6 Парсинг ответов (renderers)

- **Строка списка (треки/видео/артисты/плейлисты в поиске, плейлистах, истории):** `musicResponsiveListItemRenderer`: `flexColumns[i].musicResponsiveListItemFlexColumnRenderer.text.runs[]` (0 — название, 1 — «тип • артист • …»), `thumbnail.musicThumbnailRenderer.thumbnail.thumbnails[]`, `navigationEndpoint.browseEndpoint.browseId` для артистов/альбомов, `menu.menuRenderer.items[]` (feedbackTokens, лайк `likeButton`), `overlay...watchEndpoint`.
- **Карточка (карусели главной, альбомы, новые релизы):** `musicTwoRowItemRenderer`: `title.runs`, `subtitle.runs`, `navigationEndpoint` → `browseEndpoint.browseId` | `watchEndpoint.videoId` | `watchPlaylistEndpoint.playlistId`.
- **Главная:** `contents.singleColumnBrowseResultsRenderer.tabs[0].tabRenderer.content.sectionListRenderer.contents[]` → `musicCarouselShelfRenderer` (`header.musicCarouselShelfBasicHeaderRenderer.title.runs[0].text`, `contents[]` = `musicTwoRowItemRenderer`/`musicResponsiveListItemRenderer`); `musicImmersiveCarouselShelfRenderer`, `musicDescriptionShelfRenderer`. [ПРОВЕРЕНО для гостя]
- **Moods:** `gridRenderer.items[].musicNavigationButtonRenderer` (`buttonText`, `clickCommand.browseEndpoint.{browseId,params}`); так же устроен `FEmusic_explore` [ПРОВЕРЕНО].
- **Очередь/радио (`next`):** `contents.singleColumnMusicWatchNextResultsRenderer.tabbedRenderer.watchNextTabbedResultsRenderer.tabs[0].tabRenderer.content.musicQueueRenderer.content.playlistPanelRenderer.contents[]` → `playlistPanelVideoRenderer` (`videoId`, `title.runs`, `longBylineText.runs`, `lengthText.runs[0].text`, `thumbnail`, `navigationEndpoint.watchEndpoint`); продолжение — `playlistPanelRenderer.continuations[0].nextRadioContinuationData.continuation`. Вкладки Lyrics/Related: `tabs[1..2].tabRenderer.endpoint.browseEndpoint.browseId` (`MPLYt_…`, `MPTRt_…`). [ПРОВЕРЕНО — 50 треков, 2 вкладки]
- **Автомикс/радио плейлист:** `RDAMVM<videoId>` — радио по треку; `RDEM<...>` — радио по артисту/плейлисту (browse `RDCLAK..`); `RDAMPL<playlistId>` — радио по плейлисту [ИСТОЧНИК]; `params:"wAEB"` включает режим «радио/повтор», `tunerSettingValue` = `AUTOMIX_SETTING_NORMAL` (или `..._IMMEDIATE`)/«Familiar»/«Discover» через params (см. ytmusicapi `get_watch_playlist`).

Прототип: `docs/research/proto/innertube.py` (поиск, подсказки, next, home, explore, new releases, charts, guest library), `probe_player.py` (клиенты). Запуск: `python3 -I innertube.py`.

---

## 2. Авторизация

### 2.1 Вход
- WebView → `https://accounts.google.com/ServiceLogin?service=youtube&continue=https://music.youtube.com/` (после входа редирект на `music.youtube.com`). Читать cookie через `CookieManager.getCookie("https://music.youtube.com")`. Нужны: `SAPISID` (и `__Secure-3PAPISID`, `__Secure-1PAPISID`), `SID`, `HSID`, `SSID`, `APISID`, `__Secure-1PSID`, `__Secure-3PSID`, `__Secure-1PSIDTS`, `__Secure-3PSIDTS`, `LOGIN_INFO`, `VISITOR_INFO1_LIVE`, `YSC`, `SOCS`. Хранить всю cookie-строку (Android Keystore + EncryptedFile/DataStore).
- Тот же WebView-страницу использовать, чтобы получить `visitorData` (`ytcfg.get('VISITOR_DATA')` / `window.yt.config_.VISITOR_DATA`) и `dataSyncId` (`DATASYNC_ID`, формат `<id>||`), а также `LOGGED_IN`, версию клиента `INNERTUBE_CLIENT_VERSION`. Metrolist делает именно так (login-экран + JS `ytcfg`).
- OAuth «TV device flow» (ytmusicapi) нестабилен (issue #813 «Request contains an invalid argument»); не использовать. InnerTubeX умеет опционально TV-bearer для Premium (экспериментально).

### 2.2 SAPISIDHASH [ИСТОЧНИК — InnerTubeX `sapisidAuthHeader`, ytmusicapi `get_authorization`]
```
ts   = unix seconds (UTC)
hash = sha1_hex("$ts $SAPISID https://music.youtube.com")
Authorization: SAPISIDHASH ${ts}_${hash}
```
- Источник SAPISID: `SAPISID`, иначе `__Secure-3PAPISID`, иначе `__Secure-1PAPISID`.
- Origin в формуле = origin запроса (`https://music.youtube.com`; для www — `https://www.youtube.com`).
- Браузер шлёт ещё `SAPISID1PHASH`/`SAPISID3PHASH` в том же заголовке — для InnerTube достаточно `SAPISIDHASH`.
- Обязательные заголовки под логином: `Cookie: <вся строка>`, `Authorization: SAPISIDHASH ...`, `X-Goog-AuthUser: 0` (индекс аккаунта), `Origin`, `X-Goog-Visitor-Id`, плюс `context.client.visitorData`, `context.user.lockedSafetyMode=false`. Cookie `PREF` с `hl`/`gl` — InnerTubeX подмешивает `effectivePrefCookie`.
- Ответ при невалидном/просроченном: HTTP 401/403 → разлогин, снова WebView.

### 2.3 Несколько аккаунтов и бренд-каналы [ИСТОЧНИК]
- Несколько Google-аккаунтов в одном браузере → `X-Goog-AuthUser: N` (0,1,…). Лучше при входе взять один аккаунт; хранить `authUser` в сессии.
- Бренд-аккаунт (канал-«личность»): список — `POST https://music.youtube.com/getAccountSwitcherEndpoint` (или `account/accounts_list`), содержит `pageId` / `datasyncId`. Для запросов от имени бренда: `context.user.onBehalfOfUser = <pageId/delegatedSessionId>` в теле и заголовок `X-Goog-PageId: <delegatedSessionId>`; `dataSyncId` в `context.user`/`request`. В InnerTubeX 0.13.2: «Brand-account sessions send `X-Goog-PageId` on `player`, `stats/playback` and `stats/watchtime`, so plays reach the brand account's YouTube Music history» — т.е. без этого заголовка история пишется в личный аккаунт.
- `remove_history_items` у ytmusicapi не работает с бренд-аккаунтами.

### 2.4 «Прослушивания в историю YouTube»
1. Из ответа `player` взять `playbackTracking.videostatsPlaybackUrl.baseUrl` (и `videostatsWatchtimeUrl.baseUrl`). [ПРОВЕРЕНО: в ответе VISIONOS есть `videostatsPlaybackUrl`, `videostatsDelayplayUrl`, `videostatsWatchtimeUrl`, `ptrackingUrl`, `qoeUrl`, `atrUrl`.]
2. Начало воспроизведения: `GET <videostatsPlaybackUrl.baseUrl>&ver=2&c=WEB_REMIX&cpn=<16 символов из [A-Za-z0-9_-]>` (ytmusicapi), с теми же авторизационными заголовками (Cookie, SAPISIDHASH, X-Goog-AuthUser, при бренде X-Goog-PageId, `X-Goog-Visitor-Id`, `Origin/Referer music.youtube.com`). Успех: HTTP 204. Добавить `&list=<playlistId>` для радио.
3. Прогресс/конец: `GET <videostatsWatchtimeUrl.baseUrl>&ver=2&c=WEB_REMIX&cpn=<тот же>&st=<start>&et=<end>&cmt=<currentMediaTime>&rt=<realtime>&final=1|0&fmt=<itag>` — InnerTubeX шлёт именно такие параметры. Достаточно отправить playback в начале и watchtime на 30-й секунде/в конце.
4. Важно: `c=` должен соответствовать клиенту, получавшему `/player`; если URL получен от VISIONOS/ANDROID_VR (без логина), учёт в историю не попадёт — для истории нужен player-запрос залогиненным клиентом (WEB_REMIX с SAPISIDHASH) или хотя бы playback-URL от такого клиента. Практика: параллельно со стримингом дёргать `player` через WEB_REMIX с cookie только ради `playbackTracking` (его не нужно скачивать). [НЕ ПРОВЕРЕНО без логина — рекомендую проверить на устройстве.]

---
## 3. Получение аудиопотока (главный риск)

### 3.1 Состояние на декабрь 2026 [ИСТОЧНИК: код yt-dlp 2026.12.06 `_base.py`/`_video.py`, CHANGELOG InnerTubeX]

- **Веб-клиенты** (`WEB`, `WEB_REMIX`, `MWEB`, `WEB_SAFARI`) отдают только SABR-форматы / URL, требующие **GVS PO Token** (BotGuard) — `GvsPoTokenPolicy(required=True)` для HTTPS и DASH, HLS не обязателен; плюс JS-челленджи (`n`, `signatureCipher`) решаются внешним JS-рантаймом (yt-dlp 2026.12: «YouTube extraction without a JS runtime has been deprecated», по умолчанию нужен deno; провайдеры bun/deno/node/quickjs).
- **yt-dlp по умолчанию** (2026.12.06): гость — `tv_samsung`, `visionos` (JS-less: `visionos`); с cookies — `tv_downgraded`, `web`; Premium — `tv_downgraded`, `web`. `android_vr` **удалён из дефолтов**: комментарий в коде — «Since 2026.07 intermittent POT enforcement…; Since 2026.08.17 ALL formats (incl. live HLS and itag 18) are 403'd with version 1.65.10». `android` клиент «now requires sign-in for every video». `ios`: нужен GVS/Player PO Token, куки не поддерживает.
- **InnerTubeX 0.14.0 (Metrolist)**: порядок для аудио — YouTube Music SABR-профили (WEB_REMIX_SABR с PoToken), затем direct-клиенты `VISIONOS` → `ANDROID_VR_1_65_10` (помечен broken: «normal audio returned HTTP 403 on the second media range», остаётся probe-only), `TVHTML5_SAMSUNG` (беспошлинный, но «YouTube forbids its media until pre-roll ads would end, so extraction waits up to 35 seconds»), `IOS_PRODUCER` (только muxed itag 18: 360p-видео + AAC, последний фолбэк), `WEB_EMBEDDED` — только probe. `MWEB_SABR`, `WEB_SAFARI_SABR` — probe-only (4xx). Безтокенный SABR играет ~50–100 с, потом `ATTESTATION_REQUIRED`/protection-pending → поэтому «late PO token» (токен подключается к SABR-запросам позже, ждёт до 30 с, нужен перед 80-й секундой). `visionOS 0.1` — исключён из автоматики.
- **NewPipeExtractor v0.27.1** (JitPack, 2026): в моём запуске для гостя выбрал `c=VISIONOS`, direct URL без `pot`, без `n`, без шифра.
- Дешифровка: InnerTubeX использует **QuackJS** (`com.github.MetrolistGroup.quackjs:quackjs:0.1.4`, хостится на JitPack, «без JS-движков/JNI») для `signatureCipher` и `n`-челленджа; NewPipeExtractor — Rhino 1.8.1 (подтянут как зависимость). Для VISIONOS/ANDROID_VR/IOS ни `n`, ни cipher **не нужны** [ПРОВЕРЕНО: в URL нет `n=`; `signatureCipher` = 0].

### 3.2 Что я проверил из контейнера (гость, IP датацентра)

Тест `/player` (`probe_player.py`, `matrix.py`), `Origin`/UA клиентов как в yt-dlp:

| Клиент | Без visitorData | С visitorData |
|---|---|---|
| VISIONOS 1.02 | LOGIN_REQUIRED (bot) | OK, 5 прямых аудио-URL (itag 139/140/249/250/251), `serverAbrStreamingUrl` + `hlsManifestUrl` тоже есть |
| ANDROID_VR 1.65.10 | LOGIN_REQUIRED | OK, 4 прямых URL (нет 139), SABR url |
| IOS 21.26.4 | LOGIN_REQUIRED | OK, но URL отсутствуют: только SABR/HLS manifest (для 1 из 8 — HLS, для остальных SABR_ONLY) |
| ANDROID 21.26.364 | LOGIN_REQUIRED | OK, только SABR (нет `url`) |
| TVHTML5 7.x / tv_samsung | LOGIN_REQUIRED | `UNPLAYABLE «The page needs to be reloaded»` (нужен sts/JS-плеер или реклама, у yt-dlp для tv — `FORCE_STS_V8`) |
| WEB_REMIX, WEB, MWEB | LOGIN_REQUIRED | `UNPLAYABLE «The page needs to be reloaded»` (нужен PoToken/sts/webpage config) |
| ANDROID_MUSIC 5/7.x | `LOGIN_REQUIRED «Please sign in»` всегда | то же |
| WEB_EMBEDDED / TV_SIMPLY_EMBEDDED | ERROR | ERROR («This video is unavailable» / «no longer supported») |

**Скачивание по URL (первые 500 КБ, `Range: bytes=0-511999`)**:
- `dQw4w9WgXcQ` (Rick Astley): VISIONOS → 206/512000 байт; ANDROID_VR → 206/512000. NewPipeExtractor v0.27.1 → 206/512000.
- Остальные 13 проверенных треков из радио-очереди: URL выдан (OK + прямые URL), но **googlevideo → HTTP 403** (VISIONOS и ANDROID_VR; также 403 у NewPipeExtractor, что подтверждает: проблема не в моём клиенте). HLS-манифест VISIONOS открывается (200), но **сегменты → 403** тоже.
- Последовательные range у ANDROID_VR на единственном «белом» ролике: 1-й диапазон 206, 2-й и далее **403** (воспроизводит запись в changelog InnerTubeX и комментарий yt-dlp); у VISIONOS все 4 последовательных диапазона и даже запрос без Range — 200/206.
- yt-dlp 2026.12.06 (pip, без JS-рантайма и PoToken-провайдера) из этого же контейнера: `visionos player response playability status: LOGIN_REQUIRED` (он не получил visitorData: страница `music.youtube.com/watch` ответила 429 с этого IP) → «Sign in to confirm you’re not a bot».

Вывод: **отдельно взятый «tokenless direct» из датацентра сейчас работает лишь выборочно**. Для телефона с реальным IP это может быть иначе (Metrolist ставит VISIONOS первым именно потому, что на устройствах он работает), но гарантии нет — надо закладывать PoToken/SABR как «план Б, который включается по факту 403».

### 3.3 PoToken / BotGuard [ИСТОЧНИК]
- Три вида: **Player PO Token** (в `serviceIntegrityDimensions.poToken` тела `/player`), **GVS PO Token** (параметр `pot=` в URL videoplayback / SABR-запросах), **Subs PO Token** (субтитры).
- Токены сейчас **привязаны к контенту** («Tokens are no longer static and must be generated per-video»; для GVS ключ привязки — `visitorData`/`dataSyncId`/videoId).
- Генерация: BotGuard VM в браузере/WebView. Рецепт Android: скрытый `WebView` на `https://www.youtube.com/` (или `music.youtube.com`), загрузка `jnn/v1/Create` challenge (`requestKey` YouTube Web = `O43z0dpjhgX20SCx4KAo`), исполнение интерпретатора, `GenerateIT`, минт токена для идентификатора. Готовые реализации: bgutils-js (npm), `bgutil-ytdlp-pot-provider` (yt-dlp plugin), в Metrolist — собственный `metro-wv2-helper` (WebView2) и Android WebView-провайдер, хост-приложение поставляет `TokenProvider`. В InnerTubeX токен остаётся ответственностью приложения (интерфейс `TokenProvider`, `peekCachedPoToken`).
- **Я не генерировал PoToken**: попытка запустить bgutils-js в этой среде была заблокирована политикой автоматического режима, поэтому «помогает ли PoToken получить 200 для тех самых 403» — НЕ ПРОВЕРЕНО. Это надо проверить на устройстве (шаг в §8).

### 3.4 SABR [ИСТОЧНИК]
- Поле `streamingData.serverAbrStreamingUrl` (есть почти у всех клиентов) + `videoPlaybackUstreamerConfig`; запрос — protobuf (`VideoPlaybackAbrRequest`) POST, ответ — UMP-контейнер (parts: MEDIA_HEADER, MEDIA, SABR_REDIRECT, NEXT_REQUEST_POLICY, STREAM_PROTECTION_STATUS...). Реализован в InnerTubeX (`SabrAudioStream`, seekable segmented sources) и в проекте `googlevideo` (LuanRT). Для ExoPlayer — собственный `DataSource`/`MediaSource` поверх SABR; сложно, лучше брать готовое.
- Если у вас direct URL работает — SABR не нужен (проще, Range, DASH-совместимо с ExoPlayer ProgressiveMediaSource).

### 3.5 Ретраи по ошибкам (как делают Metrolist/yt-dlp)
- `LOGIN_REQUIRED` + «not a bot» → пересоздать `visitorData` (или передать login-cookie), затем следующий клиент.
- `playabilityStatus.status`: `OK` / `UNPLAYABLE` / `LOGIN_REQUIRED` / `AGE_VERIFICATION_REQUIRED` / `CONTENT_CHECK_REQUIRED` / `ERROR`; для music-контента без прав (тип `MUSIC_VIDEO_TYPE_ATV` и региональные блоки) — `reason`.
- HTTP 403 на videoplayback → пометить клиент «unhealthy» на сессию (`ClientHealthMonitor` в InnerTubeX), перейти по цепочке; URL нельзя «чинить», нужно перезапросить `/player`.
- URL живут `expiresInSeconds` (см. §6) — но при смене IP (Wi-Fi ↔ мобильная сеть) URL, подписанный `ip=`, перестаёт работать → перезапрос.

### 3.6 Рекомендованная цепочка (по убыванию надёжности, обновлять по факту)
1. **Если залогинен**: `WEB_REMIX` (music.youtube.com) с cookie+SAPISIDHASH+visitorData → форматы SABR / direct с PoToken → InnerTubeX SABR (`WEB_REMIX_SABR`, токен через WebView-провайдер, подтягивать «late token»).
2. `VISIONOS` 1.02 direct audio (без токена, без JS) — самая быстрая ветка; проверяется Range (≥2 запроса) до отдачи плееру.
3. `TVHTML5` / `TVHTML5_SAMSUNG` (cookie/QuackJS для `n`; Samsung ждёт рекламу до 35 с).
4. `ANDROID_VR` 1.65.10 — только если первые ссылки отдают 206 на ВТОРОЙ диапазон; иначе отметить broken.
5. `IOS_PRODUCER` — muxed itag 18 (аудио 192/44.1 kHz AAC в MP4 + низкое видео): плеер должен уметь играть аудио из файла с видео-дорожкой (отключить video track).
6. Резерв: NewPipeExtractor `StreamInfo.getInfo(url)` (§5) — независимая реализация (у них свой выбор клиентов и обновления через JitPack, выходят быстрее нашего собственного кода).
7. Для **ролика, недоступного ни одним клиентом** — показывать «недоступно», не зацикливаться.

### 3.7 Как быстро чинить при поломке (процесс)
- **Дистанционный конфиг** (JSON с GitHub raw/Firebase Remote Config): список клиентов (clientName/version/UA/clientId/host), порядок цепочки, флаги broken, `WEB_REMIX` версия, параметры поиска. Сам по себе поломку не лечит, но позволяет сменить порядок/версии без релиза.
- Подписаться на релизы: InnerTubeX (`CHANGELOG.md`, JitPack tag `v0.x`), NewPipeExtractor, yt-dlp (`_base.py` → `INNERTUBE_CLIENTS` — это «эталон» версий/UA, копируйте оттуда), `LuanRT/BgUtils`.
- Авто-контрольный скрипт CI (nightly): прогнать `proto/probe_player.py`+`matrix.py` (с логином через секрет — отдельно) и алертить, если доля DL_OK < порога; запас — те же клиенты yt-dlp.
- Версию InnerTubeX/NewPipeExtractor пиновать (`0.x` ломает API между минорными), обновлять руками после чтения changelog.

---

## 4. Практическая проверка (прототип)

Файлы в `docs/research/proto/` (Python stdlib; запуск `python3 -I <script>`, ничего не логинится, личных данных нет):
- `probe_player.py` — `/player` на 12 клиентах + скачивание 500 КБ; `get_visitor_data()` через `visitor_id`.
- `innertube.py` — гостевой клиент WEB_REMIX: search, suggestions, next, home, explore, new releases, charts, library (guest), resolve_stream.
- `probe_ranges.py`, `matrix.py` — последовательные Range / матрица «клиент × трек».
- `download_test.py` — полный файл: один GET vs Range 1/10 МБ, форматы, expire.
- `newpipe/NpTest.java` + `pom.xml` — NewPipeExtractor v0.27.1 на JVM (`mvn dependency:copy-dependencies -DoutputDirectory=lib`, `javac -cp "lib/*:." NpTest.java`, `java -cp "lib/*:." NpTest <videoId...>`).

Итоги (контейнер, 2026-12-11, гость):

| Проверка | Результат |
|---|---|
| Поиск (`search`, неотфильтрованный) | OK: 10–14 строк; верхний результат — «Video • Daft Punk • 628M views» |
| Поиск с фильтрами Songs/Albums | **0 строк** (гость); Videos — 20, Artists — 13, Playlists — 2 |
| Подсказки | OK: `daft punk`, `daft punk harder better faster stronger`, … |
| Радио `next` + `RDAMVM<id>` | OK: 50 треков, 2 вкладки (Lyrics `MPLY…`, Related `MPTR…`) |
| Главная гостя | 1 полка «Podcasts to get you started» |
| Moods & genres | 404 |
| Explore | Новые релизы / Чарты / Подкасты; полки Trending, New music videos |
| New releases | OK (`gridRenderer`) |
| Charts | OK (4 полки) |
| `/player` без visitorData | LOGIN_REQUIRED у всех клиентов, кроме одного ролика |
| `/player` с visitorData | OK у VISIONOS, ANDROID_VR, IOS, ANDROID; direct URL — только VISIONOS, ANDROID_VR |
| Скачать 500 КБ | 206 — только dQw4w9WgXcQ (VISIONOS, ANDROID_VR, NewPipe); остальные 13 треков → 403 |
| NewPipeExtractor v0.27.1 | работает, `getAudioStreams()` = 5 (139, 140, 249, 250, 251), клиент VISIONOS; 206 на 1 треке, 403 на остальных |
| yt-dlp 2026.12.06 (pip) | не получил данные: webpage 429, затем LOGIN_REQUIRED |

Что **сработало** по клиентам: метаданные — WEB_REMIX. Стрим — VISIONOS direct (`c=VISIONOS`, без токена; но 403 для большинства треков в этом окружении), ANDROID_VR (первый Range). Не сработало: ANDROID_MUSIC, WEB_*/MWEB/TV (`needs reload`), ANDROID/IOS (только SABR/HLS), embedded (ERROR).

---

## 5. Библиотеки для Android

| Вариант | Плюсы | Минусы |
|---|---|---|
| **InnerTubeX** `com.github.MetrolistGroup.innertubex:innertubex:v0.14.0` (JitPack; зависимость `com.github.MetrolistGroup.quackjs:quackjs:0.1.4`; нужен `maven("https://jitpack.io")` с `includeGroup` для обоих) | KMP/Android; страницы (home, album, artist, playlist, search, moods, charts, lyrics, queue), аккаунт/бренд-аккаунты, SABR/UMP, QuackJS без JNI, клиенты + fallback, playback-статистика (`registerPlayback/Watchtime`), `X-Goog-PageId`; актуален (релизы каждые 1–2 нед., 0.14.0 от 2026-12-09) | GPL-3.0; `0.x` ломает API; Ktor 3.6.2 / kotlinx.serialization 1.13.0 / Kotlin 2.5.0 (подгоняйте версии); тяжёлый |
| **Свой InnerTube на OkHttp/Ktor + kotlinx.serialization** | полный контроль, лёгкий; метаданные в UI устойчивы | стриминг (PoToken, SABR, cipher) всё равно нужно брать готовым; JSON глубоко вложен → писать парсеры (`walk('musicResponsiveListItemRenderer')` как в прототипе) |
| **NewPipeExtractor** `com.github.teamnewpipe:NewPipeExtractor:v0.27.1` (JitPack; есть `0.26.5` и пр.; Rhino 1.8.1, jsoup, nanojson, protobuf-javalite, okhttp для Downloader) | независимый экстрактор стримов (проверен на JVM: см. §4), Android-совместим | нужна реализация `Downloader` на OkHttp (есть в `NpTest.java`); GPL-3.0; YT Music — только через `YoutubeMusic*Extractor` (поиск), не нужен нам для browse |
| yt-dlp на устройстве (Chaquopy) | быстрее всего адаптируется | тяжело, нужен JS-рантайм для web-клиентов; для резерва — как отладочный инструмент |
| ytmusicapi (Python) | эталон парсеров/params | только справочно |

**Рекомендация.** Метаданные (поиск/главная/библиотека/лайки/плейлисты/радио) — **свой тонкий клиент на OkHttp + kotlinx.serialization** с моделями только на нужные поля (JSON динамический — читать через `JsonElement` и «поиск по ключу» как в `innertube.py`, а не жёсткие data-классы), чтобы не зависеть от GPL-ядра UI-логики. Стриминг — **InnerTubeX как зависимость** (`InnerTubeExtractor.extract(videoId, hints, audioQuality)`), NewPipeExtractor — запасной экстрактор за интерфейсом `StreamResolver`. Если лицензия GPL-3.0 неприемлема — писать цепочку клиентов самим по эталону yt-dlp (`INNERTUBE_CLIENTS`, 400 строк) + PoToken через WebView.

**JS-движок / WebView:**
- Для VISIONOS/ANDROID_VR/IOS_PRODUCER/TV (без шифра) — **не нужен**.
- Для web/TV с `n`/cipher — **не Rhino/QuickJS-JNI**, а InnerTubeX-QuackJS (чистый Kotlin) или Rhino (NewPipe) — Android-совместимо.
- **WebView нужен** (1) для входа и cookie/visitorData/dataSyncId, (2) для PoToken (BotGuard), если дойдёт до SABR/GVS-токена. WebView API 24+; PoToken минтить в скрытом WebView с `requestKey O43z0dpjhgX20SCx4KAo`.

Версии для старта: Media3 `androidx.media3:media3-*:1.11.1` (стабильная; `1.12.0-rc01` — кандидат), OkHttp `5.5.1`, kotlinx-serialization-json `1.13.0`, Ktor client `okhttp` `3.x` (InnerTubeX использует 3.6.2), Rhino `1.9.3` (если нужен напрямую).

---

## 6. Скачивание (офлайн)

### 6.1 Полный файл по URL [ПРОВЕРЕНО]
Трек dQw4w9WgXcQ (3:33), клиент VISIONOS, URL с `expiresInSeconds=21540`:

| Способ | itag 140 (m4a, 3 449 447 Б) | itag 251 (opus, 3 433 755 Б) |
|---|---|---|
| Один GET без Range | 200, **107.1 с** (≈32 КБ/с — тротлинг до скорости воспроизведения) | 200, **107.1 с** |
| Range-чанки по 1 МБ | 206 ×4, **2.8 с** | 206 ×4, **2.8 с** |
| Range-чанки по 10 МБ | 206, **0.8 с** (весь файл одним чанком) | 206, **0.6 с** |
| Целостность | md5 всех трёх способов совпал | md5 совпал |

Выводы: (1) обрывов не было; (2) **качать только Range-чанками**; yt-dlp использует `http_chunk_size=10485760` (10 МБ) именно из-за этого; Metrolist/ExoPlayer — тоже ranged-запросы (`&range=` в query или заголовок); (3) у ANDROID_VR после первого диапазона — 403, поэтому для скачивания он не годится; (4) без `ratebypass`/Range не пытаться качать одним потоком.
Параллелить чанки одного файла не нужно (и небезопасно по анти-бот политике): последовательные 10 МБ-чанки + 2–3 параллельных трека максимум.

### 6.2 Формат для скачивания
- Для скачивания брать то же, что и для потока «Высокое»: **itag 251 (Opus, WebM)** при том же размере, что 140, но качество лучше (VBR до ~160 kbps, 48 kHz); либо **140 (AAC-LC 128 kbps, M4A)**, если нужна совместимость плееров и теги/обложка внутри файла (MP4 `moov` атомы; WebM теги/обложки — хуже). ExoPlayer/Media3 играет оба; если файл будет использоваться только внутри приложения — берите 251; если планируется экспорт в «Файлы»/другие плееры — 140. Таблица всех itag — §7.

### 6.3 Срок жизни URL и очередь
- `streamingData.expiresInSeconds` = **21540 с (~6 ч)**, `expire=` в URL = now + 21600 [ПРОВЕРЕНО]. URL привязан к `ip=` — смена сети (Wi-Fi → LTE) может дать 403.
- Для очереди загрузок: **не хранить URL**; хранить `videoId` + выбранный itag-профиль; перед каждой загрузкой (и после каждого 403/416/IOException «expired») звать `/player` заново, сразу качать. Длинные очереди — резолвить URL «just-in-time» (за 1–2 трека вперёд), не пачкой. Для возобновления — хранить количество скачанных байт и продолжать `Range: bytes=N-`; `contentLength` из ответа `/player` сравнивать с итогом.
- Бэкграунд: `WorkManager` (+ foreground service для длинных очередей, `NetworkType.UNMETERED` по настройке «только Wi-Fi»), повтор с экспоненциальным backoff при 403/429 (добавить jitter, не больше 1–2 запросов `/player` в секунду).

### 6.4 Media3: DownloadManager+SimpleCache vs свой загрузчик
| | Media3 `DownloadManager` + `CacheDataSource`/`SimpleCache` (`NoOpCacheEvictor`) | Собственный загрузчик в файлы |
|---|---|---|
| Хранение | кэш ExoPlayer (спаны `.v3.exo`), ключ — `customCacheKey` (используйте `videoId+itag`, **не URL**, иначе после смены expire кэш не найдётся) | обычные файлы `.m4a/.webm` + БД Room |
| Плеер | `CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(okHttpFactory)` — оффлайн-воспроизведение «само», seek работает; те же MediaItem | `MediaItem.fromUri(file)`; seek — норм для m4a (moov в начале у YT), webm — тоже |
| Резолв URL | нужен свой `ResolvingDataSource` (YT-URL протухает, а ключ кэша — фикс) — как делает Metrolist | не нужен |
| Прогресс/возобновление/ограничения сети | встроено (`DownloadService`, `Requirements`) | писать самим (WorkManager) |
| Экспорт/метаданные/обложки | нельзя вынуть файл (формат кэша) | можно встроить теги (jaudiotagger/ffmpeg-kit) и экспортировать |
| Риск | кэш может повредиться при обновлении Media3 | больше кода |

**Рекомендация:** «Скачанные» — **собственные файлы** (папка app-specific storage, `Room`: videoId, itag, путь, размер, hash, дата, метаданные), загрузка чанками по 10 МБ в `WorkManager`; воспроизведение — через `MediaItem` с `file://`/`content://` (приоритет: локальный файл → иначе потоковый URL). Для потокового режима использовать `SimpleCache` с `LeastRecentlyUsedCacheEvictor` (например 512 МБ) и `customCacheKey = videoId + itag`. Если нужно максимально быстро — `DownloadManager` + `NoOpCacheEvictor` тоже годится, но экспорт/теги тогда невозможны.
- **Обложки и метаданные офлайн:** сохранять `thumbnails` (самая крупная из `thumbnail.thumbnails[]`, для `lh3.googleusercontent.com` можно менять `=w544-h544`, `yt3.googleusercontent.com`; для i.ytimg.com — `maxresdefault.jpg`/`hqdefault.jpg`) в файл при скачивании; название/артист/альбом/длительность/`videoId`/`loudnessDb` (для нормализации: `playerConfig.audioConfig.loudnessDb`, `perceptualLoudnessDb`) — в Room; MediaMetadata (`setArtworkUri(file)`) для уведомления/lockscreen.

---

## 7. Аудио-форматы (itag)

Данные ниже — из реальных ответов VISIONOS/NewPipe для обычного трека (3:33). Размер 1 минуты = `averageBitrate × 60 / 8`.

| itag | Кодек | Контейнер | averageBitrate (проверено) | Размер 1 мин | `audioQuality` | Кто отдаёт |
|---|---|---|---|---|---|---|
| 139 | HE-AAC (mp4a.40.5), 22.05 kHz | M4A | ~49 kbps | ~0.37 МБ | LOW | всем [ПРОВЕРЕНО] |
| 249 | Opus 48 kHz | WebM | ~46 kbps (nominal 50) | ~0.35 МБ | LOW | всем [ПРОВЕРЕНО] |
| 250 | Opus | WebM | ~61 kbps (nominal 70) | ~0.46 МБ | LOW | всем [ПРОВЕРЕНО] |
| 140 | AAC-LC (mp4a.40.2), 44.1 kHz | M4A | ~130 kbps | ~0.97 МБ | MEDIUM | всем [ПРОВЕРЕНО] |
| 251 | Opus | WebM | ~129 kbps (nominal 160, VBR) | ~0.97 МБ | MEDIUM | всем [ПРОВЕРЕНО] |
| 141 | AAC-LC 256 kbps | M4A | ~256 kbps | ~1.9 МБ | HIGH | **только Premium / YT Music** [ИСТОЧНИК, не видел у гостя] |
| 774 | Opus ~256 kbps | WebM | ~256 kbps | ~1.9 МБ | HIGH | **только Premium** [ИСТОЧНИК] |
| 256 / 258 | AAC 5.1 (surround) | M4A | 192/384 | | | редкие видео [ИСТОЧНИК] |
| 18 | AAC 192? (muxed 360p) | MP4 | ~96–192 | | | IOS_PRODUCER/гость, видео-дорожка |

Для гостя в ответах VISIONOS/ANDROID_VR/NewPipe было ровно 139/140/249/250/251 [ПРОВЕРЕНО]; 141/774 в бесплатном аккаунте не приходят — подтвердить на реальном Premium нельзя (нет логина), поэтому выбор по факту наличия itag, а не по флагу Premium.

### Маппинг уровней качества → itag (с фолбэком)
Выбор по `mimeType`/`itag` из `adaptiveFormats` с `url` (или после дешифровки); не найден — следующий:

| Уровень | Приоритет itag | Примерный битрейт |
|---|---|---|
| Низкое | 249 → 139 → 250 → 140 | 46–50 kbps |
| Обычное | 140 → 251 → 250 | 128 kbps |
| Высокое | 251 → 140 → (774/141, если есть и разрешено) | 128–160 kbps VBR |
| Максимальное | 774 → 141 → 251 → 140 | 256 kbps (если Premium), иначе 251/140 |

Три независимые настройки: «Wi-Fi» (стрим), «Мобильная сеть» (стрим; по умолчанию «Обычное»/«Низкое») и «Скачивание» (по умолчанию «Высокое»). Для DASH-плееров переключать на лету нельзя (URL разные) — применять при следующем треке; для SABR — `audioQuality`-подсказка в запросе. Битрейт не равен качеству: opus 251 ≈ AAC 140 по размеру, но чище.

---

## 8. Итоговая стратегия и открытые вопросы

**Архитектура.**
```
UI ── Repository ── YtmApi (свой OkHttp-клиент, WEB_REMIX, cookie+SAPISIDHASH, visitorData) ── метаданные/лайки/плейлисты/история
                └─ StreamResolver (интерфейс) ──► InnerTubeX extractor → цепочка клиентов (§3.6) → ExoPlayer (ResolvingDataSource, Range-чанки)
                                               └─► NewPipeExtractor v0.27.1 (запасной)
                └─ Downloader (WorkManager, чанки 10 МБ) → файлы + Room
                └─ PlaybackReporter (videostatsPlaybackUrl / WatchtimeUrl, X-Goog-PageId)
RemoteConfig (клиенты/порядок/версии) + PoToken-провайдер (скрытый WebView, включается по факту 403)
```

**Что ещё нужно проверить на устройстве (нельзя из контейнера):**
1. С реальным IP: проходят ли Range-запросы VISIONOS direct для обычных треков (в контейнере 403 у 13 из 14).
2. С логином: чипы Songs/Albums в `search`, главная (`FEmusic_home` рекомендации), `FEmusic_moods_and_genres`, `FEmusic_liked_videos`, history, library; наличие 141/774 у Premium.
3. Генерация PoToken в WebView и влияние `pot=` на 403 (direct) и на SABR (WEB_REMIX_SABR из InnerTubeX).
4. Запись истории (`videostatsPlaybackUrl`, 204) для основного и бренд-аккаунта.

**Риски.** Нарушение ToS YouTube (личное использование, свой аккаунт — риск блокировки аккаунта; Metrolist пишет «no reports of bans», но гарантий нет); GPL-3.0 у InnerTubeX/NewPipeExtractor; быстрая смена клиентов (yt-dlp за 2026 несколько раз менял дефолты: android_vr → visionos/tv_samsung); тротлинг без Range; региональные блоки и IP-репутация (датацентровый IP = «not a bot»). Планировать «ежемесячный ремонт» клиентского слоя и удалённый конфиг.

---

### Источники
- yt-dlp: `yt_dlp/extractor/youtube/_base.py`, `_video.py` (master, 2026.12.06), PO Token Guide (wiki)
- InnerTubeX README/CHANGELOG (v0.14.0, 2026-12-09), `InnerTube.kt`, `YouTubeClient.kt`; Metrolist (MetrolistGroup/Metrolist), PR #4473
- ytmusicapi (`parsers/search.py`, `mixins/library.py`, `mixins/playlists.py`, `helpers.py`, `constants.py`)
- music-assistant/support#7129 (гостевой поиск без Songs)
- NewPipeExtractor v0.27.1 (JitPack), проверка на JVM
- Maven: dl.google.com (media3), repo1.maven.org (okhttp, kotlinx-serialization, ktor, rhino)
