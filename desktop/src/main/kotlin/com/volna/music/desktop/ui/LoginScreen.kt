package com.volna.music.desktop.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.volna.music.domain.AuthRepository
import com.volna.music.desktop.log.AppLog
import com.volna.music.desktop.platform.LoginResult
import com.volna.music.desktop.platform.LoginStatus
import com.volna.music.desktop.platform.parsePastedCookies
import com.volna.music.domain.AuthState
import com.volna.music.ui.navigation.UiCoordinator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private sealed interface Phase {
    data object Idle : Phase
    data class Running(val status: LoginStatus) : Phase
    data class Error(val message: String) : Phase
}

/**
 * Вход в Google. Основной путь — отдельное окно Microsoft Edge с профилем Lyra (ваш обычный профиль браузера не читается):
 * пользователь входит как обычно и закрывает окно, Lyra получает cookie сервиса YouTube Music и сохраняет этот профиль,
 * чтобы вход держался ([com.volna.music.desktop.data.SessionKeeper]). Запасной путь — вставить cookie вручную.
 */
@Composable
fun LoginScreen(onDone: () -> Unit, modifier: Modifier = Modifier) {
    val container = LocalDesktopContainer.current
    val auth = container.registry.get<AuthRepository>()
    val coordinator = container.registry.get<UiCoordinator>()
    val authState by auth.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var phase by remember { mutableStateOf<Phase>(Phase.Idle) }
    var job by remember { mutableStateOf<Job?>(null) }
    var manual by remember { mutableStateOf(false) }
    var pasted by remember { mutableStateOf("") }
    var pasteError by remember { mutableStateOf<String?>(null) }

    val keeper = container.sessionKeeper

    suspend fun finish(cookie: String, fromBrowser: Boolean = false) {
        // с этого шага вход уже не отменяется
        phase = Phase.Running(LoginStatus.ReadingSession)
        try {
            // профиль этого входа сохраняется; при входе другим способом прежний профиль больше не нужен
            keeper.acceptLogin(fromBrowser) { auth.completeLogin(cookie) }
            coordinator.message("Вы вошли в аккаунт")
            onDone()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLog.w("Login", "Вход не завершён: ${e.javaClass.simpleName}")
            phase = Phase.Error("Не удалось завершить вход: ${e.message ?: "неизвестная ошибка"}")
        }
    }

    Box(modifier.fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 640.dp).padding(32.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("Вход в аккаунт Google", style = MaterialTheme.typography.headlineMedium)
            if (authState is AuthState.LoggedIn) {
                Text("Вы уже вошли как ${(authState as AuthState.LoggedIn).account.name}.", style = MaterialTheme.typography.bodyLarge)
            }
            Text(
                "Откроется отдельное окно Microsoft Edge с профилем «Lyra». Войдите в свой аккаунт Google так же, как на сайте. " +
                    "Когда вход будет выполнен, закройте это окно: Lyra получит доступ к вашей музыке на YouTube Music.",
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                "Ваш обычный профиль браузера не используется и не читается. Пароль Lyra не видит. Чтобы вход держался, Lyra хранит " +
                    "на этом компьютере отдельный профиль браузера с вашим входом и время от времени открывает его без окна. «Выйти» в настройках его удаляет.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            when (val p = phase) {
                is Phase.Running -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                    Text(
                        when (p.status) {
                            LoginStatus.OpeningBrowser -> "Открываю Microsoft Edge…"
                            LoginStatus.WaitingForUser -> "Войдите в аккаунт в открывшемся окне Edge и закройте это окно."
                            LoginStatus.ReadingSession -> "Завершаю вход…"
                        },
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
                is Phase.Error -> Text(p.message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                Phase.Idle -> {}
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (phase is Phase.Running) {
                    if ((phase as Phase.Running).status != LoginStatus.ReadingSession) {
                        OutlinedButton(onClick = { job?.cancel(); phase = Phase.Idle }) { Text("Отмена") }
                    }
                } else {
                    Button(onClick = {
                        phase = Phase.Running(LoginStatus.OpeningBrowser)
                        job = scope.launch {
                            keeper.beginLogin()
                            try {
                            // ожидание окна Edge идёт вне потока интерфейса: окно не зависает, отмена и уход с экрана не ждут
                            val r = try {
                                kotlinx.coroutines.withContext(Dispatchers.IO) { (com.volna.music.desktop.debug.DebugLogin.override ?: container.googleLogin).login { s -> phase = Phase.Running(s) } }
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                // в журнал только класс: в тексте исключения могут оказаться пути и данные сессии
                                AppLog.w("Login", "Вход через браузер не удался: ${e.javaClass.simpleName}")
                                phase = Phase.Error("Не удалось выполнить вход через браузер. Попробуйте ещё раз или вставьте cookie вручную.")
                                manual = true
                                return@launch
                            }
                            when (r) {
                                is LoginResult.Success -> finish(r.cookieHeader, fromBrowser = true)
                                LoginResult.Cancelled -> phase = Phase.Error("Окно входа закрыто, но вход не выполнен. Нажмите «Войти через браузер», чтобы попробовать снова.")
                                is LoginResult.Failed -> { AppLog.w("Login", "Вход через браузер: ${r.reason}"); phase = Phase.Error(r.userMessage); manual = true }
                            }
                            } finally {
                                // непринятый вход не оставляет профиля на диске
                                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { keeper.discardPending() }
                                keeper.endLogin()
                            }
                        }
                    }) { Text("Войти через браузер") }
                    OutlinedButton(onClick = onDone) { Text(if (authState is AuthState.LoggedIn) "Закрыть" else "Продолжить без входа") }
                }
            }
            TextButton(onClick = { manual = !manual }) { Text(if (manual) "Скрыть ручной вход" else "Не получается? Войти вручную") }
            if (manual) {
                Text(
                    "1. Откройте music.youtube.com в любом браузере и войдите в аккаунт.\n" +
                        "2. Нажмите F12, вкладка «Сеть» (Network), обновите страницу и выберите любой запрос к music.youtube.com.\n" +
                        "3. В «Заголовках запроса» найдите строку Cookie, скопируйте её значение целиком и вставьте сюда.\n" +
                        "Вход по вставленным cookie сам не обновляется и со временем перестанет действовать.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                OutlinedTextField(
                    value = pasted, onValueChange = { pasted = it; pasteError = null }, modifier = Modifier.fillMaxWidth().height(120.dp),
                    label = { Text("Значение Cookie") }, isError = pasteError != null,
                    supportingText = { pasteError?.let { Text(it) } },
                )
                Button(onClick = {
                    val cookie = parsePastedCookies(pasted)
                    if (cookie == null) pasteError = "В этой строке нет нужных cookie (SAPISID). Проверьте, что вы вошли в аккаунт и скопировали строку Cookie целиком."
                    else scope.launch { finish(cookie) }
                }, enabled = pasted.isNotBlank()) { Text("Войти по cookie") }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}
