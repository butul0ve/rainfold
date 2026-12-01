package com.rainfold.app.localization

import android.app.Application
import android.app.LocaleManager
import android.content.Context
import android.os.LocaleList
import com.rainfold.app.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "en")
class BackgroundLanguageTest {
    private val context: Application get() = RuntimeEnvironment.getApplication()

    private fun upgradedSettings(): LanguageSettings {
        context.getSharedPreferences("language", Context.MODE_PRIVATE).edit()
            .putString("selected_language", "de")
            .putBoolean("selection_completed", true)
            .putBoolean("platform_locale_initialized", false)
            .apply()
        return LanguageSettings(context)
    }

    @Test
    fun `reminder uses the saved language before the first activity migrates it`() {
        val settings = upgradedSettings()
        val localized = settings.localizedContext()
        assertEquals("Schlafenszeit-Erinnerung", localized.getString(R.string.bedtime_reminder))
        assertEquals("Zeit, zur Ruhe zu kommen. Rainfold öffnen, wenn Sie bereit sind.", localized.getString(R.string.bedtime_message))

        settings.migrateToPlatformLocales()
        val manager = context.getSystemService(LocaleManager::class.java)
        assertEquals("de", manager.applicationLocales.toLanguageTags())
        manager.applicationLocales = LocaleList.getEmptyLocaleList()
        assertSame(context, settings.localizedContext())
    }

    @Test
    fun `existing Android language choice takes precedence before migration`() {
        val settings = upgradedSettings()
        context.getSystemService(LocaleManager::class.java).applicationLocales = LocaleList.forLanguageTags("ru")
        assertSame(context, settings.localizedContext())
    }
}