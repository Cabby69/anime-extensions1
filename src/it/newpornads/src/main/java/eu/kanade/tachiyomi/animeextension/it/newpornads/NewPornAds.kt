package eu.kanade.tachiyomi.animeextension.it.newpornads

import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.Hoster
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.network.GET
import keiyoushi.annotation.Source
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

@Source
abstract class NewPornAds : AnimeHttpSource() {

    override val name: String = "NewPornAds"

    private val siteUrl = "https://new-porn-ads.com"

    override val baseUrl: String
        get() = siteUrl

    override val supportsLatest: Boolean = true

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$siteUrl/")
        .set(
            "User-Agent",
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
        )

    private fun Response.toDocument(): Document = Jsoup.parse(body.string(), request.url.toString())

    private fun resolveUrl(raw: String?, origin: String): String? {
        val value = raw?.trim()?.takeIf { it.isNotBlank() } ?: return null
        return when {
            value.startsWith("http://") || value.startsWith("https://") -> value
            value.startsWith("//") -> "https:$value"
            value.startsWith("/") -> "${origin.trimEnd('/')}$value"
            else -> "${origin.trimEnd('/')}/$value"
        }
    }

    private fun parseCatalog(response: Response, query: String? = null): AnimesPage {
        val doc = response.toDocument()
        val origin = response.request.url.toString().toHttpUrl().let { "${it.scheme}://${it.host}" }

        val cards = doc.select("article.video-preview-item, article[itemtype*=VideoObject], article.post, div.video-item, div.thumb-block, div.ml-item")
            .filter { it.selectFirst("a[href]") != null }

        var items = cards.mapNotNull { card -> animeFromCard(card, origin) }

        if (!query.isNullOrBlank()) {
            val terms = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotBlank() }
            val filtered = items.filter { anime ->
                val titleLower = anime.title.lowercase()
                terms.all { titleLower.contains(it) }
            }
            if (filtered.isNotEmpty()) items = filtered
        }

