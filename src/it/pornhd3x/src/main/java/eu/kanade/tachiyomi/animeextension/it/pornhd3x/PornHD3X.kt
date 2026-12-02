package eu.kanade.tachiyomi.animeextension.it.pornhd3x

import eu.kanade.tachiyomi.annotations.Source
import eu.kanade.tachiyomi.animeserver.models.Hoster
import eu.kanade.tachiyomi.animeserver.models.Video
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.source.model.AnimeFilterList
import eu.kanade.tachiyomi.source.model.SAnime
import eu.kanade.tachiyomi.source.model.SEpisode
import eu.kanade.tachiyomi.source.online.ParsedAnimeHttpSource
import okhttp3.Headers
import okhttp3.Request
import okhttp3.Response
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

@Source
class PornHD3X : ParsedAnimeHttpSource() {

    override val name = "PornHD3X"
    override val baseUrl = "https://okxxx.cam"
    override val lang = "it"
    override val supportsLatest = true

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .add("Referer", "$baseUrl/")

    // --- CATALOGO / RICERCA ---

    override fun popularAnimeRequest(page: Int): Request {
        val url = if (page <= 1) "$baseUrl/" else "$baseUrl/page/$page/"
        return GET(url, headers)
    }

    override fun popularAnimeSelector(): String = "article.thumb-block.video-preview-item"

    override fun popularAnimeFromElement(element: Element): SAnime = SAnime.create().apply {
        val linkEl = element.selectFirst("a[href]")
        setUrlWithoutDomain(linkEl?.attr("abs:href") ?: "")

        val rawTitle = linkEl?.attr("title")?.takeIf { it.isNotBlank() }
            ?: linkEl?.text()?.takeIf { it.isNotBlank() }
            ?: element.selectFirst("h2, h3, .title")?.text()
            ?: "Video"
        title = rawTitle.trim()

        val thumb = element.attr("data-main-thumb").takeIf { it.isNotBlank() }
            ?: element.selectFirst("img")?.let { img ->
                img.attr("data-src").ifBlank { img.attr("src") }
            }
        thumbnail_url = thumb?.trim()
    }

    override fun popularAnimeNextPageSelector(): String = ".pagination a.next, .pagination a:contains(Next), .pagination a:contains(Last)"

    override fun latestUpdatesRequest(page: Int): Request = popularAnimeRequest(page)
    override fun latestUpdatesSelector(): String = popularAnimeSelector()
    override fun latestUpdatesFromElement(element: Element): SAnime = popularAnimeFromElement(element)
    override fun latestUpdatesNextPageSelector(): String = popularAnimeNextPageSelector()

    override fun searchAnimeRequest(page: Int, query: String, filters: AnimeFilterList): Request {
        val encoded = query.trim().replace(" ", "+")
        val url = if (page <= 1) {
            "$baseUrl/?s=$encoded"
        } else {
            "$baseUrl/page/$page/?s=$encoded"
        }
        return GET(url, headers)
    }

    override fun searchAnimeSelector(): String = popularAnimeSelector()
    override fun searchAnimeFromElement(element: Element): SAnime = popularAnimeFromElement(element)
    override fun searchAnimeNextPageSelector(): String = popularAnimeNextPageSelector()

    // --- "EPISODIO" UNICO (PAGINA VIDEO) ---

    override fun episodeListParse(response: Response): List<SEpisode> {
        val doc = response.asJsoup()
        val videoUrl = response.request.url.toString()
        val episode = SEpisode.create().apply {
            setUrlWithoutDomain(videoUrl)
            name = doc.selectFirst("h1")?.text()?.trim()?.takeIf { it.isNotBlank() } ?: "Video"
            episode_number = 1f
        }
        return listOf(episode)
    }

    override fun episodeListSelector(): String = throw UnsupportedOperationException()
    override fun episodeFromElement(element: Element): SEpisode = throw UnsupportedOperationException()

    // --- DETTAGLI ---

    override fun animeDetailsParse(document: Document): SAnime = SAnime.create().apply {
        title = document.selectFirst("h1")?.text()?.trim() ?: title
        description = document.selectFirst("meta[itemprop=description]")?.attr("content")?.trim()
        thumbnail_url = document.selectFirst("meta[itemprop=thumbnailUrl]")?.attr("content")?.trim()
            ?: thumbnail_url
    }

    // --- ESTRAZIONE HOSTER & STREAM (.m3u8) ---

    override fun fetchHosterList(episode: SEpisode): List<Hoster> {
        val pageUrl = if (episode.url.startsWith("http")) episode.url else "$baseUrl${episode.url}"
        val doc = client.newCall(GET(pageUrl, headers)).execute().asJsoup()

        val embedUrl = doc.selectFirst("meta[itemprop=embedUrl]")?.attr("content")?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst(".video-player iframe[src]")?.attr("abs:src")?.trim()
            ?: return emptyList()

        return listOf(Hoster(embedUrl, "VidoDown"))
    }

    override fun fetchVideoList(hoster: Hoster): List<Video> {
        val embedHeaders = headersBuilder()
            .set("Referer", "$baseUrl/")
            .build()

        val embedHtml = client.newCall(GET(hoster.hosterUrl, embedHeaders))
            .execute()
            .body
            .string()

        val m3u8Regex = Regex("""https?:\\?/\\?/[^\s"'<>\\]+?\.m3u8[^\s"'<>\\]*""")
        val rawMatch = m3u8Regex.find(embedHtml)?.value ?: return emptyList()
        val streamUrl = rawMatch.replace("\\/", "/")

        val streamHeaders = Headers.Builder()
            .add("Referer", "https://cdn.vidodown.site/")
            .add("Origin", "https://cdn.vidodown.site")
            .build()

        return listOf(
            Video(
                url = streamUrl,
                quality = "HLS",
                videoUrl = streamUrl,
                headers = streamHeaders,
            ),
        )
    }
}
