package dev.nexora.core.appearance

/** Як обирається світла чи темна тема. */
enum class ThemeMode { System, Light, Dark }

/** Налаштування зовнішнього вигляду, які зберігаються між запусками. */
data class AppearanceSettings(
    val themeMode: ThemeMode = ThemeMode.System,
    /** Кольори з шпалер (Material You); діє лише на Android 12 і новіших. */
    val dynamicColor: Boolean = true,
    /** Чисто чорний фон у темній темі, економить заряд на AMOLED-екранах. */
    val amoledBlack: Boolean = false,
) {
    /** Чи має зараз діяти темна тема, якщо система [systemDark] її ввімкнула або ні. */
    fun isDark(systemDark: Boolean): Boolean = when (themeMode) {
        ThemeMode.System -> systemDark
        ThemeMode.Light -> false
        ThemeMode.Dark -> true
    }

    companion object {
        /**
         * Відновлює налаштування зі збережених значень. Відсутні або невідомі значення (наприклад, режим,
         * якого вже немає після оновлення застосунку) замінюються типовими, решта зберігається.
         */
        fun restore(themeMode: String?, dynamicColor: Boolean?, amoledBlack: Boolean?): AppearanceSettings {
            val defaults = AppearanceSettings()
            return AppearanceSettings(
                themeMode = ThemeMode.entries.firstOrNull { it.name == themeMode } ?: defaults.themeMode,
                dynamicColor = dynamicColor ?: defaults.dynamicColor,
                amoledBlack = amoledBlack ?: defaults.amoledBlack,
            )
        }
    }
}
