package com.rainfold.app

import android.app.LocaleManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import android.view.KeyEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyChild
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click as viewClick
import androidx.test.espresso.matcher.RootMatchers.withDecorView
import androidx.test.espresso.matcher.ViewMatchers.hasDescendant
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.rainfold.app.localization.AppLanguage
import com.rainfold.app.localization.LanguageSettings
import com.rainfold.app.player.PlaybackService
import com.rainfold.app.reminders.BedtimeReminder
import com.rainfold.app.reminders.ReminderSettings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestName
import org.junit.runner.RunWith
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class NightWindowUiTest {
    @get:Rule val compose = createEmptyComposeRule()
    @get:Rule val testName = TestName()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val english = LocaleList.forLanguageTags(AppLanguage.ENGLISH.tag)
    private val strings = context.createConfigurationContext(Configuration().apply { setLocales(english) })
    private var scenario: ActivityScenario<MainActivity>? = null
    private val progressRange = SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)
    private val setProgress = SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress)
    private val selected = SemanticsMatcher.expectValue(SemanticsProperties.Selected, true)
    private val sceneListMatcher = SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex)
    private val progress = text(R.string.player_session_progress) and progressRange
    private val countdown = countdownBetween(0, 15 * 60)
    private val verifySleepAfterProcessRestart =
        InstrumentationRegistry.getArguments().getString("restoreSleepSettings") == "verify"

    @Before fun launchFromIdle() {
        // Run against a disposable install. Restore playback and reminder defaults before launch.
        if (!(verifySleepAfterProcessRestart && testName.methodName == "sleepSettingsRestoreInIdle")) {
            assertTrue(context.getSharedPreferences("playback", Context.MODE_PRIVATE).edit().clear().commit())
            BedtimeReminder(context).configure(ReminderSettings())
        }
        LanguageSettings(context).select(AppLanguage.ENGLISH)
        if (Build.VERSION.SDK_INT >= 33) {
            context.getSystemService(LocaleManager::class.java).applicationLocales = english
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        awaitEnabled(transport(R.string.play)).assertIsDisplayed()
    }

    @After fun closePlayer() {
        scenario?.close()
        context.stopService(Intent(context, PlaybackService::class.java))
        instrumentation.waitForIdleSync()
    }

    @Test fun switchScenesAndEditTheRainLayer() {
        openScenes()
        pressSystemBack()
        awaitAbsent(sheetHeading(R.string.scenes))
        node(text(R.string.player_tab)).assertIsSelected()

        chooseScene(R.string.scene_quiet_focus)
        node(text(R.string.ready)).performScrollTo().assertIsDisplayed()
        node(transport(R.string.stop_session)).assertIsNotEnabled()
        openMix()
        val rain = string(R.string.rain)
        val rainVolume = text(R.string.layer_volume, rain) and progressRange
        awaitEnabled(rainVolume).performScrollTo().assertIsDisplayed().performSemanticsAction(SemanticsActions.SetProgress) { it(0.55f) }
        assertProgress(rainVolume) { abs(it - 0.55f) < 0.01f }
        node(rainVolume).assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, string(R.string.percent_value, 55))
        )
        awaitEnabled(description(R.string.mute_layer, rain)).performScrollTo().performClick()
        await(description(R.string.unmute_layer, rain) and selected).performScrollTo().assertIsDisplayed()
        pressSystemBack()
        awaitAbsent(sheetHeading(R.string.player_mixer))
        await(text(R.string.scene_modified, string(R.string.scene_quiet_focus))).assertIsDisplayed()
        node(text(R.string.ready)).performScrollTo().assertIsDisplayed()

        chooseScene(R.string.scene_deep_sleep)
        openMix()
        awaitEnabled(button(R.string.add_sound)).performScrollTo().performClick()
        await(text(R.string.environment)).assertIsDisplayed()
        awaitEnabled(button(R.string.add_rain)).performScrollTo().assertIsDisplayed()
        pressSystemBack()
        await(sheetHeading(R.string.player_mixer)).assertIsDisplayed()
        node(text(R.string.environment)).assertDoesNotExist()
        awaitEnabled(button(R.string.add_sound)).performScrollTo().performClick()
        awaitEnabled(button(R.string.add_rain)).performScrollTo().performClick()
        awaitEnabled(button(R.string.remove_rain)).performScrollTo().assertIsDisplayed()
        pressSystemBack()
        await(text(R.string.scene_modified, string(R.string.scene_deep_sleep))).assertIsDisplayed()
        node(transport(R.string.play)).assertIsEnabled()
    }

    @Test fun saveEditedMixAsCustomSceneAndSelectItAgain() {
        val name = "Winter reading"
        chooseScene(R.string.scene_quiet_focus)
        openMix()
        val rainVolume = text(R.string.layer_volume, string(R.string.rain)) and progressRange
        assertProgress(rainVolume) { abs(it - 0.20f) < 0.01f }
        awaitEnabled(rainVolume).performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { it(0.55f) }
        assertProgress(rainVolume) { abs(it - 0.55f) < 0.01f }

        awaitEnabled(button(R.string.save_scene)).performScrollTo().performClick()
        await(sheetHeading(R.string.save_scene)).assertIsDisplayed()
        node(chip(R.string.purpose_focus)).performScrollTo().assertIsSelected()
        val sleep = chip(R.string.purpose_sleep)
        awaitEnabled(sleep).performScrollTo().performClick()
        await(sleep and selected).assertIsDisplayed()
        val nameField = node(hasSetTextAction())
        nameField.performTextReplacement(" ")
        node(button(R.string.save)).assertIsNotEnabled()
        nameField.performTextReplacement("  $name  ")
        awaitEnabled(button(R.string.save)).performClick()
        node(sheetHeading(R.string.save_scene)).assertDoesNotExist()
        await(hasText(name)).assertIsDisplayed()
        awaitIdle()

        chooseScene(R.string.scene_deep_sleep)
        openScenes()
        sceneList().performScrollToNode(hasText(name))
        val savedCard = sceneCard(name)
        node(text(R.string.purpose_sleep) and savedCard).performScrollTo().assertIsDisplayed()
        selectScene(name)
        awaitIdle()
        openMix()
        awaitEnabled(rainVolume).performScrollTo().assertIsDisplayed()
        assertProgress(rainVolume) { abs(it - 0.55f) < 0.01f }
    }

    @Test fun filterFavoritesAndRemoveTheLastFavorite() {
        openScenes()
        val title = string(R.string.scene_quiet_focus)
        val inSceneList = hasAnyAncestor(sceneListMatcher)
        val filter = chip(R.string.favorites) and inSceneList and
            !SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription)
        val addFavorite = description(R.string.favorite_scene, title) and inSceneList
        val removeFavorite = description(R.string.unfavorite_scene, title) and inSceneList
        val empty = text(R.string.no_favorites) and inSceneList

        showSceneTitle(string(R.string.scene_deep_sleep))
        sceneList().performScrollToNode(filter)
        awaitEnabled(filter).performScrollTo().assertIsNotSelected().performClick()
        await(empty).performScrollTo().assertIsDisplayed()
        assertSceneCount(0)
        node(filter).performScrollTo().assertIsSelected().performClick()

        showSceneTitle(title)
        awaitEnabled(addFavorite).performScrollTo().assertIsNotSelected().performClick()
        await(removeFavorite and selected).performScrollTo().assertIsDisplayed()
        sceneList().performScrollToNode(filter)
        awaitEnabled(filter).performScrollTo().performClick()
        node(filter).assertIsSelected()
        showSceneTitle(title)
        assertSceneCount(1)

        awaitEnabled(removeFavorite).performScrollTo().assertIsSelected().performClick()
        await(empty).performScrollTo().assertIsDisplayed()
        assertSceneCount(0)
        node(filter).performScrollTo().assertIsSelected().performClick()
        showSceneTitle(title)
        awaitEnabled(addFavorite).performScrollTo().assertIsDisplayed().assertIsNotSelected()
    }

    @Test fun sleepSettingsRestoreInIdle() {
        if (!verifySleepAfterProcessRestart) {
            openTimer()
            await(chip(R.string.custom_mode) and selected).performScrollTo().assertIsDisplayed()
            awaitEnabled(chip(R.string.purpose_sleep)).performScrollTo().performClick()
            await(chip(R.string.purpose_sleep) and selected)
            selectDuration(60, currentValue = string(R.string.minutes_value, 30))
            setFade(R.string.fade_in, from = 5, to = 10)
            setFade(R.string.fade_out, from = 30, to = 5)
            closeTimer()

            // The host can also run only this method with restoreSleepSettings=verify after a force-stop.
            checkNotNull(scenario).recreate()
        }
        awaitIdle()
        openTimer()
        await(chip(R.string.purpose_sleep) and selected).performScrollTo().assertIsDisplayed()
        awaitEnabled(timerValue(string(R.string.minutes_value, 60))).performScrollTo().assertIsDisplayed()
        assertFade(R.string.fade_in, 10)
        assertFade(R.string.fade_out, 5)
        node(chip(R.string.reminder_off)).performScrollTo().assertIsDisplayed().assertIsNotSelected()
        closeTimer()
        awaitIdle()
    }

    @Test fun timedPlaybackPausesSeeksAndResumes() {
        openTimer()
        selectDuration(15)
        closeTimer()
        node(progress).assertDoesNotExist()

        node(transport(R.string.play)).performClick()
        awaitEnabled(transport(R.string.pause))
        await(text(R.string.player_time_left)).performScrollTo().assertIsDisplayed()
        await(countdown).performScrollTo().assertIsDisplayed()
        await(progress and setProgress).performScrollTo().assertIsDisplayed()
        assertProgress(progress) { it > 0f }

        node(transport(R.string.pause)).performClick()
        awaitEnabled(transport(R.string.resume))
        await(text(R.string.paused)).performScrollTo().assertIsDisplayed()
        node(countdown).performScrollTo().assertIsDisplayed()
        node(progress and setProgress).performScrollTo().performTouchInput { click(Offset(width * 0.6f, center.y)) }
        assertProgress(progress) { it in 0.55f..0.65f }
        await(countdownBetween(5 * 60, 7 * 60)).performScrollTo().assertIsDisplayed()

        node(progress).performScrollTo().performTouchInput {
            swipe(Offset(width * 0.6f, center.y), Offset(width * 0.3f, center.y))
        }
        val seekPosition = assertProgress(progress) { it in 0.25f..0.35f }
        await(countdownBetween(9 * 60 + 30, 11 * 60 + 30)).performScrollTo().assertIsDisplayed()
        node(transport(R.string.resume)).performClick()
        await(text(R.string.player_time_left)).performScrollTo().assertIsDisplayed()
        assertProgress(progress) { it > seekPosition }

        node(progress and setProgress).performSemanticsAction(SemanticsActions.SetProgress) { it(1f) }
        awaitIdle()
        node(progress).assertDoesNotExist()
        node(countdown).assertDoesNotExist()
    }

    @Test fun infinitePlaybackHasNoTimerOrSeekControl() {
        openTimer()
        selectDuration(15)
        awaitEnabled(timerValue(string(R.string.minutes_value, 15))).performScrollTo().performClick()
        awaitEnabled(button(R.string.no_timer)).performClick()
        awaitEnabled(timerValue(string(R.string.no_timer)))
        closeTimer()

        node(transport(R.string.play)).performClick()
        awaitEnabled(transport(R.string.pause))
        await(text(R.string.playing)).performScrollTo().assertIsDisplayed()
        assertNoTimerOrSeek()
        node(transport(R.string.pause)).performClick()
        awaitEnabled(transport(R.string.resume))
        await(text(R.string.paused)).performScrollTo().assertIsDisplayed()
        assertNoTimerOrSeek()
        node(transport(R.string.resume)).performClick()
        awaitEnabled(transport(R.string.pause))
        assertNoTimerOrSeek()
        node(transport(R.string.stop_session)).performClick()
        awaitIdle()
    }

    @Test fun sleepDefaultsFixedTimeAndNightScreen() {
        openTimer()
        awaitEnabled(chip(R.string.purpose_sleep)).performScrollTo().performClick()
        await(chip(R.string.purpose_sleep) and selected)
        awaitEnabled(timerValue(string(R.string.minutes_value, 30)))
        assertFade(R.string.fade_in, 5)
        assertFade(R.string.fade_out, 30)
        node(chip(R.string.reminder_off)).performScrollTo().assertIsDisplayed().assertIsNotSelected()

        awaitEnabled(button(R.string.end_at)).performScrollTo().performClick()
        val confirmTime = withId(android.R.id.button1)
        onView(confirmTime).inRoot(withDecorView(hasDescendant(confirmTime))).perform(viewClick())
        val endTime = string(R.string.end_at_value, 7, 0)
        awaitEnabled(timerValue(endTime)).performScrollTo().assertIsDisplayed()

        selectDuration(15, currentValue = endTime)
        awaitEnabled(button(R.string.end_at)).performScrollTo().assertIsDisplayed()
        awaitEnabled(button(R.string.night_screen)).performScrollTo().performClick()
        await(button(R.string.close_night_screen)).assertIsDisplayed()
        node(text(R.string.remaining_time, 15, 0)).assertIsDisplayed()
        node(button(R.string.close_night_screen)).performClick()
        node(button(R.string.close_night_screen)).assertDoesNotExist()
        awaitEnabled(timerValue(string(R.string.minutes_value, 15))).performScrollTo().assertIsDisplayed()
        closeTimer()
    }

    @Test fun focusSettingsAndStoppingWithoutCompletion() {
        openTimer()
        awaitEnabled(chip(R.string.purpose_focus)).performScrollTo().performClick()
        await(chip(R.string.purpose_focus) and selected)
        awaitEnabled(timerValue(string(R.string.minutes_value, 25)))
        assertFade(R.string.fade_in, 1)
        assertFade(R.string.fade_out, 5)

        awaitEnabled(chip(R.string.minutes_value, 50)).performScrollTo().performClick()
        await(chip(R.string.minutes_value, 50) and selected)
        awaitEnabled(chip(R.string.completion_cue)).performScrollTo().assertIsNotSelected().performClick()
        await(chip(R.string.completion_cue) and selected)
        val breakOff = setting(R.string.focus_break, string(R.string.no_break))
        awaitEnabled(breakOff).performScrollTo().performClick()
        awaitEnabled(button(R.string.minutes_value, 3)).performClick()
        val breakLength = setting(R.string.focus_break, string(R.string.minutes_value, 3))
        awaitEnabled(breakLength).performScrollTo().assertIsDisplayed()
        closeTimer()

        node(transport(R.string.play)).performClick()
        awaitEnabled(transport(R.string.pause))
        openTimer()
        await(text(R.string.settings_after_stop)).assertIsDisplayed()
        node(timerValue(string(R.string.minutes_value, 50))).assertIsNotEnabled()
        node(chip(R.string.purpose_focus)).assertIsNotEnabled()
        awaitEnabled(button(R.string.stop_session)).performClick()
        awaitEnabled(timerValue(string(R.string.minutes_value, 50)))
        node(text(R.string.focus_today, 0)).performScrollTo().assertIsDisplayed()
        node(chip(R.string.completion_cue)).performScrollTo().assertIsSelected()
        node(breakLength).performScrollTo().assertIsDisplayed()
        closeTimer()
        awaitIdle()
    }

    private fun openScenes() {
        awaitEnabled(button(R.string.scenes)).performClick()
        await(sheetHeading(R.string.scenes)).assertIsDisplayed()
    }

    private fun chooseScene(scene: Int) {
        openScenes()
        selectScene(string(scene))
    }

    private fun selectScene(title: String) {
        sceneList().performScrollToNode(hasText(title))
        awaitEnabled(button(R.string.choose_named_scene, title) and sceneCard(title)).performScrollTo().performClick()
        node(sheetHeading(R.string.scenes)).assertDoesNotExist()
        await(hasText(title)).assertIsDisplayed()
        node(text(R.string.player_tab)).assertIsSelected()
    }

    private fun sceneList() = node(sceneListMatcher)

    private fun showSceneTitle(title: String) {
        val matcher = hasText(title) and hasAnyAncestor(sceneListMatcher)
        sceneList().performScrollToNode(matcher)
        node(matcher).performScrollTo().assertIsDisplayed()
    }

    private fun assertSceneCount(expected: Int) {
        // LazyColumn exposes the total item count, including the single header row.
        val rows = sceneList().fetchSemanticsNode().config[SemanticsProperties.CollectionInfo].rowCount
        assertEquals("Number of scenes in the list", expected, rows - 1)
    }

    private fun sceneCard(title: String) = hasAnyAncestor(hasAnyChild(hasText(title)))

    private fun openMix() {
        awaitEnabled(button(R.string.player_mixer)).performClick()
        await(sheetHeading(R.string.player_mixer)).assertIsDisplayed()
    }

    private fun openTimer() {
        val timerButton = (text(R.string.timer) or description(R.string.timer)) and hasClickAction()
        awaitEnabled(timerButton).performClick()
        await(sheetHeading(R.string.timer)).assertIsDisplayed()
    }

    private fun closeTimer() {
        pressSystemBack()
        awaitAbsent(sheetHeading(R.string.timer))
    }

    private fun pressSystemBack() {
        compose.waitForIdle()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.waitForIdle()
    }

    private fun awaitAbsent(matcher: SemanticsMatcher) {
        compose.waitUntil(10_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isEmpty() }
    }

    private fun selectDuration(minutes: Int, currentValue: String = string(R.string.no_timer)) {
        awaitEnabled(timerValue(currentValue)).performScrollTo().performClick()
        awaitEnabled(button(R.string.minutes_value, minutes)).performClick()
        awaitEnabled(timerValue(string(R.string.minutes_value, minutes)))
    }

    private fun assertFade(label: Int, seconds: Int) {
        awaitEnabled(setting(label, string(R.string.seconds_value, seconds))).performScrollTo().assertIsDisplayed()
    }

    private fun setFade(label: Int, from: Int, to: Int) {
        awaitEnabled(setting(label, string(R.string.seconds_value, from))).performScrollTo().performClick()
        awaitEnabled(button(R.string.seconds_value, to)).performClick()
        assertFade(label, to)
    }

    private fun assertNoTimerOrSeek() {
        node(text(R.string.player_session_progress) or progressRange or setProgress).assertDoesNotExist()
        node(text(R.string.player_time_left) or countdown).assertDoesNotExist()
    }

    private fun awaitIdle() {
        awaitEnabled(transport(R.string.play)).assertIsDisplayed()
        await(text(R.string.ready)).performScrollTo().assertIsDisplayed()
        node(transport(R.string.stop_session)).assertIsNotEnabled()
    }

    private fun assertProgress(track: SemanticsMatcher, matches: (Float) -> Boolean): Float {
        var observed = 0f
        compose.waitUntil(10_000) {
            val info = compose.onAllNodes(track).fetchSemanticsNodes().singleOrNull()
                ?.config?.get(SemanticsProperties.ProgressBarRangeInfo)
            if (info == null) false else {
                observed = info.current
                matches(observed)
            }
        }
        return observed
    }

    private fun countdownBetween(minSeconds: Int, maxSeconds: Int) =
        SemanticsMatcher("countdown of $minSeconds–$maxSeconds seconds") { node ->
            node.config.getOrElse(SemanticsProperties.Text) { emptyList() }.any {
                val match = Regex("(\\d{1,2}):(\\d{2})").matchEntire(it.text) ?: return@any false
                val (minutes, seconds) = match.destructured
                minutes.toInt() * 60 + seconds.toInt() in minSeconds..maxSeconds
            }
        }

    private fun timerValue(value: String) = setting(R.string.timer, value)
    private fun setting(label: Int, value: String) = hasText("${string(label)}: $value")
    private fun sheetHeading(id: Int) = text(id) and !hasClickAction()
    private fun transport(id: Int) = description(id) and hasClickAction()
    private fun chip(id: Int, vararg args: Any) = text(id, *args) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected)
    private fun button(id: Int, vararg args: Any) = text(id, *args) and hasClickAction()
    private fun text(id: Int, vararg args: Any) = hasText(string(id, *args))
    private fun description(id: Int, vararg args: Any) = hasContentDescription(string(id, *args))
    private fun string(id: Int, vararg args: Any) = strings.getString(id, *args)
    private fun node(matcher: SemanticsMatcher) = compose.onNode(matcher)

    private fun await(matcher: SemanticsMatcher) = node(matcher).also {
        compose.waitUntil(10_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun awaitEnabled(matcher: SemanticsMatcher) =
        await(matcher and !SemanticsMatcher.keyIsDefined(SemanticsProperties.Disabled)).assertIsEnabled()
}