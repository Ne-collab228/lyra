package com.volna.music.data.stream

/**
 * Точка расширения для PO Token (BotGuard). Сейчас реализации нет ([NoPoTokenProvider]).
 *
 * Как подключить: скрытый WebView на https://www.youtube.com, загрузка challenge `jnn/v1/Create`
 * (requestKey `O43z0dpjhgX20SCx4KAo`), исполнение интерпретатора, `GenerateIT`, минт токена для идентификатора
 * (visitorData/dataSyncId для GVS-токена, videoId для player-токена). Токен подставляется:
 *  - player-токен — в `serviceIntegrityDimensions.poToken` тела /player;
 *  - GVS-токен — параметром `&pot=` в googlevideo URL (применяется в [StreamResolverImpl]).
 * Не реализовано: проверить результат можно только на устройстве (из контейнера IP датацентра, см. docs/research/youtube.md §3.3).
 */
interface PoTokenProvider {
    suspend fun playerToken(videoId: String, visitorData: String): String?
    suspend fun gvsToken(videoId: String, visitorData: String): String?
}

object NoPoTokenProvider : PoTokenProvider {
    override suspend fun playerToken(videoId: String, visitorData: String): String? = null
    override suspend fun gvsToken(videoId: String, visitorData: String): String? = null
}
