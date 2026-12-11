package com.volna.music.ui.screens.login

import androidx.lifecycle.ViewModel
import com.volna.music.data.auth.AuthRepositoryImpl
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

@HiltViewModel
class LoginViewModel @Inject constructor(private val auth: AuthRepositoryImpl) : ViewModel() {
    suspend fun complete(cookies: String, visitorData: String?, dataSyncId: String?): Result<Unit> =
        runCatching { auth.completeLogin(cookies, visitorData, dataSyncId) }
}
