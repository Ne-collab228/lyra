package com.volna.music

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import com.volna.music.ui.navigation.AppRoot
import com.volna.music.ui.navigation.LinkHandler
import com.volna.music.ui.navigation.RootViewModel
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject lateinit var links: LinkHandler
    private val root: RootViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { AppRoot() }
        // При пересоздании (поворот) ссылку повторно не открываем.
        if (savedInstanceState == null) handleLink(intent, coldStart = true)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleLink(intent)
    }

    private fun handleLink(intent: Intent?, coldStart: Boolean = false) {
        // «Поделиться» любым текстом: если ссылки YouTube нет — короткий тост и тихо закрываемся (без экрана ошибки)
        if (intent?.action == Intent.ACTION_SEND && links.extractText(intent)?.let { LinkHandler.findLink(it) } == null) {
            Toast.makeText(this, "Ссылка YouTube не найдена", Toast.LENGTH_SHORT).show()
            setIntent(Intent(Intent.ACTION_MAIN))
            if (coldStart) finish()
            return
        }
        // Знакомство откладываем только при холодном запуске: уже показанное не должно пропадать из-под пальцев.
        if (intent?.getBooleanExtra(EXTRA_FROM_NOTIFICATION, false) == true) {
            if (coldStart) root.tourDeferred = true
            intent.removeExtra(EXTRA_FROM_NOTIFICATION)
        }
        if (links.handle(intent)) {
            if (coldStart) root.tourDeferred = true
            setIntent(Intent(Intent.ACTION_MAIN))
        }
    }

    companion object {
        /** Приложение открыто нажатием на уведомление. */
        const val EXTRA_FROM_NOTIFICATION = "com.volna.music.FROM_NOTIFICATION"
    }
}
