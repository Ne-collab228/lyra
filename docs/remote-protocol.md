# Связь мода Hvoya Lyra с Lyra для Windows, версия 1

Музыку играет Lyra. Мод только показывает состояние и отдаёт команды. Оба на одном компьютере.

## Подключение

- Lyra слушает случайный порт только на loopback. Порт и токен на этот запуск (32 hex) лежат в `remote.port`
  в папке данных Lyra: строка 1 порт, строка 2 токен, строка 3 pid. Файл пишется во временный и переименовывается,
  при выходе удаляется. Рядом уже есть `instance.port`, его не трогаем.
- Папка данных: Windows `%LOCALAPPDATA%\Lyra`, иначе `$XDG_DATA_HOME/Lyra` или `~/.local/share/Lyra`.
  В моде путь можно переопределить: `-Dhvoya.lyra.dir=...` (для проверок).
- TCP, UTF-8, один JSON-объект на строку, `\n` в конце. Строка клиента не длиннее 64 КиБ, строка Lyra не длиннее 1 МиБ.
- Первая строка клиента: `{"hello":1,"token":"…","client":"Hvoya Lyra 1.0.0"}`. Неверный токен, первая строка
  не за 2 с или не JSON — соединение закрывается без ответа.
- Ответ: `{"hello":1,"app":"0.1.8","features":["search","library","lyrics","wave","volume","like"]}`, затем сразу
  события `state` и `queue`. Чего нет в `features`, того мод не показывает.
- Незнакомые поля и события обе стороны пропускают. Не больше 4 клиентов.
- Если Lyra не запущена, мод пробует снова раз в 3 с и не пишет об этом в журнал каждый раз.

## События Lyra

`{"event":"state", …}` — при каждом значимом изменении (трек, пауза, перемотка, громкость, оценка), не чаще 10 раз
в секунду, и раз в 5 с во время игры:

```json
{"event":"state","track":{"id":"…","title":"…","artists":"…","album":"…","durationMs":243000,"cover":"ключ","like":"LIKE|DISLIKE|NONE","explicit":false},
 "playing":true,"buffering":false,"positionMs":7000,"durationMs":243000,"volume":0.8,"muted":false,
 "repeat":"OFF|ALL|ONE","shuffle":false,"canLike":true,
 "source":{"kind":"WAVE|ALBUM|PLAYLIST|LIKED|SEARCH|OTHER"},"colors":{"background":"#112233","accent":"#2EE6C5"},"error":null}
```

`track` равен `null`, если ничего не выбрано. Между событиями мод сам ведёт время от `positionMs`.
`canLike` — выполнен ли вход. `colors` — цвета обложки, как в самой Lyra.

`{"event":"queue","index":1,"items":[трек, …]}` — при изменении очереди; не больше 200 треков вокруг текущего,
`"offset"` — номер первого в полной очереди. Поля трека те же, что выше.

## Команды мода

`{"id":7,"do":"next"}` → `{"id":7,"ok":true}` или `{"id":7,"ok":false,"error":"код","message":"текст для игрока"}`.
Коды: `bad_request`, `unknown`, `not_found`, `offline`, `login`, `busy`, `failed`.

| do | поля | ответ |
|---|---|---|
| `toggle`, `play`, `pause`, `next`, `previous` | | |
| `seek` | `positionMs` | |
| `volume` | `value` 0…1 | |
| `mute` | `value` | |
| `repeat` / `shuffle` | `value` | |
| `like` | `value`: LIKE, DISLIKE, NONE; `track` (по умолчанию текущий) | |
| `queue.skip`, `queue.remove` | `index` в полной очереди, `track` для сверки | |
| `queue.move` | `from`, `to`, `track` | |
| `queue.next`, `queue.add` | `track` | |
| `wave` | необязательно `activity`, `mood`, `character`, `language` (имена из Lyra), `track` — волна от трека | |
| `search` | `query`, `filter`: SONGS, VIDEOS, ALBUMS, ARTISTS, PLAYLISTS, ALL | `items` |
| `library` | | `items`: «Мне нравится» и плейлисты |
| `open` | `kind`, `ref` из списка | `title`, `items` |
| `playFrom` | `list` из ответа, `index` | |
| `lyrics` | `track` | `synced`: [{`ms`,`text`}] или `text` |
| `cover` | `key`, `size` 64…512 | `png` (base64), квадрат |
| `show` | | вывести окно Lyra вперёд |

Ответы `search`, `library` и `open` содержат `list` — номер списка в Lyra; она помнит последние 20 списков клиента.
Элемент списка: `{"kind":"TRACK|ALBUM|ARTIST|PLAYLIST|LIKED","ref":"…","title":"…","subtitle":"…","cover":"ключ","track":{…}}`.

## Безопасность

- Только loopback и только с токеном; сравнение токена за постоянное время.
- Наружу не уходят cookie, токены Google, адреса потоков и почта аккаунта; в журнал Lyra не пишутся токен и запросы поиска.
- В настройках Lyra есть выключатель «Управление из Minecraft», по умолчанию включён.
- `cover` отдаёт картинки только по ключам, которые Lyra сама выдала, не по адресам от клиента.

## Уточнения

- `index` в событии `queue` — место в полной очереди; место внутри `items` равно `index - offset`.
- У одного клиента одновременно выполняется не больше 8 долгих запросов (`search`, `library`, `open`, `lyrics`, `cover`), остальные получают `busy`. Ответы могут прийти не по порядку, сверять по `id`.
- `track` и `open` принимают только то, что Lyra уже присылала по этой связи, иначе `not_found`.
- `ok` значит «принято». Если сервер не принял оценку, она вернётся назад в `state`. Ошибки воспроизведения приходят в `state.error`.
- При пустой очереди `toggle`, `play`, `next`, `previous` и `seek` отвечают `not_found`, `pause` отвечает `ok`.
- `shuffle` во время волны отвечает `failed`: в самой Lyra он там тоже не действует.
- `seek` дальше конца трека приравнивается к концу, меньше нуля — к началу.
- Поля `wave` сохраняются, как в Lyra: нет поля — остаётся прежнее значение, `null` или `""` — сброс.
- `playFrom` ставит в очередь треки того же раздела, как щелчок в Lyra. Элемент, который не трек, — `bad_request`.
- При выключенном звуке `volume` равен 0, `muted` равен true.
- Ключ обложки есть всегда: если картинки нет, Lyra рисует свою. `size` приводится к 64…512.
- Строка не JSON после приветствия получает `bad_request` без `id`.
- Перед `show` мод на Windows вызывает `AllowSetForegroundWindow(pid)` с pid из `remote.port`, иначе окно Lyra может подняться без фокуса. Не вышло — `show` отправляется всё равно.
- `state.wave` — текущие настройки волны: `{"activity":…,"mood":…,"character":…,"language":…}`, имена как в Lyra, `null` — не выбрано, у `character` это `"DEFAULT"`. Есть и тогда, когда волна не играет.
- `state.canShuffle` — действует ли сейчас перемешивание. Нет поля — мод судит по `source.kind`.
- `queue.total` — длина полной очереди.
- `to` в `queue.move` — место трека после перемещения.
- `subtitle` может начинаться с вида («Плейлист · 32 трека»): мод не добавляет его второй раз.
