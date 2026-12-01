package com.spektra.latent

import android.content.Intent
import android.graphics.drawable.ColorDrawable
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import com.spektra.latent.integration.FilinService
import com.spektra.latent.ui.Ink
import com.spektra.latent.ui.Root
import com.spektra.latent.ui.adoptSavedTheme

/**
 * The shell's one activity. It sets the window up and gives the screen to the
 * root; every page it can show belongs to a plugin.
 */
class MainActivity : ComponentActivity() {
    /** Pictures another app handed over, waiting for the library to take them. */
    private val incoming = mutableStateOf<List<Uri>>(emptyList())
    private val app get() = application as LatentApp

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        // the theme the person chose stands from the first frame: no dark flash before a light screen
        adoptSavedTheme(this)
        window.setBackgroundDrawable(ColorDrawable(if (Ink.light) 0xFFEDE7DA.toInt() else 0xFF08080A.toInt()))
        if (savedInstanceState == null) take(intent)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) { app.resumePrints() }
        }
        setContent {
            Root(app = app, incoming = incoming.value, onIncomingTaken = { incoming.value = emptyList() })
        }
    }

    override fun onStart() {
        super.onStart()
        app.activityVisible(true)
    }

    override fun onStop() {
        app.activityVisible(false)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        com.spektra.latent.i18n.Languages.refresh()
        app.checkForUpdate()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        com.spektra.latent.i18n.Languages.refresh()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        take(intent)
    }

    private fun take(intent: Intent?) {
        intent ?: return
        if (intent.getBooleanExtra(FilinService.OPEN_CHAT, false)) {
            intent.removeExtra(FilinService.OPEN_CHAT)
            app.openFilinChat()
        }
        val uris = when (intent.action) {
            Intent.ACTION_VIEW -> listOfNotNull(intent.data)
            Intent.ACTION_SEND -> listOfNotNull(stream(intent))
            Intent.ACTION_SEND_MULTIPLE -> streams(intent)
            else -> emptyList()
        }
        if (uris.isNotEmpty()) incoming.value = uris
    }

    @Suppress("DEPRECATION")
    private fun stream(intent: Intent): Uri? =
        if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        else intent.getParcelableExtra(Intent.EXTRA_STREAM)

    @Suppress("DEPRECATION")
    private fun streams(intent: Intent): List<Uri> =
        (if (Build.VERSION.SDK_INT >= 33) intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
        else intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)) ?: emptyList()
}