        val hasNext = doc.select(".pagination a, a[rel=next]").any { link ->
            link.attr("rel").equals("next", ignoreCase = true) ||
                link.text().trim().equals("Next", ignoreCase = true)
        }
        return AnimesPage(items, hasNext)
    }

    private fun animeFromCard(card: Element, origin: String): SAnime? {
        val mainLink = card.selectFirst("a[data-title][href], a[href]") ?: return null

        val href = mainLink.attr("abs:href").takeIf { it.isNotBlank() }
            ?: resolveUrl(mainLink.attr("href"), origin)
            ?: return null

        val img = card.selectFirst(".post-thumbnail img, img.video-main-thumb, img")
        val titleText = mainLink.attr("data-title").trim().takeIf { it.isNotBlank() }
            ?: card.selectFirst("header.entry-header span, header.entry-header, .title a, .entry-title a, h2 a, h3 a, .title, .entry-title")
                ?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: mainLink.attr("title").trim().takeIf { it.isNotBlank() }
            ?: "Video"

        val thumbRaw = card.attr("data-main-thumb").takeIf { it.isNotBlank() }
            ?: img?.let {
                it.attr("data-src").ifBlank { it.attr("src").ifBlank { it.attr("data-original") } }
            }

        return SAnime.create().apply {
            setUrlWithoutDomain(href)
            title = titleText
            thumbnail_url = resolveUrl(thumbRaw, origin)
        }
    }

    override fun popularAnimeRequest(page: Int): Request {
        val currentPage = if (page <= 1) 1 else page
        val url = "$siteUrl/page/$currentPage/?s=cheating"
        return GET(url, headers)
    }

    override fun popularAnimeParse(response: Response): AnimesPage = parseCatalog(response)

    override fun latestUpdatesRequest(page: Int): Request {
        val url = if (page <= 1) "$siteUrl/?filter=latest" else "$siteUrl/page/$page/?filter=latest"
        return GET(url, headers)
    }

    override fun latestUpdatesParse(response: Response): AnimesPage = parseCatalog(response)

    override fun searchAnimeRequest(page: Int, query: String, filters: AnimeFilterList): Request {
        val base = if (page <= 1) "$siteUrl/" else "$siteUrl/page/$page/"
        val url = base.toHttpUrl().newBuilder()
            .addQueryParameter("s", query.trim())
            .build()
            .toString()
        return GET(url, headers)
    }

    override fun searchAnimeParse(response: Response): AnimesPage {
        val q = response.request.url.queryParameter("s")
        return parseCatalog(response, q)
    }

    override fun seasonListParse(response: Response): List<SAnime> = emptyList()

    override fun animeDetailsParse(response: Response): SAnime {
        val doc = response.toDocument()
        val origin = response.request.url.toString().toHttpUrl().let { "${it.scheme}://${it.host}" }

        val titleText = doc.selectFirst("h1.entry-title, h1, meta[itemprop=name], meta[property=og:title]")?.let { el ->
            if (el.tagName() == "meta") el.attr("content") else el.text()
        }?.trim()?.takeIf { it.isNotBlank() }
            ?: "Video"

        val descText = doc.selectFirst("meta[itemprop=description], meta[name=description]")
            ?.attr("content")
            ?.trim()

        val thumbRaw = doc.selectFirst("meta[itemprop=thumbnailUrl], meta[property=og:image]")
            ?.attr("content")
            ?.trim()

        val linkTags = doc.select(
            "#video-tabs a, .tags-list a, div.tags a, div.video-tags a, a[href*='/tag/'], a[href*='/category/']",
        ).mapNotNull { el ->
            val raw = el.attr("title").trim().ifBlank { el.text().trim() }
            raw.takeIf { it.isNotBlank() && !it.equals("Next", ignoreCase = true) }
        }

        val articleCategories = doc.selectFirst("article[id^=post-]")
            ?.classNames()
            ?.filter { it.startsWith("category-") }
            ?.map { it.removePrefix("category-").replace("-", " ").trim() }
            ?.filter { it.isNotBlank() }
            .orEmpty()

        val tagsList = (linkTags + articleCategories).distinct()

        return SAnime.create().apply {
            title = titleText
            description = descText
            thumbnail_url = resolveUrl(thumbRaw, origin)
            genre = tagsList.joinToString(", ").takeIf { it.isNotBlank() }
        }
    }

    override fun episodeListParse(response: Response): List<SEpisode> {
        val doc = response.toDocument()
        val pageUrl = response.request.url.toString()
        val epName = doc.selectFirst("h1.entry-title, h1, meta[itemprop=name]")?.let { el ->
            if (el.tagName() == "meta") el.attr("content") else el.text()
        }?.trim()?.takeIf { it.isNotBlank() }
            ?: "Video"
        return listOf(
            SEpisode.create().apply {
                setUrlWithoutDomain(pageUrl)
                name = epName
                episode_number = 1f
            },
        )
    }

    override fun hosterListParse(response: Response): List<Hoster> {
        val pageUrl = response.request.url.toString()
        val origin = pageUrl.toHttpUrl().let { "${it.scheme}://${it.host}" }
        val doc = response.toDocument()

        val embedRaw = doc.selectFirst("meta[itemprop=embedUrl]")?.attr("content")?.trim()?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst(".video-player iframe[src], .responsive-player iframe[src], iframe[src], iframe[data-src]")
                ?.let { el -> el.attr("abs:src").ifBlank { el.attr("data-src") } }
                ?.trim()
                ?.takeIf { it.isNotBlank() }

        val targetUrl = resolveUrl(embedRaw, origin) ?: return emptyList()
        val hostLabel = runCatching { targetUrl.toHttpUrl().host }.getOrNull()?.takeIf { it.isNotBlank() } ?: "Embed"
        return listOf(Hoster(targetUrl, hostLabel))
    }

    override fun videoListRequest(hoster: Hoster): Request {
        val reqHeaders = headersBuilder()
            .set("Referer", "$siteUrl/")
            .build()
        return GET(hoster.hosterUrl, reqHeaders)
    }

    override fun videoListParse(response: Response, hoster: Hoster): List<Video> {
        val body = response.body.string()
        val pageUrl = response.request.url.toString()
        val origin = pageUrl.toHttpUrl().let { "${it.scheme}://${it.host}" }
        val streamHeaders = headersBuilder()
            .set("Referer", "$siteUrl/")
            .set("Origin", origin)
            .build()

        val mediaMatches = Regex("""https?:\\?/\\?/[^\s"'<>\\]+?\.(?:m3u8|mp4)[^\s"'<>\\]*""")
            .findAll(body)
            .mapNotNull { match ->
                resolveUrl(match.value.replace("\\/", "/"), origin)
            }
            .distinct()
            .toList()

        if (mediaMatches.isNotEmpty()) {
            return mediaMatches.map { url ->
                val quality = if (url.contains(".m3u8", ignoreCase = true)) "HLS" else "MP4"
                Video(url = url, quality = quality, videoUrl = url, headers = streamHeaders)
            }
        }

        val nestedIframe = Jsoup.parse(body, pageUrl)
            .selectFirst("iframe[src], iframe[data-src]")
            ?.let { el -> el.attr("abs:src").ifBlank { el.attr("data-src") } }
            ?.let { resolveUrl(it, origin) }

        return if (!nestedIframe.isNullOrBlank()) {
            listOf(Video(url = nestedIframe, quality = "Embed", videoUrl = nestedIframe, headers = streamHeaders))
        } else {
            emptyList()
        }
    }
}
