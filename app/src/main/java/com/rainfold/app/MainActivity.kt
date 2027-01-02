package com.rainfold.app

import android.content.Context
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.os.LocaleListCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.rainfold.app.localization.AppLanguage
import com.rainfold.app.localization.LanguageSettings
import com.rainfold.app.ui.PlaybackViewModel
import com.rainfold.app.ui.RainfoldScreen
import com.rainfold.app.ui.SceneActions

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class MainActivity : AppCompatActivity() {
    override fun attachBaseContext(newBase: Context) {
        LanguageSettings(newBase).migrateToPlatformLocales()
        // Android 13+ persists app locales itself. Restore our choice on older releases
        // before AppCompat wraps the Activity context, including after process death.
        if (Build.VERSION.SDK_INT < 33) {
            LanguageSettings(newBase).selected?.let {
                AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(it.tag))
            }
        }
        super.attachBaseContext(newBase)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val languageSettings = LanguageSettings(this)
        setContent {
            var languageRequired by remember { mutableStateOf(languageSettings.selectionRequired) }
            var currentLanguage by remember {
                mutableStateOf(
                    AppLanguage.fromTag(resources.configuration.locales[0].toLanguageTag())
                        ?: AppLanguage.ENGLISH
                )
            }
            val viewModel: PlaybackViewModel = viewModel()
            val lifecycleOwner = LocalLifecycleOwner.current
            DisposableEffect(lifecycleOwner, viewModel) {
                val observer = LifecycleEventObserver { _, event ->
                    when (event) {
                        Lifecycle.Event.ON_RESUME -> viewModel.setUpdateScreenActive(true)
                        Lifecycle.Event.ON_PAUSE -> viewModel.setUpdateScreenActive(false)
                        else -> Unit
                    }
                }
                viewModel.setUpdateScreenActive(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
                lifecycleOwner.lifecycle.addObserver(observer)
                onDispose {
                    lifecycleOwner.lifecycle.removeObserver(observer)
                    viewModel.setUpdateScreenActive(false)
                }
            }
            val state by viewModel.state.collectAsStateWithLifecycle()
            val updateStatus by viewModel.updateStatus.collectAsStateWithLifecycle()
            val sceneActions = SceneActions(
                select = viewModel::selectScene,
                save = viewModel::saveScene,
                rename = viewModel::renameScene,
                copy = viewModel::copyScene,
                delete = viewModel::deleteScene,
                favorite = viewModel::favoriteScene
            )
            RainfoldScreen(
                state,
                onSelect = viewModel::selectNoise,
                onPlaybackToggle = viewModel::togglePlayback,
                onVolumeChange = viewModel::setVolume,
                onStop = viewModel::stop,
                onConfigure = viewModel::configure,
                onRainVolumeChange = viewModel::setRainVolume,
                onNoiseMute = viewModel::toggleNoiseMute,
                onRainMute = viewModel::toggleRainMute,
                onAddRain = viewModel::addRain,
                onRemoveRain = viewModel::removeRain,
                sceneActions = sceneActions,
                onAmoledToggle = viewModel::toggleAmoled,
                currentLanguage = currentLanguage,
                languageSelectionRequired = languageRequired,
                onLanguageSelected = { language ->
                    languageSettings.select(language)
                    currentLanguage = language
                    languageRequired = false
                    AppCompatDelegate.setApplicationLocales(
                        LocaleListCompat.forLanguageTags(
                            language.tag
                        )
                    )
                },
                onModeSelected = viewModel::selectMode,
                onReminderChanged = viewModel::configureReminder,
                onSeek = viewModel::seekSession,
                updateStatus = updateStatus,
                onCheckUpdates = viewModel::checkForUpdates,
                onDismissUpdates = viewModel::dismissUpdates,
                onStoreUnavailable = viewModel::markStoreUnavailable,
                onAvailableUpdateShown = viewModel::onAvailableUpdateShown,
            )
        }
    }
}