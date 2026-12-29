@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.volna.music.desktop

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Density
import com.volna.music.desktop.di.AppContainer
import com.volna.music.domain.AuthRepository
import com.volna.music.domain.AuthState
import com.volna.music.domain.MusicRepository
import com.volna.music.domain.ThemeMode
import com.volna.music.domain.model.Account
import com.volna.music.domain.model.ArtistRef
import com.volna.music.domain.model.Lyrics
import com.volna.music.domain.model.Track
import com.volna.music.ui.screens.player.LyricsUi
import com.volna.music.ui.screens.player.LyricsView
import com.volna.music.ui.theme.VolnaTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.swing.SwingUtilities

/** Построчный текст в сборке Windows: LrcLib есть в реестре, строки видны, следуют за позицией и не мешают колесу мыши. */
class SyncedLyricsTest {
    private val track = Track("vid", "Song", listOf(ArtistRef(null, "Artist")), durationMs = 200_000)
    private val lrc = (0 until 60).joinToString("\\n") { "[%02d:%02d.00] line %d".format((10 + it * 3) / 60, (10 + it * 3) % 60, it) }

    private val fakeHttp = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
        val req = chain.request()
        val body = if (req.url.host == "lrclib.net") {
            """[{"trackName":"Song","artistName":"Artist","duration":200.0,"syncedLyrics":"$lrc"}]"""
        } else "{}"
        Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body(body.toResponseBody("application/json".toMediaType())).build()
    }).build()

    private object Guest : AuthRepository {
        override val state: StateFlow<AuthState> = MutableStateFlow(AuthState.Guest)
        override val sessionExpired: StateFlow<Boolean> = MutableStateFlow(false)
        override suspend fun completeLogin(cookies: String) {}
        override suspend fun logout() {}
        override suspend fun availableAccounts(): List<Account> = emptyList()
        override suspend fun selectAccount(account: Account) {}
        override suspend fun authHeaders(origin: String): Map<String, String> = emptyMap()
        override suspend fun visitorData() = "test"
    }

    /** Текст из настоящего репозитория приложения; сеть подменена. */
    private fun fromContainer(): Lyrics {
        System.setProperty("lyra.audio", "null")
        val container = AppContainer()
        try {
            container.registry.bind<OkHttpClient> { fakeHttp }
            container.registry.bind<AuthRepository> { Guest }
            return runBlocking { container.registry.get<MusicRepository>().lyrics(track).last()!! }
        } finally {
            container.close()
        }
    }

    @Test(timeout = 120_000) fun syncedLinesReachScreenAndYieldToMouseWheel() {
        val lyrics = fromContainer()
        assertEquals("LRCLIB", lyrics.source)
        assertEquals(60, lyrics.synced!!.size)

        val context = Context(AppPaths.filesDir)
        var position by mutableLongStateOf(100_000L) // строка 30
        val seeks = mutableListOf<Long>()
        var scene: ImageComposeScene? = null
        var frame = 0L
        fun ui(block: () -> Unit) = SwingUtilities.invokeAndWait(block)
        fun frames(n: Int = 40) = repeat(n) {
            ui { frame += 50_000_000L; scene!!.render(frame) }
            Thread.sleep(10)
        }
        // нажатие чуть ниже верхней трети: там стоит текущая строка
        val point = Offset(200f, 370f)
        fun tappedLineMs(): Long {
            ui {
                scene!!.sendPointerEvent(PointerEventType.Move, point)
                scene!!.sendPointerEvent(PointerEventType.Press, point)
                scene!!.sendPointerEvent(PointerEventType.Release, point)
            }
            frames(5)
            return seeks.last()
        }
        fun wheel() {
            ui { scene!!.sendPointerEvent(PointerEventType.Scroll, point, scrollDelta = Offset(0f, 3f)) }
            frames(20)
        }
        try {
            ui {
                scene = ImageComposeScene(600, 900, Density(1f)) {
                    CompositionLocalProvider(LocalContext provides context) {
                        VolnaTheme(ThemeMode.BLACK) { LyricsView(LyricsUi.Ready(lyrics, "vid"), position) { seeks += it } }
                    }
                }
            }
            frames()
            assertEquals("текущая строка на виду", 100_000L, tappedLineMs())

            wheel()
            position = 10_000 // пошла первая строка, но пользователь только что крутил колесо
            frames(20)
            val held = tappedLineMs()
            assertTrue("список не вырывают из рук: $held", held > 70_000)

            // нажатие вернуло слежение; снова крутим и ждём паузу: список сам возвращается к текущей строке
            position = 100_000
            frames()
            wheel()
            position = 130_000 // строка 40
            Thread.sleep(4_500)
            frames()
            assertEquals(130_000L, tappedLineMs())
        } finally {
            ui { scene?.close() }
        }
    }
}
