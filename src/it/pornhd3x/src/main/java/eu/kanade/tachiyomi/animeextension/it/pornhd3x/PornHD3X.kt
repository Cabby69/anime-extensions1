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
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.security.MessageDigest
import kotlin.random.Random

@Source
class PornHD3X(
    override val lang: String,
    override val id: Long,
) : AnimeHttpSource() {

    override val name = "PornHD3X"
    override val baseUrl = "https://www9.pornhd3x.tv"
    override val supportsLatest = true

    override val client: OkHttpClient by lazy {
        network.client.newBuilder()
            .addInterceptor(ShittyRedirectionInterceptor(network.client))
            .build()
    }

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    // Sostituire con le stringhe decodificate da KqSa.K0().b("FIT6NL")
    object ObfuscatedConfig {
        const val LEGACY_EMBED_PATH = "ajax/load_embed/"
        const val PATH_PREFIX = "ajax/get_sources/"
        const val PATH_SUFFIX = "/"
        const val COOKIE_VALUE =
            "n1sqcua67bcq9826avrbi6m49vd7shxkn985mhodk06twz87wwxtp3dqiicks2dfyud213k6ygiomq01s94e4tr9v0k887bkyud213k6ygiomq01s94e4tr9v0k887bkqocxzw39esdyfhvtkpzq9n4e7at4kc6k8sxom08bl4dukp16h09oplu7zov4m5f8"
    }

    // private object ObfuscatedConfig {
    //     const val PATH_PREFIX = "TODO_KQSA_L0_32" // es. "/ajax/..." con slash iniziale o finale adeguato
    //     const val PATH_SUFFIX = "TODO_KQSA_L0_240" // segmento intermedio dopo episodeId e prima dell'hash MD5
    //     const val COOKIE_TEMPLATE = "TODO_KQSA_P0_60" // usato in substring(13,37) + epId + substring(40,64)
    //     const val MD5_SALT = "98126avrbi6m49vd7shxkn985"
    //     const val LEGACY_EMBED_PATH = "TODO_KQSA_L0_25" // usato in cj0evqh1jz5m98al per server 12..15
    // }

    private val noReferrerHosts = setOf(
        "underpetticoated.m3u8",
        "e6f4d9e9-dede-4eea-ae97-6e6c8d036eb4.m3u8",
        "u8lmahqjne.m3u8",
    )

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .add("Referer", "$baseUrl/")

    // --- Catalogo & Ricerca ---

    override fun popularAnimeRequest(page: Int): Request = GET(catalogUrl(page), headers)

    override fun popularAnimeParse(response: Response): AnimesPage = parseCatalogPage(response)

    override fun latestUpdatesRequest(page: Int): Request = GET(catalogUrl(page), headers)

    override fun latestUpdatesParse(response: Response): AnimesPage = parseCatalogPage(response)

    override fun searchAnimeRequest(page: Int, query: String, filters: AnimeFilterList): Request {
        val cleanQuery = query.trim().replace(Regex("[`~!@#$%^&*()_|=?;:'\",.<>\\{\\}\\[\\]\\\\/]"), " ")
        val url = "$baseUrl/search/${cleanQuery.encodeUrlPath()}".toHttpUrl().newBuilder().apply {
            if (page > 1) addQueryParameter("page", page.toString())
        }.build()
        return GET(url, headers)
    }

    override fun searchAnimeParse(response: Response): AnimesPage = parseCatalogPage(response)

    private fun catalogUrl(page: Int): String = if (page <= 1) "$baseUrl/" else "$baseUrl/page/$page"

    private fun parseCatalogPage(response: Response): AnimesPage {
        val doc = Jsoup.parse(response.body.string(), baseUrl)
        val items = doc.select(".movies-list .ml-item").mapNotNull { el ->
            parseCatalogItem(el)
        }
        val hasNextPage = doc.selectFirst(".pagination a.next, ul.pagination li.active + li a, a[rel=next]") != null
        return AnimesPage(items, hasNextPage)
    }

    private fun parseCatalogItem(el: Element): SAnime? {
        val anchor = el.selectFirst("a.ml-mask, a[href*=/movies/]") ?: return null
        val href = anchor.attr("href").trim()
        if (href.isEmpty()) return null

        val title = anchor.attr("title").trim()
            .ifEmpty { el.selectFirst(".mli-info h2, .mli-info")?.text()?.trim().orEmpty() }
            .ifEmpty { return null }

        val imgEl = el.selectFirst("img.mli-thumb, img")
        val rawThumb = imgEl?.attr("data-original")?.trim()
            ?.ifEmpty { imgEl.attr("src").trim() }
            .orEmpty()

        return SAnime.create().apply {
            setUrlWithoutDomain(href)
            this.title = title
            if (rawThumb.isNotEmpty()) {
                thumbnail_url = resolveUrl(rawThumb)
            }
        }
    }

    // --- Dettagli & Episodi ---

    override fun animeDetailsParse(response: Response): SAnime {
        val html = response.body.string()
        val doc = Jsoup.parse(html, baseUrl)

        val title = doc.selectFirst(".mvic-desc h3, #bread ol.breadcrumb li.active")?.text()?.trim().orEmpty()
        val description = doc.selectFirst(".mvic-desc .desc")?.text()?.trim().orEmpty()
        val thumbStyle = doc.selectFirst(".mvic-thumb")?.attr("style").orEmpty()
        val bgThumb = Regex("""url\((['"]?)(.*?)\1\)""").find(thumbStyle)?.groupValues?.getOrNull(2).orEmpty()

        return SAnime.create().apply {
            setUrlWithoutDomain(response.request.url.toString())
            if (title.isNotEmpty()) this.title = title
            if (description.isNotEmpty()) this.description = description
            if (bgThumb.isNotEmpty()) thumbnail_url = resolveUrl(bgThumb)
            status = SAnime.COMPLETED
            initialized = true
        }
    }

    override fun seasonListParse(response: Response): List<SAnime> = emptyList()

    override fun episodeListParse(response: Response): List<SEpisode> {
        val html = response.body.string()
        val doc = Jsoup.parse(html, baseUrl)

        val serverButtons = doc.select("#list-eps .le-server a.btn-eps")
        if (serverButtons.isEmpty()) {
            val fallbackId = doc.selectFirst("input#uuid, input[episode-id]")?.attr("value")
                ?.ifEmpty { doc.selectFirst("[episode-id]")?.attr("episode-id") }
                .orEmpty()
            return listOf(
                SEpisode.create().apply {
                    name = "Video"
                    episode_number = 1f
                    url = "${response.request.url}#ep=$fallbackId&sv=8"
                },
            )
        }

        return serverButtons.mapIndexed { index, btn ->
            val serverId = btn.attr("data-sv").trim()
                .ifEmpty { btn.parents().firstOrNull { it.id().startsWith("server-") }?.id()?.removePrefix("server-").orEmpty() }
                .ifEmpty { "8" }
            val episodeId = btn.attr("episode-id").trim()
                .ifEmpty { doc.selectFirst("input#uuid")?.attr("value").orEmpty() }
            val qualityLabel = btn.text().trim().ifEmpty { btn.attr("title").trim() }.ifEmpty { "HD" }
            val serverTitle = btn.parents().firstOrNull { it.hasClass("le-server") }
                ?.selectFirst(".les-title strong")?.text()?.trim()
                .orEmpty()

            SEpisode.create().apply {
                name = if (serverTitle.isNotEmpty()) "$serverTitle ($qualityLabel)" else "Server $serverId ($qualityLabel)"
                episode_number = (index + 1).toFloat()
                // Codifica episodeId e serverId nell'URL così hosterListParse può usarli direttamente
                url = "${response.request.url}#ep=$episodeId&sv=$serverId"
            }
        }
    }

    // --- Hoster & Playlist ---

    override fun hosterListParse(response: Response): List<Hoster> {
        val fragment = response.request.url.fragment.orEmpty()
        val params = fragment.split('&')
            .mapNotNull { part ->
                val idx = part.indexOf('=')
                if (idx <= 0) null else part.substring(0, idx) to part.substring(idx + 1)
            }.toMap()

        val episodeId = params["ep"].orEmpty()
        val serverId = params["sv"].orEmpty().ifEmpty { "8" }
        if (episodeId.isEmpty()) return emptyList()

        return if (serverId in setOf("12", "13", "14", "15")) {
            val embedUrl = resolveLegacyServerUrl(episodeId) ?: return emptyList()
            listOf(Hoster(embedUrl, "Server $serverId"))
        } else {
            val playlistItems = fetchPlaylist(episodeId)
            playlistItems.mapIndexedNotNull { idx, item ->
                val videoUrl = item.file?.trim().orEmpty()
                if (videoUrl.isEmpty()) {
                    null
                } else {
                    val label = item.label?.trim()?.ifEmpty { null } ?: "Stream ${idx + 1}"
                    Hoster(videoUrl, "Server $serverId - $label")
                }
            }
        }
    }

    private fun resolveLegacyServerUrl(episodeId: String): String? {
        val requestUrl = "$baseUrl/${ObfuscatedConfig.LEGACY_EMBED_PATH.trimStart('/')}$episodeId"
        val res = client.newCall(GET(requestUrl, headers)).execute()
        val body = res.body.string()
        val iframeSrc = Jsoup.parse(body, baseUrl).selectFirst("iframe")?.attr("src")?.trim()
        return if (!iframeSrc.isNullOrEmpty()) resolveUrl(iframeSrc) else body.trim().takeIf { it.startsWith("http") }
    }

    private fun fetchPlaylist(episodeId: String): List<PlaylistEntry> {
        val randomToken = randomBase36Token(6)
        val md5Hash = md5Hex("$episodeId$randomToken${ObfuscatedConfig.MD5_SALT}")
        val count = 1
        val isMobile = false

        val endpointUrl = buildString {
            append(baseUrl)
            if (!ObfuscatedConfig.PATH_PREFIX.startsWith("/")) append("/")
            append(ObfuscatedConfig.PATH_PREFIX)
            append(episodeId)
            append(ObfuscatedConfig.PATH_SUFFIX)
            append(md5Hash)
            append("?count=")
            append(count)
            append("&mobile=")
            append(isMobile)
        }

        val reqHeaders = headers.newBuilder().apply {
            val cookieValue = buildCookieHeaderValue(episodeId, randomToken)
            if (cookieValue.isNotEmpty()) {
                add("Cookie", cookieValue)
            }
        }.build()

        val responseBody = client.newCall(GET(endpointUrl, reqHeaders)).execute().body.string()
        val parsed = json.decodeFromString<PlaylistResponse>(responseBody)
        return parsed.playlist
    }

    private fun buildCookieHeaderValue(episodeId: String, token: String): String {
        val tpl = ObfuscatedConfig.COOKIE_TEMPLATE
        if (tpl.length < 64 || tpl.startsWith("TODO_")) return ""
        val cookieName = tpl.substring(13, 37) + episodeId + tpl.substring(40, 64)
        return "$cookieName=$token"
    }

    override suspend fun getVideoList(hoster: Hoster): List<Video> {
        val rawUrl = hoster.hosterUrl.trim()
        val streamUrl = resolveUrl(rawUrl)
        if (!streamUrl.startsWith("https://") && !streamUrl.startsWith("http://")) {
            return emptyList()
        }

        val requiresNoReferrer = noReferrerHosts.any { streamUrl.contains(it, ignoreCase = true) }

        val videoHeaders = Headers.Builder().apply {
            add("User-Agent", headers["User-Agent"] ?: "Mozilla/5.0")
            if (!requiresNoReferrer) {
                add("Referer", "$baseUrl/")
            }
            // Se requiresNoReferrer è true, omettiamo intenzionalmente Referer
        }.build()

        return listOf(
            Video(
                url = streamUrl,
                quality = hoster.hosterName,
                videoUrl = streamUrl,
                headers = videoHeaders,
            ),
        )
    }

    // --- Utility ---

    private fun resolveUrl(raw: String): String {
        val cleaned = raw.trim()
        val embeddedHttpIndex = cleaned.indexOf("http", startIndex = 1, ignoreCase = true)
        val normalized = if (embeddedHttpIndex != -1 && !cleaned.startsWith("http", ignoreCase = true)) {
            cleaned.substring(embeddedHttpIndex)
        } else {
            cleaned
        }

        return when {
            normalized.startsWith("https://") || normalized.startsWith("http://") -> normalized
            normalized.startsWith("//") -> "https:$normalized"
            normalized.startsWith("/") -> "$baseUrl$normalized"
            else -> "$baseUrl/$normalized"
        }
    }

    private fun String.encodeUrlPath(): String = java.net.URLEncoder.encode(this, "UTF-8").replace("+", "%20")

    private fun randomBase36Token(length: Int): String {
        val chars = "0123456789abcdefghijklmnopqrstuvwxyz"
        return buildString(length) {
            repeat(length) {
                append(chars[Random.nextInt(chars.length)])
            }
        }
    }

    private fun md5Hex(input: String): String {
        val bytes = MessageDigest.getInstance("MD5").digest(input.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    @Serializable
    private data class PlaylistResponse(
        @SerialName("playlist")
        val playlist: List<PlaylistEntry> = emptyList(),
    )

    @Serializable
    private data class PlaylistEntry(
        @SerialName("file")
        val file: String? = null,
        @SerialName("label")
        val label: String? = null,
    )
}
