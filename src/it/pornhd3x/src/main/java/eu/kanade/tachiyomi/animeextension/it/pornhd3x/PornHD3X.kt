package eu.kanade.tachiyomi.animeextension.it.pornhd3x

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
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.security.MessageDigest

@Source
abstract class PornHD3X : AnimeHttpSource() {

    private val siteUrl = "https://www9.pornhd3x.tv"

    override val baseUrl: String
        get() = siteUrl

    private val tokenSaltSource =
        "n1sqcua67bcq9826avrbi6m49vd7shxkn985mhodk06twz87wwxtp3dqiicks2dfyud213k6ygiomq01s94e4tr9v0k887bkyud213k6ygiomq01s94e4tr9v0k887bkqocxzw39esdyfhvtkpzq9n4e7at4kc6k8sxom08bl4dukp16h09oplu7zov4m5f8"

    private val signSalt = "98126avrbi6m49vd7shxkn985"

    private val defaultUserAgent =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    override val supportsLatest: Boolean = true

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .add("Referer", "$siteUrl/")
        .add("User-Agent", defaultUserAgent)

    private fun Response.toDocument(): Document = Jsoup.parse(body.string(), request.url.toString())

    private fun cleanThumbUrl(raw: String?, origin: String): String? {
        val value = raw?.trim()?.takeIf { it.isNotBlank() } ?: return null
        return when {
            value.startsWith("http://") || value.startsWith("https://") -> value
            value.startsWith("//") -> "https:$value"
            value.startsWith("/") -> "${origin.trimEnd('/')}$value"
            else -> "${origin.trimEnd('/')}/$value"
        }
    }

    private fun extractBackgroundImage(style: String?): String? {
        if (style.isNullOrBlank()) return null
        val match = Regex("""url\(['"]?([^'")]+)['"]?\)""").find(style)
        return match?.groupValues?.getOrNull(1)?.trim()
    }

    private fun parseVideoPage(response: Response, searchQuery: String? = null): AnimesPage {
        val doc = response.toDocument()
        val origin = response.request.url.toString().toHttpUrl().let { "${it.scheme}://${it.host}" }

        // Seleziona solo le card video (esclude eventuali link menu con classe ml-item)
        val elements = doc.select("div.ml-item, .movies-list .ml-item, article.thumb-block.video-preview-item")
            .filter { el -> el.selectFirst("a[href*=/movies/]") != null }

        var entries = elements.map { element -> animeFromElement(element, origin) }
            .filter { it.url.isNotBlank() }

        if (!searchQuery.isNullOrBlank()) {
            val tokens = searchQuery.trim().lowercase().split(Regex("\\s+")).filter { it.isNotBlank() }
            val filtered = entries.filter { anime ->
                val hay = anime.title.lowercase()
                tokens.all { tok -> hay.contains(tok) }
            }
            if (filtered.isNotEmpty()) {
                entries = filtered
            }
        }

        val hasNextPage = doc.selectFirst(
            ".pagination a[data-ci-pagination-page], .pagination a.next, .pagination li.active + li a, .pagination a:contains(Next), .pagination a:contains(»)",
        ) != null

        return AnimesPage(entries, hasNextPage)
    }

    private fun animeFromElement(element: Element, origin: String): SAnime = SAnime.create().apply {
        val linkEl = element.selectFirst("a[href*=/movies/], a.ml-mask[href], a[href]")
        val absHref = linkEl?.attr("abs:href")?.takeIf { it.isNotBlank() }
            ?: linkEl?.attr("href")?.let { cleanThumbUrl(it, origin) }
            ?: ""
        setUrlWithoutDomain(absHref)

        val rawTitle = element.selectFirst(".mli-info h2, h2, h3, .title")?.text()?.takeIf { it.isNotBlank() }
            ?: linkEl?.attr("title")?.takeIf { it.isNotBlank() }
            ?: linkEl?.text()?.takeIf { it.isNotBlank() }
            ?: "Video"
        title = rawTitle.trim()

        val thumb = element.selectFirst("img")?.let { img ->
            img.attr("data-original").ifBlank {
                img.attr("data-src").ifBlank { img.attr("src") }
            }
        } ?: element.attr("data-main-thumb").takeIf { it.isNotBlank() }

        thumbnail_url = cleanThumbUrl(thumb, origin)
    }

    // --- CATALOGO / RICERCA ---

