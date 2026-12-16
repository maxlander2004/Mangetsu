package eu.kanade.tachiyomi.source.bundle

import org.koitharu.kotatsu.parsers.ParsersBundle
import org.koitharu.kotatsu.parsers.core.ParsersBundleImpl

object ParserBundleHolder {
    @Volatile
    var bundle: ParsersBundle = ParsersBundleImpl

    fun set(bundle: ParsersBundle) {
        this.bundle = bundle
    }

    fun reset() {
        bundle = ParsersBundleImpl
    }
}