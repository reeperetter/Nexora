package dev.nexora.core.browser

import dev.nexora.core.model.StoragePath

data class Crumb(val label: String, val path: StoragePath)

/** Ланцюжок від кореня сховища до цього шляху для рядка шляху (розділ 5.2 ТЗ). */
fun StoragePath.breadcrumbs(rootLabel: String): List<Crumb> {
    val crumbs = ArrayList<Crumb>(segments.size + 1)
    crumbs += Crumb(rootLabel, copy(segments = emptyList()))
    segments.indices.forEach { index -> crumbs += Crumb(segments[index], copy(segments = segments.take(index + 1))) }
    return crumbs
}