    override fun popularAnimeRequest(page: Int): Request {
        val url = if (page <= 1) "$siteUrl/" else "$siteUrl/page-$page"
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
            "$siteUrl/page-$page?s=$encoded"
        }
        return GET(url, headers)
    }

    override fun searchAnimeParse(response: Response): AnimesPage {
        val query = response.request.url.queryParameter("s")
        return parseVideoPage(response, query)
    }

    override fun seasonListParse(response: Response): List<SAnime> = emptyList()

    // --- "EPISODIO" UNICO (PAGINA VIDEO) ---

    override fun episodeListParse(response: Response): List<SEpisode> {
        val doc = response.toDocument()
        val videoUrl = response.request.url.toString()
        val episodeTitle = doc.selectFirst("div.mvic-desc h3, h1")?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("title")?.text()?.substringBefore(" - ")?.trim()?.takeIf { it.isNotBlank() }
            ?: "Video"

        val episode = SEpisode.create().apply {
            setUrlWithoutDomain(videoUrl)
            name = episodeTitle
            episode_number = 1f
        }
        return listOf(episode)
    }

    // --- DETTAGLI ---

    override fun animeDetailsParse(response: Response): SAnime {
        val doc = response.toDocument()
        val origin = response.request.url.toString().toHttpUrl().let { "${it.scheme}://${it.host}" }

        val rawTitle = doc.selectFirst("div.mvic-desc h3, h1")?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim()?.takeIf { it.isNotBlank() }
            ?: "Video"

        val desc = doc.selectFirst("div.mvic-desc div.desc")?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("meta[itemprop=description], meta[name=description]")?.attr("content")?.trim()

        val rawThumb = extractBackgroundImage(doc.selectFirst("div.mvic-thumb")?.attr("style"))
            ?: doc.selectFirst("meta[property=og:image], meta[itemprop=thumbnailUrl]")?.attr("content")

        return SAnime.create().apply {
            title = rawTitle
            description = desc
            thumbnail_url = cleanThumbUrl(rawThumb, origin)
        }
    }

    // --- ESTRAZIONE HOSTER & STREAM (.m3u8) ---

    override fun hosterListParse(response: Response): List<Hoster> {
        val pageUrl = response.request.url.toString()
        val httpUrl = pageUrl.toHttpUrl()
        val origin = "${httpUrl.scheme}://${httpUrl.host}"
        val doc = response.toDocument()

        val episodeId = doc.selectFirst("input[type=hidden][value], #uuid[value], #list-eps a[episode-id]")
            ?.attr("value")?.ifBlank {
                doc.selectFirst("#list-eps a[episode-id]")?.attr("episode-id")
            }?.trim()?.takeIf { it.isNotBlank() }
            ?: Regex("""id:\s*["']([^"']+)["']""").find(doc.html())?.groupValues?.getOrNull(1)?.trim()
            ?: return emptyList()

        val serverButtons = doc.select("#list-eps a[onclick]")
        val hosters = mutableListOf<Hoster>()

        if (serverButtons.isNotEmpty()) {
            serverButtons.forEachIndexed { idx, el ->
                val onclick = el.attr("onclick")
                val svMatch = Regex("""loadEpisode\(\s*(\d+)""").find(onclick)
                val sv = svMatch?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 8
                val serverLabel = el.parent()?.parent()?.selectFirst(".les-title strong")?.text()?.trim()
                    ?.takeIf { it.isNotBlank() }
                    ?: el.attr("title").takeIf { it.isNotBlank() }
                    ?: "Server $sv (#${idx + 1})"

                val payload = JSONObject().apply {
                    put("origin", origin)
                    put("referer", pageUrl)
                    put("episodeId", episodeId)
                    put("server", sv)
                }.toString()

                hosters.add(Hoster(payload, serverLabel))
            }
        } else {
            val payload = JSONObject().apply {
                put("origin", origin)
                put("referer", pageUrl)
                put("episodeId", episodeId)
                put("server", 8)
            }.toString()
            hosters.add(Hoster(payload, "Server 8"))
        }

        return hosters
    }

    override fun videoListRequest(hoster: Hoster): Request {
        val meta = runCatching { JSONObject(hoster.hosterUrl) }.getOrNull()
        val referer = meta?.optString("referer")?.takeIf { it.isNotBlank() } ?: "$siteUrl/"
        return GET(referer, headers)
    }

    override fun videoListParse(response: Response, hoster: Hoster): List<Video> {
        val rawBody = runCatching { response.body.string() }.getOrDefault("")
        val meta = runCatching { JSONObject(hoster.hosterUrl) }.getOrNull()
        val origin = meta?.optString("origin")?.takeIf { it.isNotBlank() } ?: siteUrl
        val referer = meta?.optString("referer")?.takeIf { it.isNotBlank() } ?: "$origin/"
        val episodeId = meta?.optString("episodeId")?.takeIf { it.isNotBlank() }
        val server = meta?.optInt("server", 8) ?: 8

        val ajaxHeadersBuilder = Headers.Builder()
            .add("User-Agent", defaultUserAgent)
            .add("Referer", referer)
            .add("X-Requested-With", "XMLHttpRequest")

        if (episodeId != null && server in listOf(12, 13, 14, 15)) {
            val embedEndpoint = "$origin/ajax/load_embed/$episodeId"
            val embedResp = client.newCall(GET(embedEndpoint, ajaxHeadersBuilder.build())).execute()
            val embedBody = embedResp.body.string()
            val embedUrl = runCatching {
                JSONObject(embedBody).optString("embed_url").takeIf { it.isNotBlank() }
            }.getOrNull() ?: Regex("""https?:\\?/\\?/[^\s"'<>\\]+""").find(embedBody)?.value?.replace("\\/", "/")

            if (!embedUrl.isNullOrBlank()) {
                return extractStreamsFromText(embedBody, embedUrl, ajaxHeadersBuilder.build())
            }
        }

        if (episodeId != null) {
            val token = randomToken()
            val signature = md5("$episodeId$token$signSalt")
            val cookieName = buildTokenCookieName(episodeId)
            val sourcesUrl = "$origin/ajax/get_sources/$episodeId/$signature?count=1&mobile=true"

            val sourcesHeaders = ajaxHeadersBuilder
                .add("Cookie", "$cookieName=$token")
                .build()

            val sourcesResp = client.newCall(GET(sourcesUrl, sourcesHeaders)).execute()
            val sourcesBody = sourcesResp.body.string()
            val videos = parsePlaylistResponse(sourcesBody, referer)
            if (videos.isNotEmpty()) return videos
        }

        return extractStreamsFromText(rawBody, referer, ajaxHeadersBuilder.build())
    }

    private fun buildTokenCookieName(episodeId: String): String {
        val prefix = tokenSaltSource.substring(13, 37)
        val suffix = tokenSaltSource.substring(40, 64)
        return "$prefix$episodeId$suffix"
    }

    private fun parsePlaylistResponse(jsonStr: String, referer: String): List<Video> {
        val root = runCatching { JSONObject(jsonStr) }.getOrNull() ?: return emptyList()
        val playlistRaw = root.opt("playlist") ?: return emptyList()
        val videos = mutableListOf<Video>()

        val streamHeaders = Headers.Builder()
            .add("User-Agent", defaultUserAgent)
            .add("Referer", referer)
            .build()

        fun addStream(rawUrl: String, label: String) {
            val cleanUrl = rawUrl.replace("\\/", "/").trim()
            if (cleanUrl.startsWith("http://") || cleanUrl.startsWith("https://") || cleanUrl.startsWith("//")) {
                val fullUrl = if (cleanUrl.startsWith("//")) "https:$cleanUrl" else cleanUrl
                val resolvedLabel = label.trim().ifBlank {
                    if (fullUrl.contains(".m3u8", ignoreCase = true)) "HLS" else "MP4"
                }
                videos.add(Video(fullUrl, resolvedLabel, fullUrl, headers = streamHeaders))
            }
        }

        fun collectFromPlaylistItem(item: Any?, defaultLabel: String = "") {
            when (item) {
                is String -> {
                    val parsed = runCatching { JSONTokener(item).nextValue() }.getOrNull()
                    if (parsed != null && parsed !== item) {
                        collectFromPlaylistItem(parsed, defaultLabel)
                    } else {
                        addStream(item, defaultLabel)
                    }
                }
                is JSONArray -> {
                    for (i in 0 until item.length()) {
                        collectFromPlaylistItem(item.opt(i), defaultLabel)
                    }
                }
                is JSONObject -> {
                    val sourcesArr = item.optJSONArray("sources")
                    if (sourcesArr != null) {
                        for (i in 0 until sourcesArr.length()) {
                            val srcObj = sourcesArr.opt(i)
                            when (srcObj) {
                                is JSONObject -> {
                                    val fileUrl = srcObj.optString("file")
                                        .ifBlank { srcObj.optString("src") }
                                        .ifBlank { srcObj.optString("url") }
                                    val label = srcObj.optString("label")
                                        .ifBlank { srcObj.optString("quality") }
                                        .ifBlank { item.optString("label") }
                                        .ifBlank { defaultLabel }
                                    if (fileUrl.isNotBlank()) {
                                        addStream(fileUrl, label)
                                    }
                                }
                                is String -> addStream(srcObj, defaultLabel)
                            }
                        }
                    }

                    val directUrl = item.optString("file")
                        .ifBlank { item.optString("src") }
                        .ifBlank { item.optString("url") }
                    val label = item.optString("label")
                        .ifBlank { item.optString("quality") }
                        .ifBlank { defaultLabel }
                    if (directUrl.isNotBlank()) {
                        addStream(directUrl, label)
                    }
                }
            }
        }

        collectFromPlaylistItem(playlistRaw)
        return videos.distinctBy { it.videoUrl }
    }

    private fun extractStreamsFromText(text: String, referer: String, baseHeaders: Headers): List<Video> {
        val regex = Regex("""https?:\\?/\\?/[^\s"'<>\\]+?\.(?:m3u8|mp4)[^\s"'<>\\]*""")
        val matches = regex.findAll(text)
            .map { it.value.replace("\\/", "/").let { u -> if (u.startsWith("//")) "https:$u" else u } }
            .distinct()
            .toList()

        val streamHeaders = baseHeaders.newBuilder()
            .set("Referer", referer)
            .build()

        return matches.map { url ->
            val quality = if (url.contains(".m3u8", ignoreCase = true)) "HLS" else "MP4"
            Video(url = url, quality = quality, videoUrl = url, headers = streamHeaders)
        }
    }

    private fun randomToken(): String {
        val chars = "abcdefghijklmnopqrstuvwxyz0123456789"
        return (1..6).map { chars.random() }.joinToString("")
    }

    private fun md5(input: String): String {
        val bytes = MessageDigest.getInstance("MD5").digest(input.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
