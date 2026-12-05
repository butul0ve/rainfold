package com.rainfold.app

import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.rainfold.app.localization.LanguageSettings
import com.rainfold.app.player.PlaybackService

/** Launches only from this package or a platform launcher shortcut. */
@UnstableApi
class QuickPlaybackActivity : ComponentActivity() {
    private val main = Handler(Looper.getMainLooper())
    private var connection: ListenableFuture<MediaController>? = null
    private var finished = false
    private val timeout = Runnable { openPlayer(showError = true) }

    override fun onPostResume() {
        super.onPostResume()
        if (connection != null || finished) return
        val operation = when (intent.action) {
            "com.rainfold.app.PLAY_LAST" -> PlaybackService.PLAY_LAST
            "com.rainfold.app.PLAY_30_MINUTES" -> PlaybackService.PLAY_30_MINUTES
            else -> null
        }
        if (operation == null) {
            openPlayer(showError = false)
            return
        }
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val future = MediaController.Builder(this, token).buildAsync().also { connection = it }
        main.postDelayed(timeout, 5_000)
        future.addListener({
            if (!finished && !isDestroyed) {
                if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                    openPlayer(showError = true)
                    return@addListener
                }
                val result = runCatching {
                    future.get().sendCustomCommand(
                        SessionCommand(PlaybackService.QUICK_PLAY, Bundle.EMPTY),
                        Bundle().apply { putString("operation", operation) },
                    )
                }.getOrNull()
                if (result == null) {
                    openPlayer(showError = true)
                } else {
                    result.addListener({
                        val ok = runCatching { result.get().resultCode == SessionResult.RESULT_SUCCESS }.getOrDefault(false)
                        openPlayer(showError = !ok)
                    }, { runnable -> main.post(runnable) })
                }
            }
        }, { runnable -> main.post(runnable) })
    }

    private fun openPlayer(showError: Boolean) {
        if (finished || isDestroyed) return
        finished = true
        main.removeCallbacks(timeout)
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            if (showError) Toast.makeText(this, LanguageSettings(this).localizedContext()
                .getString(R.string.shortcut_play_failed), Toast.LENGTH_SHORT).show()
            startActivity(Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
        finish()
    }

    override fun onDestroy() {
        main.removeCallbacks(timeout)
        connection?.let { MediaController.releaseFuture(it) }
        super.onDestroy()
    }
}