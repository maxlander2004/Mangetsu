package eu.kanade.tachiyomi.data.backup.create

import dev.icerock.moko.resources.StringResource
import yokai.i18n.MR

/** Which backup files a run writes. */
enum class BackupFormat(
    val id: Int,
    val label: StringResource,
) {
    BOTH(0, MR.strings.format_both),
    TACHIYOMI(1, MR.strings.format_tachiyomi),
    KOTATSU(2, MR.strings.format_kotatsu),
    ;

    val includesTachiyomi: Boolean get() = this != KOTATSU

    val includesKotatsu: Boolean get() = this != TACHIYOMI

    companion object {
        fun fromId(id: Int): BackupFormat = entries.firstOrNull { it.id == id } ?: BOTH
    }
}
