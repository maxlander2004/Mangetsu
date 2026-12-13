package eu.kanade.tachiyomi.source

import android.graphics.drawable.Drawable
import eu.kanade.tachiyomi.source.online.HttpSource

fun Source.includeLangInName(enabledLanguages: Set<String>): Boolean {
    return false
}

fun Source.nameBasedOnEnabledLanguages(enabledLanguages: Set<String>): String {
    return name
}

fun Source.icon(): Drawable? = null

fun Source.pkgName(): String? = null

fun HttpSource.getExtension(): Nothing? = null

fun HttpSource.extOnlyHasAllLanguage(): Boolean = true