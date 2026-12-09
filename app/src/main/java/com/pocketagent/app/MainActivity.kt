package com.pocketagent.app

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.runtime.getValue
import androidx.core.os.LocaleListCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pocketagent.app.ui.AppRoot
import com.pocketagent.app.ui.theme.PocketTheme

class MainActivity : AppCompatActivity() {
    private val openChat = mutableStateOf<Long?>(null)
    private val notifPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    /** App lock: true while the biometric / device-credential prompt has not been passed. */
    private val locked = mutableStateOf(false)
    private var promptShowing = false

    override fun onStop() {
        super.onStop()
        if (PocketAgentApp.instance.settings.state.value.appLock && !isChangingConfigurations) locked.value = true
    }

    override fun onResume() {
        super.onResume()
        if (locked.value) unlock()
    }

    private fun unlock() {
        if (promptShowing) return
        val bm = androidx.biometric.BiometricManager.from(this)
        val auth = androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK or androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
        if (bm.canAuthenticate(auth) != androidx.biometric.BiometricManager.BIOMETRIC_SUCCESS) { locked.value = false; return }
        promptShowing = true
        val prompt = androidx.biometric.BiometricPrompt(this, androidx.core.content.ContextCompat.getMainExecutor(this), object : androidx.biometric.BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: androidx.biometric.BiometricPrompt.AuthenticationResult) { promptShowing = false; locked.value = false }
            override fun onAuthenticationError(code: Int, msg: CharSequence) { promptShowing = false }
        })
        prompt.authenticate(androidx.biometric.BiometricPrompt.PromptInfo.Builder()
            .setTitle(getString(R.string.app_name)).setSubtitle(getString(R.string.unlock_subtitle))
            .setAllowedAuthenticators(auth).build())
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getLongExtra("chatId", -1L).takeIf { it > 0 }?.let { openChat.value = it }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val app = PocketAgentApp.instance
        if (!app.settings.firstRunDone) {
            app.settings.firstRunDone = true
            applyLanguage(app.settings.state.value.language)
        }
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        intent?.getLongExtra("chatId", -1L)?.takeIf { it > 0 }?.let { openChat.value = it }
        if (app.settings.state.value.appLock && savedInstanceState == null) locked.value = true
        app.exec.autoProbe()
        if (Build.VERSION.SDK_INT >= 33 && !app.settings.notifAsked) {
            app.settings.notifAsked = true
            notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        setContent {
            val s by app.settings.state.collectAsStateWithLifecycle()
            val oc by openChat
            val isLocked by locked
            PocketTheme(s.theme, s.accent, s.fontScale) {
                AppRoot(oc) { openChat.value = null }
                if (isLocked) com.pocketagent.app.ui.screens.LockScreen { unlock() }
            }
        }
    }

    companion object {
        fun applyLanguage(lang: String) {
            val tags = when (lang) { "fa" -> "fa"; "en" -> "en"; else -> "" }
            AppCompatDelegate.setApplicationLocales(if (tags.isEmpty()) LocaleListCompat.getEmptyLocaleList() else LocaleListCompat.forLanguageTags(tags))
        }
    }
}
