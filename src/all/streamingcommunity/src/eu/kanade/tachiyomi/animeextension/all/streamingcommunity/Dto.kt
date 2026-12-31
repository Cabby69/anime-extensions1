package eu.kanade.tachiyomi.animeextension.all.streamingcommunity

import eu.kanade.tachiyomi.animesource.model.SAnime
import keiyoushi.lib.i18n.Intl
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonPrimitive
import kotlin.math.roundToInt

@Serializable
data class ArchiveResponse(
    val ok: Boolean = true,
    val items: List<ArchiveItem> = emptyList(),
    val count: Int? = null,
)

@Serializable
data class ArchiveItem(
    val id: Int,
    val slug: String,
    val title: String,
    val posterUrl: String? = null,
    val tileUrl: String? = null,
    val backdropUrl: String? = null,
    val year: Int? = null,
    val durationMin: Int? = null,
    val rating: String? = null,
    val genres: List<String> = emptyList(),
    val kind: String? = null,
    val plot: String? = null,
) {
    fun toSAnime(): SAnime = SAnime.create().apply {
        title = this@ArchiveItem.title
        url = "$id-$slug-streaming"
        thumbnail_url = (tileUrl ?: posterUrl ?: backdropUrl)?.takeIf { it.isNotBlank() }
        genre = genres.joinToString(", ").takeIf { it.isNotBlank() }
        description = plot?.trim()?.takeIf { it.isNotBlank() }
    }
}

@Suppress("PropertyName")
@Serializable
data class BrowseResponse(
    val props: BrowseObject,
    val version: String? = null,
) {
    @Serializable
    data class BrowseObject(
        val titles: List<TitleObject> = emptyList(),
        val totalCount: Int? = null,
        val scws_url: String? = null,
        val cdn_url: String? = null,
    )
}

@Serializable
data class TitleObject(
    val id: Int,
    val slug: String,
    val name: String,
    val images: List<ImageObject> = emptyList(),
) {
    fun toSAnime(imageCdn: String) = SAnime.create().apply {
        title = name
        url = "$id-$slug"
        val baseCdn = imageCdn.trimEnd('/')
        val pick = images.firstOrNull { it.type == "poster" }
            ?: images.firstOrNull { it.type == "cover" }
            ?: images.firstOrNull { it.type == "cover_mobile" }
            ?: images.firstOrNull { it.type == "background" }
        thumbnail_url = pick?.let { "$baseCdn/${it.filename.trimStart('/')}" }
    }
}

@Serializable
data class ImageObject(
    val filename: String,
    val type: String, // poster, cover, background, logo, cover_mobile
    val lang: String? = null, // "en", "it"
)

