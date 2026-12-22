// ДЕСКТОПНАЯ ЗАМЕНА app/.../ui/components/NotificationPermission.kt: на Windows разрешение на уведомления не запрашивается.
package com.volna.music.ui.components

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember

@Composable
fun rememberNotificationsEnabled(): State<Boolean> = remember { mutableStateOf(true) }

fun openNotificationSettings(context: Context) {}

@Composable
fun NotificationPermissionPrompt(ready: Boolean) {}
