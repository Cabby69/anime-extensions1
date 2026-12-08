package eu.kanade.tachiyomi.animeextension.it.hentaisaturn

import android.util.Base64
import androidx.preference.ListPreference
import androidx.preference.PreferenceScreen
import eu.kanade.tachiyomi.animesource.ConfigurableAnimeSource
import eu.kanade.tachiyomi.animesource.model.AnimeFilter
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.util.asJsoup
import keiyoushi.annotation.Source
import keiyoushi.utils.ParsedAnimeHttpLegacySource
import keiyoushi.utils.getPreferencesLazy
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

@Source
abstract class HentaiSaturn :
    ParsedAnimeHttpLegacySource(),
    ConfigurableAnimeSource {

    override val supportsLatest = true

    private val preferences by getPreferencesLazy()

    private data class EmbedConfig(
        val id: String,
        val key: String,
        val expires: String,
    )

    private fun parseCardElement(element: Element): SAnime {
        val anime = SAnime.create()
        val href = element.attr("href").trim()
        anime.setUrlWithoutDomain(href)
        val titleText = element.selectFirst("h3.hs-card__title")?.text()?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: element.selectFirst("div.hs-card__media img")?.attr("alt")?.trim().orEmpty()
        anime.title = formatTitle(titleText)
        val imgEl = element.selectFirst("div.hs-card__media img")
        val thumb = imgEl?.attr("src")?.trim()
            ?.takeIf { it.isNotEmpty() && !it.startsWith("data:") }
        anime.thumbnail_url = thumb
        return anime
    }

    private fun pageUrl(basePath: String, page: Int): String {
        val url = "$baseUrl$basePath".toHttpUrl().newBuilder()
        if (page > 1) {
            url.setQueryParameter("page", page.toString())
        }
        return url.build().toString()
    }

    override fun popularAnimeSelector(): String = "a.hs-card[href*=/hentai/], div.hs-grid a[href*=/hentai/]"

    override fun popularAnimeRequest(page: Int): Request = GET(pageUrl("/toplist", page), headers)

    private fun formatTitle(titlestring: String): String = titlestring
        .replace("(ITA) ITA", "Dub ITA")
        .replace("(ITA)", "Dub ITA")
        .replace("Sub ITA", "")
        .trim()

    override fun popularAnimeFromElement(element: Element): SAnime = parseCardElement(element)

    override fun popularAnimeNextPageSelector(): String = "a[rel=next], ul.pagination a, nav a, a[href*='page=']"

    override fun latestUpdatesSelector(): String = "a.hs-card[href*=/hentai/], div.hs-grid a[href*=/hentai/]"

    override fun latestUpdatesFromElement(element: Element): SAnime = parseCardElement(element)

    override fun latestUpdatesRequest(page: Int): Request = GET(pageUrl("/newest", page), headers)

    override fun latestUpdatesNextPageSelector(): String = "a[rel=next], ul.pagination a, nav a, a[href*='page=']"

    override fun searchAnimeParse(response: Response): AnimesPage {
        val document = response.asJsoup()
        val cards = document.select(searchAnimeSelector())
        val animes = cards.map { searchAnimeFromElement(it) }
            .distinctBy { it.url }
            .filter { it.title.isNotEmpty() }
        val hasNext = document.selectFirst(searchAnimeNextPageSelector()) != null
        return AnimesPage(animes, hasNext)
    }

    override fun searchAnimeFromElement(element: Element): SAnime = parseCardElement(element)

    override fun searchAnimeNextPageSelector(): String = "a[rel=next], ul.pagination a, nav a, a[href*='page=']"

    override fun searchAnimeSelector(): String = "a.hs-card[href*=/hentai/], div.hs-grid a[href*=/hentai/]"

    override fun searchAnimeRequest(page: Int, query: String, filters: AnimeFilterList): Request {
        val builder = "$baseUrl/filter".toHttpUrl().newBuilder()
        val trimmedQuery = query.trim()
        if (trimmedQuery.isNotEmpty()) {
            builder.setQueryParameter("key", trimmedQuery)
        }
        if (page > 1) {
            builder.setQueryParameter("page", page.toString())
        }
        applyFilters(builder, filters)
        return GET(builder.build().toString(), headers)
    }

    override fun episodeListParse(response: Response): List<SEpisode> {
        val document = response.asJsoup()
        val tiles = document.select(episodeListSelector())
        if (tiles.isNotEmpty()) {
            return tiles.mapNotNull { element ->
                val href = element.attr("href").trim()
                if (href.isEmpty()) return@mapNotNull null
                val episode = SEpisode.create()
                episode.setUrlWithoutDomain(href)
                val titleAttr = element.attr("title").trim()
                val epLabel = titleAttr.ifEmpty {
                    val rawNum = element.ownText().trim().ifEmpty { element.text().trim() }
                    if (rawNum.startsWith("Episodio", ignoreCase = true)) rawNum else "Episodio $rawNum"
                }
                episode.name = epLabel
                val epNumStr = epLabel.substringAfter("Episodio ", "").trim()
                episode.episode_number = epNumStr.substringBefore("-").toFloatOrNull() ?: 1f
                episode
            }.distinctBy { it.url }.reversed()
        }
        return emptyList()
    }

    override fun episodeListSelector() = "a.ep-tile[href*=/episode/]"

    override fun episodeFromElement(element: Element): SEpisode = throw UnsupportedOperationException()

    override fun videoListParse(response: Response): List<Video> {
        val document = response.asJsoup()
        val playHref = document.selectFirst("a.ept-btn--play[href]")?.attr("href")?.trim()
        val watchDoc = if (!playHref.isNullOrEmpty()) {
            val watchUrl = if (playHref.startsWith("http")) playHref else baseUrl + playHref
            client.newCall(GET(watchUrl, headers)).execute().asJsoup()
        } else {
            document
        }
        return videosFromElement(watchDoc)
    }

    override fun videoListRequest(episode: SEpisode): Request {
        val url = if (episode.url.startsWith("http")) episode.url else baseUrl + episode.url
        return GET(url, headers)
    }

    override fun videoListSelector() = throw UnsupportedOperationException()

    override fun videoFromElement(element: Element) = throw UnsupportedOperationException()

    private fun extractEmbedConfig(html: String): EmbedConfig? {
        val block = Regex("""window\.__E\s*=\s*\{([^}]+)\}""")
            .find(html)?.groupValues?.getOrNull(1) ?: return null
        val id = Regex("""\bi\s*:\s*["']?(\d+)["']?""").find(block)?.groupValues?.getOrNull(1)
        val key = Regex("""\bk\s*:\s*["']([^"']+)["']""").find(block)?.groupValues?.getOrNull(1)
        val expires = Regex("""\be\s*:\s*["']?(\d+)["']?""").find(block)?.groupValues?.getOrNull(1)
        return if (!id.isNullOrBlank() && !key.isNullOrBlank() && !expires.isNullOrBlank()) {
            EmbedConfig(id = id, key = key, expires = expires)
        } else {
            null
        }
    }

    private fun xorDecryptBase64(encoded: String?, key: String): String {
        if (encoded.isNullOrBlank()) return ""
        val decodedBytes = runCatching { Base64.decode(encoded, Base64.DEFAULT) }.getOrNull() ?: return ""
        val keyBytes = key.ifEmpty { "as" }.toByteArray(Charsets.UTF_8)
        val out = ByteArray(decodedBytes.size)
        for (i in decodedBytes.indices) {
            out[i] = (decodedBytes[i].toInt() xor keyBytes[i % keyBytes.size].toInt()).toByte()
        }
        return String(out, Charsets.UTF_8)
    }

    private fun videosFromElement(document: Document): List<Video> {
        val referer = document.location().ifEmpty { baseUrl }
        val videoHeaders = Headers.headersOf("Referer", referer)
        val iframeSrc = document.selectFirst("iframe#watch-iframe[src]")?.attr("src")?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: document.select("iframe[src]").map { it.attr("src").trim() }
                .firstOrNull { src ->
                    src.isNotEmpty() &&
                        !src.contains("a-ads.com", ignoreCase = true) &&
                        !src.contains("pubadx", ignoreCase = true)
                }

        if (!iframeSrc.isNullOrEmpty()) {
            val fullIframeUrl = when {
                iframeSrc.startsWith("//") -> "https:$iframeSrc"
                iframeSrc.startsWith("/") -> baseUrl + iframeSrc
                else -> iframeSrc
            }
            val embedResponse = runCatching {
                client.newCall(GET(fullIframeUrl, videoHeaders)).execute()
            }.getOrNull()

            if (embedResponse != null && embedResponse.isSuccessful) {
                val embedHtml = embedResponse.body.string()
                val embedHttpUrl = fullIframeUrl.toHttpUrl()
                val embedOrigin = "${embedHttpUrl.scheme}://${embedHttpUrl.host}"
                val embedHeaders = Headers.headersOf("Referer", fullIframeUrl)

                val cfg = extractEmbedConfig(embedHtml)
                if (cfg != null) {
                    val playlistUrl = "$embedOrigin/embed/${cfg.id}/playlist".toHttpUrl().newBuilder()
                        .addQueryParameter("token", cfg.key)
                        .addQueryParameter("expires", cfg.expires)
                        .build()
                    val playlistJson = runCatching {
                        val resp = client.newCall(GET(playlistUrl, embedHeaders)).execute()
                        if (resp.isSuccessful) JSONObject(resp.body.string()) else null
                    }.getOrNull()

                    val decryptedStream = xorDecryptBase64(playlistJson?.optString("d"), cfg.key)
                        .trim()
                        .replace("\\/", "/")
                        .replace("\\u0026", "&")

                    if (decryptedStream.isNotEmpty() && !decryptedStream.startsWith("youtube/")) {
                        val resolvedStream = when {
                            decryptedStream.startsWith("//") -> "https:$decryptedStream"
                            decryptedStream.startsWith("/") -> embedOrigin + decryptedStream
                            else -> decryptedStream
                        }
                        return buildVideosFromStreamUrl(resolvedStream, embedHeaders)
                    }
                }

                val extractedFromEmbed = extractStreamVideos(embedHtml, fullIframeUrl)
                if (extractedFromEmbed.isNotEmpty()) {
                    return extractedFromEmbed
                }
            }
        }

        return extractStreamVideos(document.html(), referer)
    }

    private fun buildVideosFromStreamUrl(url: String, videoHeaders: Headers): List<Video> {
        return if (url.contains(".m3u8", ignoreCase = true)) {
            val playlist = runCatching {
                client.newCall(GET(url, videoHeaders)).execute().body.string()
            }.getOrDefault("")
            val linkRegex = """(?<=\n)./.+""".toRegex()
            val qualityRegex = """(?<=RESOLUTION=)\d+x\d+""".toRegex()
            val qualities = qualityRegex.findAll(playlist).map {
                it.value.substringAfter('x') + "p"
            }.toList()
            val videoLinks = linkRegex.findAll(playlist).map {
                url.substringBeforeLast("/") + "/" + it.value.removePrefix("./")
            }.toList()
            if (videoLinks.isNotEmpty() && videoLinks.size == qualities.size) {
                videoLinks.mapIndexed { i, link ->
                    Video(
                        videoUrl = link,
                        videoTitle = qualities[i],
                        headers = videoHeaders,
                    )
                }
            } else {
                listOf(
                    Video(
                        videoUrl = url,
                        videoTitle = "HLS",
                        headers = videoHeaders,
                    ),
                )
            }
        } else {
            listOf(
                Video(
                    videoUrl = url,
                    videoTitle = "Qualità predefinita",
                    headers = videoHeaders,
                ),
            )
        }
    }

    private fun extractStreamVideos(rawHtml: String, referer: String): List<Video> {
        val videoHeaders = Headers.headersOf("Referer", referer)
        val html = rawHtml
            .replace("\\/", "/")
            .replace("\\u0026", "&")

        val url = Regex("""https?://[^\s"'<>\\]+(?:\.m3u8|\.mp4|\.webm)[^\s"'<>\\]*""", RegexOption.IGNORE_CASE)
            .find(html)?.value.orEmpty()
        if (url.isEmpty()) return emptyList()

        return buildVideosFromStreamUrl(url, videoHeaders)
    }

    override fun List<Video>.sortVideos(): List<Video> {
        val quality = preferences.getString("preferred_quality", "1080")!!
        val qualityList = mutableListOf<Video>()
        var preferred = 0
        for (video in this) {
            if (video.videoTitle.contains(quality)) {
                qualityList.add(preferred, video)
                preferred++
            } else {
                qualityList.add(video)
            }
        }
        return qualityList
    }

    override fun animeDetailsParse(document: Document): SAnime {
        val anime = SAnime.create()
        val mainTitle = document.selectFirst("h1")?.text()?.trim().orEmpty()
        anime.title = formatTitle(mainTitle)
        anime.thumbnail_url = document.selectFirst("div.hs-dposter img[src]")
            ?.attr("src")?.trim()?.takeIf { it.isNotEmpty() }

        val metaTexts = document.select("div.hs-meta-row span.hs-hero-meta")
            .map { it.text().trim() }
            .filter { it.isNotEmpty() }
        val statusText = metaTexts.firstOrNull {
            it.contains("In corso", ignoreCase = true) ||
                it.contains("Finito", ignoreCase = true) ||
                it.contains("Completato", ignoreCase = true)
        }
        if (statusText != null) {
            anime.status = parseStatus(statusText)
        }

        val genres = document.select("a.hs-chip[href*=/filter?categories=]")
            .map { it.text().trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        if (genres.isNotEmpty()) {
            anime.genre = genres.joinToString()
        }

        val storyText = document.select("h2.hs-section-title")
            .firstOrNull { it.text().contains("Trama", ignoreCase = true) }
            ?.nextElementSibling()
            ?.text()?.trim()
            .orEmpty()

        val altTitle = document.selectFirst("p[class*=\"text-base-content/55\"], p.mt-1")
            ?.text()?.trim().orEmpty()

        anime.description = buildString {
            if (storyText.isNotEmpty()) {
                append(storyText)
            }
            if (altTitle.isNotEmpty() && !anime.title.contains(altTitle, ignoreCase = true)) {
                if (isNotEmpty()) append("\n\n")
                append("Titolo Alternativo: ").append(altTitle)
            }
        }.ifEmpty { null }

        return anime
    }

    private fun parseStatus(statusString: String): Int = when {
        statusString.contains("In corso", ignoreCase = true) -> SAnime.ONGOING
        statusString.contains("Finito", ignoreCase = true) ||
            statusString.contains("Completato", ignoreCase = true) -> SAnime.COMPLETED
        else -> SAnime.UNKNOWN
    }

    // Filters
    internal class Genre(val id: String, name: String) : AnimeFilter.CheckBox(name)
    private class GenreList(genres: List<Genre>) : AnimeFilter.Group<Genre>("Generi", genres)
    private fun getGenres() = listOf(
        Genre("3", "Anal"),
        Genre("5", "Big Boobs"),
        Genre("6", "Blow Job"),
        Genre("9", "Censored"),
        Genre("12", "Creampie"),
        Genre("15", "Fantasy"),
        Genre("21", "Hand Job"),
        Genre("26", "Incest"),
        Genre("29", "Lactation"),
        Genre("40", "Plot"),
        Genre("43", "Public Sex"),
        Genre("49", "School Girl"),
        Genre("51", "Shota"),
        Genre("56", "Threesome"),
        Genre("65", "X-Ray"),
    )

    override fun getFilterList(): AnimeFilterList = AnimeFilterList(
        GenreList(getGenres()),
    )

    private fun applyFilters(
        builder: okhttp3.HttpUrl.Builder,
        filters: AnimeFilterList,
    ) {
        val selectedGenreIds = mutableListOf<String>()
        filters.forEach { filter ->
            if (filter is GenreList) {
                filter.state.forEach { genre ->
                    if (genre.state) {
                        selectedGenreIds.add(genre.id)
                    }
                }
            }
        }
        if (selectedGenreIds.isNotEmpty()) {
            builder.setQueryParameter("categories", selectedGenreIds.joinToString(","))
        }
    }

    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        val videoQualityPref = ListPreference(screen.context).apply {
            key = "preferred_quality"
            title = "Qualità preferita"
            entries = arrayOf("1080p", "720p", "480p", "360p", "240p", "144p")
            entryValues = arrayOf("1080", "720", "480", "360", "240", "144")
            setDefaultValue("1080")
            summary = "%s"

            setOnPreferenceChangeListener { _, newValue ->
                val selected = newValue as String
                val index = findIndexOfValue(selected)
                val entry = entryValues[index] as String
                preferences.edit().putString(key, entry).commit()
            }
        }
        screen.addPreference(videoQualityPref)
    }
}
