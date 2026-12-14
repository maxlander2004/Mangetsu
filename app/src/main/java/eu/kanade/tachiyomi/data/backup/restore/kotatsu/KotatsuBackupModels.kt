package eu.kanade.tachiyomi.data.backup.restore.kotatsu

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonTransformingSerializer
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * JSON models for the Kotatsu / Kotatsu Redo `.bk.zip` backup.
 *
 * The archive is a zip of JSON arrays named after the data they hold (`favourites`, `categories`,
 * `history`, `index`, ...), without a file extension. Unknown keys are ignored, so only the fields
 * the backup needs are declared here. Timeline values (`created_at`, `updated_at`, `upload_date`)
 * are epoch milliseconds, as the Kotatsu Redo `BackupRepository` writes them.
 */
internal val kotatsuJson: Json = Json {
    ignoreUnknownKeys = true
    isLenient = true
    coerceInputValues = true
    explicitNulls = false
    encodeDefaults = true
}

@Serializable
data class KotatsuTag(
    val id: Long = 0,
    val title: String = "",
    val key: String = "",
    val source: String = "",
    val pinned: Boolean = false,
)

/** Reads tag objects (current backups) and plain tag strings (older backups). */
object KotatsuTagListSerializer :
    JsonTransformingSerializer<List<KotatsuTag>>(ListSerializer(KotatsuTag.serializer())) {

    override fun transformDeserialize(element: JsonElement): JsonElement {
        val array = element as? JsonArray ?: return JsonArray(emptyList())
        return JsonArray(
            array.map { item ->
                if (item is JsonPrimitive) {
                    buildJsonObject {
                        put("title", item.content)
                        put("key", item.content.lowercase())
                    }
                } else {
                    item
                }
            },
        )
    }
}

@Serializable
data class KotatsuManga(
    val id: Long = 0,
    val title: String = "",
    @SerialName("alt_title") val altTitle: String? = null,
    val url: String = "",
    @SerialName("public_url") val publicUrl: String = "",
    val rating: Float = -1f,
    val nsfw: Boolean = false,
    @SerialName("content_rating") val contentRating: String? = null,
    @SerialName("cover_url") val coverUrl: String? = null,
    @SerialName("large_cover_url") val largeCoverUrl: String? = null,
    val state: String? = null,
    val author: String? = null,
    val source: String = "",
    @Serializable(with = KotatsuTagListSerializer::class)
    val tags: List<KotatsuTag> = emptyList(),
) {
    val tagTitles: List<String>
        get() = tags.mapNotNull { it.title.takeIf(String::isNotBlank) }
}

@Serializable
data class KotatsuChapter(
    val id: Long = 0,
    val name: String = "",
    val number: Float = 0f,
    val url: String = "",
    val scanlator: String? = null,
    @SerialName("upload_date") val uploadDate: Long = 0,
)

@Serializable
data class KotatsuCategory(
    @SerialName("category_id") val categoryId: Long = 0,
    @SerialName("created_at") val createdAt: Long = 0,
    @SerialName("sort_key") val sortKey: Int = 0,
    val title: String = "",
    val order: String = "NEWEST",
    val track: Boolean = true,
    @SerialName("show_in_lib") val showInLib: Boolean = true,
)

@Serializable
data class KotatsuFavourite(
    @SerialName("manga_id") val mangaId: Long = 0,
    @SerialName("category_id") val categoryId: Long = 0,
    @SerialName("sort_key") val sortKey: Int = 0,
    val pinned: Boolean = false,
    @SerialName("created_at") val createdAt: Long = 0,
    val manga: KotatsuManga? = null,
)

@Serializable
data class KotatsuHistory(
    @SerialName("manga_id") val mangaId: Long = 0,
    @SerialName("created_at") val createdAt: Long = 0,
    @SerialName("updated_at") val updatedAt: Long = 0,
    @SerialName("chapter_id") val chapterId: Long = 0,
    val page: Int = 0,
    val scroll: Float = 0f,
    val percent: Float = 0f,
    val chapters: Int = 0,
    val manga: KotatsuManga? = null,
)

@Serializable
data class KotatsuIndexEntry(
    @SerialName("manga_id") val mangaId: Long = 0,
    val chapters: List<KotatsuChapter> = emptyList(),
)

/** One source entry: the parser name and whether Kotatsu should enable it. */
@Serializable
data class KotatsuSourceBackup(
    val source: String,
    @SerialName("sort_key") val sortKey: Int = 0,
    @SerialName("used_at") val usedAt: Long = 0,
    @SerialName("added_in") val addedIn: Int = 0,
    val pinned: Boolean = false,
    val enabled: Boolean = true,
)

/** The `index` entry of a Kotatsu Redo backup: the app that wrote the file and when. */
@Serializable
data class KotatsuBackupIndex(
    @SerialName("app_id") val appId: String,
    @SerialName("app_version") val appVersion: Int,
    @SerialName("created_at") val createdAt: Long,
)

@Serializable
data class KotatsuBookmark(
    @SerialName("manga_id") val mangaId: Long = 0,
    @SerialName("page_id") val pageId: Long = 0,
    @SerialName("chapter_id") val chapterId: Long = 0,
    val page: Int = 0,
    val scroll: Int = 0,
    @SerialName("image_url") val imageUrl: String = "",
    @SerialName("created_at") val createdAt: Long = 0,
    val percent: Float = 0f,
)

@Serializable
data class KotatsuBookmarkEntry(
    val manga: KotatsuManga? = null,
    val tags: List<JsonElement> = emptyList(),
    val bookmarks: List<KotatsuBookmark> = emptyList(),
)