@Suppress("PropertyName")
@Serializable
data class SingleShowResponse(
    val props: SingleShowObject,
    val version: String? = null, // x-inertia-version
) {
    @Serializable
    data class SingleShowObject(
        val title: ShowObject? = null,
        val loadedSeason: LoadedSeasonObject? = null,
        val sliders: List<RelatedObject>? = null,
    ) {
        @Serializable
        data class ShowObject(
            val id: Int,
            val name: String,
            val original_name: String? = null,
            val type: String,
            val plot: String? = null,
            val quality: String? = null, // HD
            val status: String? = null,
            val runtime: Int? = null,
            val score: String? = null, // 7.7
            val tmdb_id: Int? = null,
            val imdb_id: String? = null, // tt20969586
            val release_date: String? = null, // "2018-01-07",
            val last_air_date: String? = null, // "2025-01-01"
            val age: Int? = null, // 16
            val seasons_count: Int = 0, // 0 or 1,2,3...
            val seasons: List<SeasonObject> = emptyList(), // could be empty
            val trailers: List<TrailerObject> = emptyList(),
            val genres: List<GenreObject>? = null,
            val main_actors: List<ActorObject> = emptyList(),
            val main_directors: List<ActorObject> = emptyList(),
            val preview: PreviewObject? = null,
            val images: List<ImageObject> = emptyList(),
            val keywords: List<KeywordObject> = emptyList(),
            val created_at: String? = null, // "2023-08-21T19:51:07.000000Z",
            val updated_at: String? = null, // "2025-05-12T12:33:33.000000Z"
        ) {
            @Serializable
            data class SeasonObject(
                val id: Int,
                val number: Int,
                val name: String? = null,
                val plot: String? = null,
                val release_date: String? = null,
                val episodes_count: Int = 0,
            )

            @Serializable
            data class GenreObject(
                val name: String,
            )

            @Serializable
            data class TrailerObject(
                @SerialName("name")
                private val name: String? = null,
                val is_hd: Int = 0,
                val youtube_id: String,
            ) {
                val displayName: String get() = name?.takeIf { it.isNotBlank() } ?: "Trailer"
            }

            @Serializable
            data class ActorObject(
                val name: String,
            )

            @Serializable
            data class PreviewObject(
                val video_id: Int,
                val is_viewable: Int = 0,
                val filename: String = "",
                val embed_url: String,
            )

            @Serializable
            data class KeywordObject(
                val name: String,
            )

            fun toSAnimeUpdate(intl: Intl) = SAnime.create().apply {
                val parsedStatus = StreamingCommunity.parseStatus(this@ShowObject.status)

                val desc = StringBuilder().apply {
                    append(fancyScore)
                    plot?.let { append("$it\n\n") }
                    append(intl["original_name"]).append(": $original_name")
                    append("\n").append(intl["quality"]).append(": $quality")
                    runtime?.let { append(" - ").append(intl["run_time"]).append(": ${it}m") }
                    release_date?.let { append("\n").append(intl["release_date"]).append(": $it") }
                    if (parsedStatus == SAnime.UNKNOWN) {
                        append("\n").append(intl["status"]).append(": ${this@ShowObject.status}")
                    }
                    age?.let { append("\n").append(intl["rating"]).append(": $it+") }
                    main_actors.joinToString { it.name }
                        .let { if (it.isNotBlank()) append("\n\n").append(intl["cast"]).append(": $it\n") }
                    imdb_id?.let { append("\n[IMDB](https://www.imdb.com/title/$it)") }
                    tmdb_id?.let { append("\n[TMDB](https://www.themoviedb.org/$type/$it)") }
                    trailers.forEach { append("\n[${it.displayName}](https://www.youtube.com/watch?v=${it.youtube_id})") }
                }.toString()

                description = desc
                status = parsedStatus
                genre = genres?.joinToString(", ") { it.name }
                author = main_directors.joinToString { it.name }
            }

            private val fancyScore: String =
                score?.toFloatOrNull()?.div(2f)
                    ?.roundToInt()
                    ?.let {
                        buildString {
                            append("★".repeat(it))
                            if (it < 5) append("☆".repeat(5 - it))
                            append(" $score\n")
                        }
                    } ?: ""
        }

        @Serializable
        data class RelatedObject(
            val name: String,
            val label: String,
            val titles: List<TitleObject> = emptyList(),
        )

        @Serializable
        data class LoadedSeasonObject(
            val id: Int,
            val number: Int,
            val name: String? = null,
            val plot: String? = null,
            val release_date: String? = null,
            val episodes: List<EpisodeObject> = emptyList(),
        ) {
            @Serializable
            data class EpisodeObject(
                val id: Int,
                val number: Int,
                val name: String,
                val plot: String? = null,
                val duration: Int? = null,
                val created_at: String? = null,
                val updated_at: String? = null,
                val images: List<ImageObject> = emptyList(),
            )
        }
    }
}

@Serializable
class StreamServer(
    val url: String,
    val name: String? = null,
    private val active: JsonPrimitive? = null,
) {
    val isActive get() = active?.content == "true" || active?.content == "1"
}

@Serializable
class HosterData(
    val playlistUrl: String,
    val fallbackUrl: String?,
    val warmUp: Boolean,
    val referer: String? = null,
)
