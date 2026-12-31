package com.volna.music

import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.volna.music.domain.AuthRepository
import com.volna.music.domain.DownloadRepository
import com.volna.music.domain.MusicRepository
import com.volna.music.domain.PlayerController
import com.volna.music.domain.SettingsRepository
import com.volna.music.domain.WaveEngine
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import javax.inject.Inject

/**
 * Запуск приложения с настоящим графом Hilt (подменена только сеть: везде 503).
 * Ловит ошибки DI и рантайма, которых не видно в unit-тестах отдельных модулей.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = HiltTestApplication::class, sdk = [35], qualifiers = "w393dp-h852dp-xxhdpi")
class StartupHiltTest {
    @get:Rule(order = 0) val hilt = HiltAndroidRule(this)
    @get:Rule(order = 1) val compose = createEmptyComposeRule()

    @Inject lateinit var settings: SettingsRepository
    @Inject lateinit var music: MusicRepository
    @Inject lateinit var auth: AuthRepository
    @Inject lateinit var player: PlayerController
    @Inject lateinit var wave: WaveEngine
    @Inject lateinit var downloads: DownloadRepository
    @Inject lateinit var session: AppSession

    private var scenario: ActivityScenario<MainActivity>? = null

    @Before fun setUp() {
        hilt.inject()
        session.start() // то же, что делает VolnaApp.onCreate
    }

    @After fun tearDown() { scenario?.close(); controller?.close() }

    private fun finishOnboarding() = runBlocking { settings.update { it.copy(onboardingDone = true, tourDone = true, newYearAsked = true, genreConsent = com.volna.music.domain.GenreConsent.NO) } }

    /** Как у обновившегося с версии без знакомства: артисты выбраны, знакомства не было. */
    private fun updatedUser() = runBlocking { settings.update { it.copy(onboardingDone = true, genreConsent = com.volna.music.domain.GenreConsent.NO) } }

    private fun exists(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private fun launch(intent: Intent? = null): ActivityScenario<MainActivity> {
        val i = intent ?: Intent(ApplicationProvider.getApplicationContext(), MainActivity::class.java)
        return ActivityScenario.launch<MainActivity>(i).also { scenario = it }
    }

    /** Запуск с Intent-ссылкой: Robolectric.buildActivity (ActivityScenario зависает на ACTION_VIEW/SEND). */
    private fun launchWithIntent(intent: Intent) {
        controller = org.robolectric.Robolectric.buildActivity(MainActivity::class.java, intent).setup()
    }

    private var controller: org.robolectric.android.controller.ActivityController<MainActivity>? = null

    private fun waitForText(text: String, timeoutMs: Long = 30_000) =
        compose.waitUntil(timeoutMs) { compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }

    @Test fun graphResolvesAllSingletons() {
        assertNotNull(settings); assertNotNull(music); assertNotNull(auth); assertNotNull(player)
        assertNotNull(wave); assertNotNull(downloads)
    }

    @Test fun firstLaunchShowsTourThenOnboarding() {
        launch()
        waitForText("Бесконечный поток")
        assertTrue(!exists("Кого вы любите слушать?"))
        compose.onNodeWithText("Пропустить").performClick()
        waitForText("Кого вы любите слушать?")
        assertTrue(settings.settings.value.tourDone)
        // Онбординг не пропускает в приложение: вкладок нет.
        assertTrue(compose.onAllNodesWithText("Для вас").fetchSemanticsNodes().isEmpty())
    }

    @Test fun interruptedTourIsShownAgain() {
        launch()
        waitForText("Бесконечный поток")
        compose.onNodeWithText("Далее").performClick()
        waitForText("Поиск и коллекция")
        scenario!!.close()
        launch()
        waitForText("Бесконечный поток")
        assertTrue(!settings.settings.value.tourDone)
    }

    @Test fun updatedUserSeesTourOnceWithoutArtistChoice() {
        updatedUser()
        launch()
        waitForText("Бесконечный поток")
        repeat(4) {
            compose.onNodeWithText("Далее").performClick()
            compose.waitForIdle()
        }
        compose.onNodeWithText("Начать").performClick()
        // сначала обращение к интерфейсу: только оно даёт главному потоку записать настройку
        compose.waitUntil(30_000) { !exists("Начать") && settings.settings.value.tourDone }
        waitForText("Тренды")
        assertTrue(!exists("Кого вы любите слушать?"))
        assertTrue(settings.settings.value.onboardingDone)
    }

    @Test fun linkIsNotCoveredByTourForUpdatedUser() {
        updatedUser()
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://youtu.be/dQw4w9WgXcQ"), ApplicationProvider.getApplicationContext(), MainActivity::class.java)
        launchWithIntent(intent)
        waitForText("Не удалось открыть ссылку")
        assertTrue(!exists("Пропустить"))
        assertTrue(!settings.settings.value.tourDone)
    }

    @Test fun notificationLaunchIsNotCoveredByTour() {
        updatedUser()
        launch(
            Intent(ApplicationProvider.getApplicationContext(), MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_FROM_NOTIFICATION, true),
        )
        waitForText("Тренды")
        assertTrue(!exists("Пропустить"))
    }

    @Test fun notificationTapDoesNotRemoveTheTourBeingRead() {
        updatedUser()
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        launchWithIntent(Intent(context, MainActivity::class.java))
        waitForText("Бесконечный поток")
        controller!!.newIntent(Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_FROM_NOTIFICATION, true))
        compose.waitForIdle()
        waitForText("Бесконечный поток")
        assertTrue(exists("Пропустить"))
    }

    @Test fun tourOpensFromSettingsAndBackClosesIt() {
        finishOnboarding()
        launch()
        waitForText("Тренды")
        compose.onNodeWithContentDescription("Настройки").performClick()
        waitForText("Качество по Wi-Fi")
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Как пользоваться Lyra"))
        // строка может оказаться под нижней навигацией: нажимаем по смыслу, а не касанием в её середину
        compose.onNodeWithText("Как пользоваться Lyra").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        waitForText("Бесконечный поток")
        compose.onNodeWithText("Далее").performClick()
        waitForText("Поиск и коллекция")
        back() // на страницу назад
        waitForText("Бесконечный поток")
        back() // с первой — закрыть
        compose.waitUntil(30_000) { !exists("Пропустить") }
        waitForText("Как пользоваться Lyra")
        assertTrue(!exists("Кого вы любите слушать?"))
    }

    private fun back() = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().runOnMainSync {
        scenario!!.onActivity { it.onBackPressedDispatcher.onBackPressed() }
    }

    @Test fun homeOpensAndTabsNavigate() {
        finishOnboarding()
        launch()
        waitForText("Тренды") // чипы главной
        compose.onNodeWithContentDescription("Поиск").performClick()
        waitForText("Треки, артисты, ссылка YouTube")
        compose.onNodeWithContentDescription("Коллекция").performClick()
        waitForText("Плейлисты")
        compose.onNodeWithContentDescription("Главная").performClick()
        waitForText("Тренды")
    }

    @Test fun settingsOpenDiagnosticsAndGoBack() {
        finishOnboarding()
        launch()
        waitForText("Тренды")
        compose.onNodeWithContentDescription("Настройки").performClick()
        waitForText("Качество по Wi-Fi")
        // ниже нужной строки: иначе она может оказаться под нижним меню
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Экспорт статистики"))
        compose.onAllNodesWithText("Проверка воспроизведения")[0].performClick()
        waitForText("Скопировать отчёт")
        back()
        waitForText("Проверка воспроизведения") // вернулись на настройки (позиция прокрутки сохранена)
    }

    @Test fun youtubeLinkIntentDoesNotCrashAndReportsNetworkError() {
        finishOnboarding()
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://youtu.be/dQw4w9WgXcQ"), ApplicationProvider.getApplicationContext(), MainActivity::class.java)
        launchWithIntent(intent)
        waitForText("Не удалось открыть ссылку")
        assertTrue(TestAppModule.requests.any { it.contains("music/") || it.contains("youtubei") || it.contains("next") })
    }

    @Test fun sharedTextIntentWithLinkIsHandled() {
        finishOnboarding()
        val intent = Intent(Intent.ACTION_SEND).setClass(ApplicationProvider.getApplicationContext(), MainActivity::class.java)
            .setType("text/plain").putExtra(Intent.EXTRA_TEXT, "Послушай: https://music.youtube.com/watch?v=dQw4w9WgXcQ&si=abc")
        launchWithIntent(intent)
        waitForText("Не удалось открыть ссылку")
    }
}
