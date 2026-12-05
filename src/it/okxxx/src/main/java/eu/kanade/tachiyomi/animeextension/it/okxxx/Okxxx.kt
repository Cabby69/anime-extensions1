package eu.kanade.tachiyomi.animeextension.it.okxxx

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
import okhttp3.Request
import okhttp3.Response
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

@Source
abstract class Okxxx : AnimeHttpSource() {

    override val name: String = "Okxxx"

    private val siteUrl = "https://okxxx.cam"

    override val supportsLatest: Boolean = true

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .add("Referer", "$siteUrl/")

    private fun Response.toDocument(): Document = Jsoup.parse(body.string(), request.url.toString())

    private fun parseVideoPage(response: Response): AnimesPage {
        val doc = response.toDocument()
        val elements = doc.select("article.thumb-block.video-preview-item")
        val entries = elements.map { element -> animeFromElement(element) }
        val hasNextPage = doc.selectFirst(".pagination a.next, .pagination a:contains(Next), .pagination a:contains(Last)") != null
        return AnimesPage(entries, hasNextPage)
    }

    private fun animeFromElement(element: Element): SAnime = SAnime.create().apply {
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
        val tagsList = doc.select(`div.video-tags div.tags-list a.label`)
            .mapNotNull { el -> el.attr(`title`).trim().ifBlank { el.text().trim() }.takeIf { it.isNotBlank() } }
            .distinct()
        thumbnail_url = thumb?.trim()
        genre = tagsList.joinToString(`, `).takeIf { it.isNotBlank() }
    }

    // --- CATALOGO / RICERCA ---

    override fun popularAnimeRequest(page: Int): Request {
        val url = if (page <= 1) "$siteUrl/" else "$siteUrl/page/$page/"
        return GET(url, headers)
    }

    override fun popularAnimeParse(response: Response): AnimesPage = parseVideoPage(response)

    override fun latestUpdatesRequest(page: Int): Request = popularAnimeRequest(page)

    override fun latestUpdatesParse(response: Response): AnimesPage = parseVideoPage(response)

    override fun searchAnimeRequest(page: Int, query: String, filters: AnimeFilterList): Request {
        val encoded = query.trim().replace(" ", "+")
        val url = if (page <= 1) {
            "$siteUrl/?s=$encoded"
        } else {
            "$siteUrl/page/$page/?s=$encoded"
        }
        return GET(url, headers)
    }

    override fun searchAnimeParse(response: Response): AnimesPage = parseVideoPage(response)

    override fun seasonListParse(response: Response): List<SAnime> = emptyList()

    // --- "EPISODIO" UNICO (PAGINA VIDEO) ---

    override fun episodeListParse(response: Response): List<SEpisode> {
        val doc = response.toDocument()
        val videoUrl = response.request.url.toString()
        val episode = SEpisode.create().apply {
            setUrlWithoutDomain(videoUrl)
            name = doc.selectFirst("h1")?.text()?.trim()?.takeIf { it.isNotBlank() } ?: "Video"
            episode_number = 1f
        }
        return listOf(episode)
    }

    // --- DETTAGLI ---

    override fun animeDetailsParse(response: Response): SAnime {
        val doc = response.toDocument()
        return SAnime.create().apply {
            title = doc.selectFirst("h1")?.text()?.trim() ?: "Video"
            description = doc.selectFirst("meta[itemprop=description]")?.attr("content")?.trim()
            val tagsList = doc.select(`div.video-tags div.tags-list a.label`)
                .mapNotNull { el -> el.attr(`title`).trim().ifBlank { el.text().trim() }.takeIf { it.isNotBlank() } }
                .distinct()
            thumbnail_url = doc.selectFirst("meta[itemprop=thumbnailUrl]")?.attr("content")?.trim()
            genre = tagsList.joinToString(`, `).takeIf { it.isNotBlank() }
        }
    }

    // --- ESTRAZIONE HOSTER & STREAM (.m3u8) ---

    override fun hosterListParse(response: Response): List<Hoster> {
        val doc = response.toDocument()
        val embedUrl = doc.selectFirst("meta[itemprop=embedUrl]")?.attr("content")?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst(".video-player iframe[src]")?.attr("abs:src")?.trim()
            ?: return emptyList()

        return listOf(Hoster(embedUrl, "VidoDown"))
    }

    override fun videoListParse(response: Response, hoster: Hoster): List<Video> {
        val embedHtml = response.body.string()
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
