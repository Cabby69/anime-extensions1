package eu.kanade.tachiyomi.animeextension.it.pornhd3x

import android.util.Log
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.Hoster
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.network.GET
import keiyoushi.annotation.Source
import okhttp3.Cookie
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

    private val dbgTag = "PornHD3X_DBG"

    private val siteUrl = "https://www9.pornhd3x.tv"

    override val baseUrl: String
        get() = siteUrl

    override val supportsLatest: Boolean = true

    private val tokenSaltSource =
        "n1sqcua67bcq9826avrbi6m49vd7shxkn985mhodk06twz87wwxtp3dqiicks2dfyud213k6ygiomq01s94e4tr9v0k887bkyud213k6ygiomq01s94e4tr9v0k887bkqocxzw39esdyfhvtkpzq9n4e7at4kc6k8sxom08bl4dukp16h09oplu7zov4m5f8"

    private val signSalt = "98126avrbi6m49vd7shxkn985"

    private val defaultUserAgent =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private val unwantedMediaRegex = Regex(
        """(?i)(?:^|[^a-z0-9])(trailer|preview|sample|teaser|promo|banner|vidthumb)(?:[^a-z0-9]|$)""",
    )

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Referer", "$siteUrl/")
        .set("User-Agent", defaultUserAgent)

    private fun Response.toDocument(): Document = Jsoup.parse(body.string(), request.url.toString())

    private fun isUnwantedMediaUrl(url: String): Boolean = unwantedMediaRegex.containsMatchIn(url)

    private fun resolveUrl(raw: String?, origin: String): String? {
        val value = raw?.trim()?.takeIf { it.isNotBlank() } ?: return null
        return when {
            value.startsWith("http://") || value.startsWith("https://") -> value
            value.startsWith("//") -> "https:$value"
            value.startsWith("/") -> "${origin.trimEnd('/')}$value"
            else -> "${origin.trimEnd('/')}/$value"
        }
    }

    private fun extractBackgroundUrl(style: String?): String? {
        if (style.isNullOrBlank()) return null
        return Regex("""url\(['"]?([^'")]+)['"]?\)""")
            .find(style)
            ?.groupValues
            ?.getOrNull(1)
            ?.trim()
    }

    // --- CATALOGO & RICERCA ---

    override fun popularAnimeRequest(page: Int): Request {
        val url = if (page <= 1) "$siteUrl/" else "$siteUrl/page-$page"
        return GET(url, headers)
    }

    override fun popularAnimeParse(response: Response): AnimesPage = parseCatalogPage(response)

    override fun latestUpdatesRequest(page: Int): Request = popularAnimeRequest(page)

    override fun latestUpdatesParse(response: Response): AnimesPage = parseCatalogPage(response)

    override fun searchAnimeRequest(page: Int, query: String, filters: AnimeFilterList): Request {
        val base = if (page <= 1) "$siteUrl/" else "$siteUrl/page-$page"
        val url = base.toHttpUrl().newBuilder()
            .addQueryParameter("s", query.trim())
            .build()
            .toString()
        return GET(url, headers)
    }

    override fun searchAnimeParse(response: Response): AnimesPage {
        val query = response.request.url.queryParameter("s")
        return parseCatalogPage(response, query)
    }

    override fun seasonListParse(response: Response): List<SAnime> = emptyList()

    private fun parseCatalogPage(response: Response, searchQuery: String? = null): AnimesPage {
        val doc = response.toDocument()
        val origin = response.request.url.toString().toHttpUrl().let { "${it.scheme}://${it.host}" }

        val cards = doc.select(".movies-list .ml-item, div.ml-item")
            .filter { it.selectFirst("a[href*=/movies/]") != null }

        var items = cards.mapNotNull { card -> animeFromCard(card, origin) }

        if (!searchQuery.isNullOrBlank()) {
            val terms = searchQuery.trim().lowercase().split(Regex("\\s+")).filter { it.isNotBlank() }
            val filtered = items.filter { anime ->
                val titleLower = anime.title.lowercase()
                terms.all { titleLower.contains(it) }
            }
            if (filtered.isNotEmpty()) {
                items = filtered
            }
        }

        val hasNext = doc.selectFirst(
            ".pagination a[data-ci-pagination-page], .pagination a.next, .pagination li.active + li a, .pagination a:contains(Next), .pagination a:contains(»)",
        ) != null

        return AnimesPage(items, hasNext)
    }

    private fun animeFromCard(card: Element, origin: String): SAnime? {
        val link = card.selectFirst("a[href*=/movies/], a.ml-mask[href], a[href]") ?: return null
        val href = link.attr("abs:href").takeIf { it.isNotBlank() }
            ?: resolveUrl(link.attr("href"), origin)
            ?: return null

        val titleText = card.selectFirst(".mli-info h2, h2, h3, .title")?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: link.attr("title").trim().takeIf { it.isNotBlank() }
            ?: link.text().trim().takeIf { it.isNotBlank() }
            ?: "Video"

        val thumbRaw = card.selectFirst("img")?.let { img ->
            img.attr("data-original").ifBlank {
                img.attr("data-src").ifBlank { img.attr("src") }
            }
        } ?: card.attr("data-main-thumb").takeIf { it.isNotBlank() }

        return SAnime.create().apply {
            setUrlWithoutDomain(href)
            title = titleText
            thumbnail_url = resolveUrl(thumbRaw, origin)
        }
    }

    // --- DETTAGLI & EPISODIO UNICO ---

    override fun animeDetailsParse(response: Response): SAnime {
        val doc = response.toDocument()
        val origin = response.request.url.toString().toHttpUrl().let { "${it.scheme}://${it.host}" }

        val titleText = doc.selectFirst("div.mvic-desc h3, h1")?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim()?.takeIf { it.isNotBlank() }
            ?: "Video"

        val descText = doc.selectFirst("div.mvic-desc div.desc")?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("meta[itemprop=description], meta[name=description]")?.attr("content")?.trim()

        val thumbRaw = extractBackgroundUrl(doc.selectFirst("div.mvic-thumb")?.attr("style"))
            ?: doc.selectFirst("meta[property=og:image], meta[itemprop=thumbnailUrl]")?.attr("content")

        return SAnime.create().apply {
            title = titleText
            description = descText
            thumbnail_url = resolveUrl(thumbRaw, origin)
        }
    }

    override fun episodeListParse(response: Response): List<SEpisode> {
        val doc = response.toDocument()
        val pageUrl = response.request.url.toString()
        val epName = doc.selectFirst("div.mvic-desc h3, h1")?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("title")?.text()?.substringBefore(" - ")?.trim()?.takeIf { it.isNotBlank() }
            ?: "Video"

        Log.d(dbgTag, "episodeListParse pageUrl=$pageUrl epName=$epName")

        return listOf(
            SEpisode.create().apply {
                setUrlWithoutDomain(pageUrl)
                name = epName
                episode_number = 1f
            },
        )
    }

    // --- HOSTER & STREAM ---

    override fun hosterListParse(response: Response): List<Hoster> {
        val pageUrl = response.request.url.toString()
        val httpUrl = pageUrl.toHttpUrl()
        val origin = "${httpUrl.scheme}://${httpUrl.host}"
        val doc = response.toDocument()
        val rawHtml = doc.outerHtml()

        val buttons = doc.select("a[episode-id], a[onclick*=loadEpisode]")
        Log.d(dbgTag, "hosterListParse url=$pageUrl buttonsFound=${buttons.size} htmlLen=${rawHtml.length}")

        val seenKeys = mutableSetOf<String>()
        val hosters = mutableListOf<Hoster>()

        buttons.forEachIndexed { index, btn ->
            val onclick = btn.attr("onclick")
            val onclickMatch = Regex("""loadEpisode\(\s*(\d+)\s*,\s*["']?([^"')\s,]+)["']?\s*\)""")
                .find(onclick)

            val epId = btn.attr("episode-id").trim().ifBlank {
                onclickMatch?.groupValues?.getOrNull(2)?.trim().orEmpty()
            }
            if (epId.isBlank()) return@forEachIndexed

            val sv = btn.attr("data-sv").trim().toIntOrNull()
                ?: onclickMatch?.groupValues?.getOrNull(1)?.toIntOrNull()
                ?: 8

            val dedupKey = "$epId:$sv"
            if (!seenKeys.add(dedupKey)) return@forEachIndexed

            val serverBlockTitle = btn.parents()
                .firstOrNull { it.hasClass("le-server") }
                ?.selectFirst(".les-title strong")
                ?.text()
                ?.trim()
                ?.takeIf { it.isNotBlank() }

            val qualityText = btn.text().trim().takeIf { it.isNotBlank() }
            val label = when {
                serverBlockTitle != null && qualityText != null -> "$serverBlockTitle ($qualityText)"
                serverBlockTitle != null -> serverBlockTitle
                qualityText != null -> qualityText
                else -> "Server $sv (#${index + 1})"
            }

            val payload = JSONObject().apply {
                put("origin", origin)
                put("referer", pageUrl)
                put("episodeId", epId)
                put("server", sv)
            }.toString()

            hosters.add(Hoster(payload, label))
        }

        if (hosters.isNotEmpty()) {
            Log.d(dbgTag, "hosterListParse returning ${hosters.size} unique hosters")
            return hosters
        }

        val extractedId = Regex("""var\s+movie\s*=\s*\{[^}]*\bid\s*:\s*["']([A-Za-z0-9_-]+)["']|episode-id=["']([A-Za-z0-9_-]+)["']|loadEpisode\(\s*\d+\s*,\s*["']?([A-Za-z0-9_-]+)["']?\s*\)""")
            .find(rawHtml)
            ?.let { m ->
                m.groupValues.getOrNull(1)?.takeIf { it.isNotBlank() }
                    ?: m.groupValues.getOrNull(2)?.takeIf { it.isNotBlank() }
                    ?: m.groupValues.getOrNull(3)?.takeIf { it.isNotBlank() }
            }

        Log.d(dbgTag, "hosterListParse fallback extractedId=$extractedId")

        val fallbackPayload = JSONObject().apply {
            put("origin", origin)
            put("referer", pageUrl)
            if (!extractedId.isNullOrBlank()) put("episodeId", extractedId)
            put("server", 8)
        }.toString()

        return listOf(Hoster(fallbackPayload, "Stream"))
    }

    override fun videoListRequest(hoster: Hoster): Request {
        val meta = runCatching { JSONObject(hoster.hosterUrl) }.getOrNull()
        val referer = meta?.optString("referer")?.takeIf { it.isNotBlank() } ?: "$siteUrl/"
        Log.d(dbgTag, "videoListRequest hosterUrl=${hoster.hosterUrl}")
        val reqHeaders = headersBuilder()
            .set("Referer", referer)
            .build()
        return GET(referer, reqHeaders)
    }

    override fun videoListParse(response: Response, hoster: Hoster): List<Video> {
        val pageHtml = runCatching { response.body.string() }.getOrDefault("")
        val meta = runCatching { JSONObject(hoster.hosterUrl) }.getOrNull()
        val origin = meta?.optString("origin")?.takeIf { it.isNotBlank() } ?: siteUrl
        val referer = meta?.optString("referer")?.takeIf { it.isNotBlank() } ?: "$origin/"
        val episodeId = meta?.optString("episodeId")?.takeIf { it.isNotBlank() }
        val server = meta?.optInt("server", 8) ?: 8

        Log.d(dbgTag, "videoListParse episodeId=$episodeId server=$server htmlLen=${pageHtml.length}")

        val ajaxHeaders = headersBuilder()
            .set("Referer", referer)
            .set("Origin", origin)
            .set("User-Agent", defaultUserAgent)
            .set("X-Requested-With", "XMLHttpRequest")
            .set("Accept", "application/json, text/javascript, */*; q=0.01")
            .build()

        if (episodeId != null && server in listOf(12, 13, 14, 15)) {
            val embedEndpoint = "$origin/ajax/load_embed/$episodeId"
            val embedJson = runCatching {
                client.newCall(GET(embedEndpoint, ajaxHeaders)).execute().body.string()
            }.getOrDefault("")

            Log.d(dbgTag, "load_embed url=$embedEndpoint len=${embedJson.length} raw=${embedJson.replace("\n", "\\n").take(300)}")

            val embedPlaylist = parsePlaylistJson(embedJson, referer, origin, allowUnwanted = false)
            if (embedPlaylist.isNotEmpty()) return embedPlaylist

            val rawEmbedUrl = runCatching {
                JSONObject(embedJson).optString("embed_url").takeIf { it.isNotBlank() }
            }.getOrNull() ?: Regex("""https?:\\?/\\?/[^\s"'<>\\]+""")
                .find(embedJson)
                ?.value
                ?.replace("\\/", "/")

            val resolvedEmbedUrl = resolveUrl(rawEmbedUrl, origin)
            if (!resolvedEmbedUrl.isNullOrBlank()) {
                val embedPageHeaders = headersBuilder()
                    .set("Referer", referer)
                    .set("User-Agent", defaultUserAgent)
                    .build()
                val embedPageHtml = runCatching {
                    client.newCall(GET(resolvedEmbedUrl, embedPageHeaders)).execute().body.string()
                }.getOrDefault("")

                val streams = extractMediaFromText(embedPageHtml, resolvedEmbedUrl, embedPageHeaders)
                if (streams.isNotEmpty()) return streams
            }
        }

        if (episodeId != null) {
            val token = randomToken()
            val signature = md5("$episodeId$token$signSalt")
            val cookieName = buildCookieName(episodeId)
            val sourcesUrlStr = "$origin/ajax/get_sources/$episodeId/$signature?count=1&mobile=false"
            val sourcesHttpUrl = sourcesUrlStr.toHttpUrl()

            val existingCookies = client.cookieJar.loadForRequest(sourcesHttpUrl)
            val dynamicCookie = Cookie.Builder()
                .name(cookieName)
                .value(token)
                .domain(sourcesHttpUrl.host)
                .path("/")
                .build()
            client.cookieJar.saveFromResponse(
                sourcesHttpUrl,
                existingCookies.filterNot { it.name == cookieName } + dynamicCookie,
            )

            val cookieHeaderValue = (existingCookies.filterNot { it.name == cookieName } + dynamicCookie)
                .joinToString("; ") { "${it.name}=${it.value}" }

            val sourcesHeaders = ajaxHeaders.newBuilder()
                .set("Cookie", cookieHeaderValue)
                .build()

            val sourcesJson = runCatching {
                client.newCall(GET(sourcesUrlStr, sourcesHeaders)).execute().body.string()
            }.getOrDefault("")

            val escapedBody = sourcesJson.replace("\n", "\\n").replace("\r", "\\r")
            Log.d(
                dbgTag,
                "get_sources url=$sourcesUrlStr token=$token sig=$signature cookie=$cookieName=$token len=${sourcesJson.length} raw='$escapedBody'",
            )

            val playlistVideos = parsePlaylistJson(sourcesJson, referer, origin, allowUnwanted = false)
            if (playlistVideos.isNotEmpty()) return playlistVideos
        }

        return extractMediaFromText(pageHtml, referer, ajaxHeaders)
    }

    private fun buildCookieName(episodeId: String): String {
        val prefix = tokenSaltSource.substring(13, 37)
        val suffix = tokenSaltSource.substring(40, 64)
        return "$prefix$episodeId$suffix"
    }

    private fun parsePlaylistJson(
        rawJson: String,
        referer: String,
        origin: String,
        allowUnwanted: Boolean = false,
    ): List<Video> {
        val root = runCatching { JSONObject(rawJson) }.getOrNull() ?: return emptyList()
        val playlist = root.opt("playlist") ?: return emptyList()
        val results = mutableListOf<Video>()

        val streamHeaders = headersBuilder()
            .set("Referer", referer)
            .set("Origin", origin)
            .set("User-Agent", defaultUserAgent)
            .build()

        fun addVideo(rawUrl: String, label: String) {
            val cleaned = rawUrl.replace("\\/", "/").trim()
            val resolved = resolveUrl(cleaned, siteUrl) ?: return
            if (!allowUnwanted && isUnwantedMediaUrl(resolved)) return
            val quality = label.trim().ifBlank {
                if (resolved.contains(".m3u8", ignoreCase = true)) "HLS" else "MP4"
            }
            results.add(Video(resolved, quality, resolved, headers = streamHeaders))
        }

        fun walk(node: Any?, fallbackLabel: String = "") {
            when (node) {
                is String -> {
                    val parsed = runCatching { JSONTokener(node).nextValue() }.getOrNull()
                    if (parsed != null && parsed !== node) {
                        walk(parsed, fallbackLabel)
                    } else {
                        addVideo(node, fallbackLabel)
                    }
                }
                is JSONArray -> {
                    for (i in 0 until node.length()) {
                        walk(node.opt(i), fallbackLabel)
                    }
                }
                is JSONObject -> {
                    val sources = node.optJSONArray("sources")
                    if (sources != null) {
                        for (i in 0 until sources.length()) {
                            when (val entry = sources.opt(i)) {
                                is JSONObject -> {
                                    val url = entry.optString("file")
                                        .ifBlank { entry.optString("src") }
                                        .ifBlank { entry.optString("url") }
                                    val lbl = entry.optString("label")
                                        .ifBlank { entry.optString("quality") }
                                        .ifBlank { node.optString("label") }
                                        .ifBlank { fallbackLabel }
                                    if (url.isNotBlank()) addVideo(url, lbl)
                                }
                                is String -> addVideo(entry, fallbackLabel)
                            }
                        }
                    }

                    val direct = node.optString("file")
                        .ifBlank { node.optString("src") }
                        .ifBlank { node.optString("url") }
                    val lbl = node.optString("label")
                        .ifBlank { node.optString("quality") }
                        .ifBlank { fallbackLabel }
                    if (direct.isNotBlank()) addVideo(direct, lbl)
                }
            }
        }

        walk(playlist)
        return results.distinctBy { it.videoUrl }
    }

    private fun extractMediaFromText(text: String, referer: String, baseHeaders: Headers): List<Video> {
        val streamHeaders = baseHeaders.newBuilder()
            .set("Referer", referer)
            .set("User-Agent", defaultUserAgent)
            .build()

        val mediaRegex = Regex("""https?:\\?/\\?/[^\s"'<>\\]+?\.(?:m3u8|mp4)[^\s"'<>\\]*""")
        val found = mediaRegex.findAll(text)
            .mapNotNull { match ->
                val cleaned = match.value.replace("\\/", "/")
                resolveUrl(cleaned, siteUrl)
            }
            .filterNot { isUnwantedMediaUrl(it) }
            .distinct()
            .map { url ->
                val quality = if (url.contains(".m3u8", ignoreCase = true)) "HLS" else "MP4"
                Video(url = url, quality = quality, videoUrl = url, headers = streamHeaders)
            }
            .toList()

        if (found.isNotEmpty()) return found

        val iframeSrc = Jsoup.parse(text, referer)
            .selectFirst("iframe[src], #iframe-embed[src]")
            ?.attr("src")
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?.let { resolveUrl(it, siteUrl) }
            ?.takeUnless { isUnwantedMediaUrl(it) }

        return if (!iframeSrc.isNullOrBlank()) {
            listOf(Video(url = iframeSrc, quality = "Embed", videoUrl = iframeSrc, headers = streamHeaders))
        } else {
            emptyList()
        }
    }

    private fun randomToken(): String {
        val pool = "abcdefghijklmnopqrstuvwxyz0123456789"
        return (1..6).map { pool.random() }.joinToString("")
    }

    private fun md5(input: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }
}
