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

    private fun videosFromElement(document: Document): List<Video
