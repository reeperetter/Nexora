package dev.nexora.core.appearance

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AppearanceSettingsTest {
    @Test
    fun followsTheSystemByDefault() {
        val settings = AppearanceSettings()
        assertTrue(settings.isDark(systemDark = true))
        assertFalse(settings.isDark(systemDark = false))
    }

    @Test
    fun anExplicitModeIgnoresTheSystem() {
        assertFalse(AppearanceSettings(ThemeMode.Light).isDark(systemDark = true))
        assertTrue(AppearanceSettings(ThemeMode.Dark).isDark(systemDark = false))
    }

    @Test
    fun missingValuesGiveTheDefaults() {
        assertEquals(AppearanceSettings(), AppearanceSettings.restore(null, null, null))
        assertTrue(AppearanceSettings().dynamicColor)
        assertFalse(AppearanceSettings().amoledBlack)
    }

    @Test
    fun restoresStoredValues() {
        assertEquals(
            AppearanceSettings(ThemeMode.Dark, dynamicColor = false, amoledBlack = true),
            AppearanceSettings.restore("Dark", false, true),
        )
    }

    @Test
    fun anUnknownModeFallsBackToSystemAndKeepsTheRest() {
        val restored = AppearanceSettings.restore("Sepia", false, true)
        assertEquals(ThemeMode.System, restored.themeMode)
        assertFalse(restored.dynamicColor)
        assertTrue(restored.amoledBlack)
    }

    @Test
    fun everyModeRoundTripsThroughItsName() {
        ThemeMode.entries.forEach { mode ->
            assertEquals(mode, AppearanceSettings.restore(mode.name, null, null).themeMode)
        }
    }
}
