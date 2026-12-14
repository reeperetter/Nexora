package dev.nexora.core.browser

/** Налаштування вигляду, які зберігаються між запусками (розділ 5.2 ТЗ). */
data class BrowserSettings(
    val sort: SortSpec = SortSpec(),
    val showHidden: Boolean = false,
    val gridMode: Boolean = false,
) {
    companion object {
        /**
         * Відновлює налаштування зі збережених значень. Відсутні або пошкоджені значення
         * (наприклад, невідомий ключ сортування після оновлення застосунку) замінюються типовими,
         * а решта значень зберігається.
         */
        fun restore(
            sortKey: String?,
            ascending: Boolean?,
            foldersFirst: Boolean?,
            showHidden: Boolean?,
            gridMode: Boolean?,
        ): BrowserSettings {
            val defaults = SortSpec()
            return BrowserSettings(
                sort = SortSpec(
                    key = SortKey.entries.firstOrNull { it.name == sortKey } ?: defaults.key,
                    ascending = ascending ?: defaults.ascending,
                    foldersFirst = foldersFirst ?: defaults.foldersFirst,
                ),
                showHidden = showHidden ?: false,
                gridMode = gridMode ?: false,
            )
        }
    }
}
