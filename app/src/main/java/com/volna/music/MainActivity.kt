package com.volna.music

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.volna.music.ui.navigation.AppRoot
import com.volna.music.ui.navigation.LinkHandler
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject lateinit var links: LinkHandler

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
        if (links.handle(intent)) setIntent(Intent(Intent.ACTION_MAIN))
    }
}
