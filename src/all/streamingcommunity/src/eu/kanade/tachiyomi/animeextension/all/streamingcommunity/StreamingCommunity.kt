package eu.kanade.tachiyomi.animeextension.all.streamingcommunity

import android.util.Log
import androidx.preference.PreferenceScreen
import aniyomi.lib.playlistutils.PlaylistUtils
import eu.kanade.tachiyomi.animeextension.all.streamingcommunity.Filters.AgeFilter
import eu.kanade.tachiyomi.animeextension.all.streamingcommunity.Filters.CountryFilter
import eu.kanade.tachiyomi.animeextension.all.streamingcommunity.Filters.FeaturedFilter
import eu.kanade.tachiyomi.animeextension.all.streamingcommunity.Filters.GenresFilter
import eu.kanade.tachiyomi.animeextension.all.streamingcommunity.Filters.QualityFilter
import eu.kanade.tachiyomi.animeextension.all.streamingcommunity.Filters.ScoreFilter
import eu.kanade.tachiyomi.animeextension.all.streamingcommunity.Filters.ServiceFilter
import eu.kanade.tachiyomi.animeextension.all.streamingcommunity.Filters.SortFilter
import eu.kanade.tachiyomi.animeextension.all.streamingcommunity.Filters.ViewsFilter
import eu.kanade.tachiyomi.animeextension.all.streamingcommunity.Filters.YearFilter
import eu.kanade.tachiyomi.animesource.ConfigurableAnimeSource
import eu.kanade.tachiyomi.animesource.model.AnimeFilter
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.Hoster
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Track
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.util.asJsoup
import keiyoushi.annotation.Source
import keiyoushi.lib.i18n.Intl
import keiyoushi.network.get
import keiyoushi.source.AniSource
import keiyoushi.source.CustomUrlPreferences
import keiyoushi.source.model.Related
import keiyoushi.source.model.SAnimeUpdate
import keiyoushi.source.stream.StreamInterceptor
import keiyoushi.utils.addListPreference
import keiyoushi.utils.firstInstanceOrNull
import keiyoushi.utils.getPreferencesLazy
import keiyoushi.utils.parseAs
import keiyoushi.utils.toJsonString
import keiyoushi.utils.tryParse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Response
import org.jsoup.nodes.Document
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

@Source
abstract class StreamingCommunity :
    AniSource(),
    ConfigurableAnimeSource {

    private val showType
        get() = when {
            name.endsWith("(Movie)") -> "movie"
            name.endsWith("(Tv)") -> "tv"
            else -> error("No show type in source name: $name")
        }

    private val expectedKind
        get() = if (showType == "tv") "series" else "movie"

    private val preferences by getPreferencesLazy()

    private val cleanBaseUrl get() = baseUrl.trimEnd('/')

    override fun OkHttpClient.Builder.configureClient(): OkHttpClient.Builder = followRedirects(false)
        .addInterceptor { chain ->
            val maxRedirects = 5
            var request = chain.request()
            var response = chain.proceed(request)
            var redirectCount = 0

            while (response.isRedirect && redirectCount < maxRedirects) {
                val newUrl = response.header("Location") ?: break
                val newUrlHttp = request.url.resolve(newUrl) ?: break
                val newOrigin = newUrlHttp.resolve("/")?.toString()?.trimEnd('/')
                if (request.url.host == cleanBaseUrl.toHttpUrl().host && newOrigin != null && newOrigin != cleanBaseUrl) {
                    updateDomain(newOrigin)
                }
                val originForHeader = newOrigin ?: cleanBaseUrl
                response.close()
                request = request.newBuilder()
                    .url(newUrlHttp)
                    .header("Origin", originForHeader)
                    .header("Referer", "$originForHeader/")
                    .build()
                response = chain.proceed(request)
                redirectCount++
            }
            if (response.isRedirect && redirectCount >= maxRedirects) {
                response.close()
                throw java.io.IOException("Too many redirects: $maxRedirects")
            }
            response
        }

    private val subtitleInterceptor = SubtitleInterceptor()

    override val streamInterceptors: List<StreamInterceptor> = listOf(subtitleInterceptor)

    private val siteUrl get() = "$cleanBaseUrl/$lang"

    override val supportsLatest = true

    private val intl = Intl(
        language = Locale(lang).language,
        baseLanguage = "en",
        availableLanguages = setOf("en", "it"),
        classLoader = this::class.java.classLoader!!,
    )

    private val apiHeaders: Headers
        get() = headers.newBuilder()
            .add("Origin", cleanBaseUrl)
            .add("Referer", "$cleanBaseUrl/")
            .build()

    private fun playerHeaders(refererUrl: String): Headers {
        val parsed = refererUrl.toHttpUrlOrNull()
        val origin = parsed?.let { "${it.scheme}://${it.host}" } ?: DEFAULT_PLAYER_ORIGIN
        val normalizedReferer = if (refererUrl.endsWith("/")) refererUrl else "$origin/"
        return headers.newBuilder()
            .set("Accept", "*/*")
            .set("Origin", origin)
            .set("Referer", normalizedReferer)
            .build()
    }

    private val playlistUtils by lazy { PlaylistUtils(client, headers) }

    // ============================== Popular ===============================

    override suspend fun getPopularAnime(page: Int): AnimesPage {
        if (page > 1) return AnimesPage(emptyList(), false)
        val doc = client.get("$cleanBaseUrl/archivio?sort=Momento", apiHeaders).asJsoup()
        return parseTileGrid(doc, "div.archive-page div.arch-grid a.tile-image")
    }

    private var listingCdn: Pair<String, String>? = null

    private val imageCdn: String
        get() = listingCdn?.takeIf { it.first == cleanBaseUrl }?.second
            ?: "https://cdn.${cleanBaseUrl.toHttpUrl().host}/images/"

    // =============================== Latest ===============================

    override suspend fun getLatestUpdates(page: Int): AnimesPage {
        if (page > 1) return AnimesPage(emptyList(), false)
        val doc = client.get("$cleanBaseUrl/archivio", apiHeaders).asJsoup()
        return parseTileGrid(doc, "div.archive-page div.arch-grid a.tile-image")
    }

    // =============================== Search ===============================

    override suspend fun getSearchAnime(page: Int, query: String, filters: AnimeFilterList): AnimesPage {
        if (query.isNotBlank()) {
            val searchUrl = cleanBaseUrl.toHttpUrl().newBuilder()
                .addPathSegment("search")
                .addQueryParameter("q", query.trim())
                .apply {
                    if (page > 1) addQueryParameter("page", page.toString())
                }
                .build()

            val response = client.get(searchUrl, apiHeaders)
            val bodyText = response.peekBody(Long.MAX_VALUE).string()
            val jsonFallback = runCatching {
                extractInertiaData(bodyText)?.parseAs<BrowseResponse>()?.props?.let { props ->
                    props.cdn_url?.takeIf { it.isNotBlank() }?.let { listingCdn = cleanBaseUrl to "$it/images/" }
                    val list = props.titles.map { it.toSAnime(imageCdn) }
                    AnimesPage(list, browseHasNextPage(response, list.size))
                }
            }.getOrNull()
            if (jsonFallback != null && jsonFallback.animes.isNotEmpty()) {
                return jsonFallback
            }

            val doc = org.jsoup.Jsoup.parse(bodyText, searchUrl.toString())
            return parseTileGrid(doc, "div.srch-page div.srch-grid a.tile-image")
        }

        val genresFilter = filters.firstInstanceOrNull<GenresFilter>()
        val countryFilter = filters.firstInstanceOrNull<CountryFilter>()
        val featuredFilter = filters.firstInstanceOrNull<FeaturedFilter>()
        val sortFilter = filters.firstInstanceOrNull<SortFilter>()
        val yearFilter = filters.firstInstanceOrNull<YearFilter>()
        val scoreFilter = filters.firstInstanceOrNull<ScoreFilter>()
        val viewsFilter = filters.firstInstanceOrNull<ViewsFilter>()
        val serviceFilter = filters.firstInstanceOrNull<ServiceFilter>()
        val qualityFilter = filters.firstInstanceOrNull<QualityFilter>()
        val ageFilter = filters.firstInstanceOrNull<AgeFilter>()

        val limit = 30
        val offset = (page - 1).coerceAtLeast(0) * limit
        val tipo = if (showType == "tv") "Serie TV" else "Film"

        val apiUrl = cleanBaseUrl.toHttpUrl().newBuilder()
            .addPathSegments("api/v1/web/archive")
            .addQueryParameter("offset", offset.toString())
            .addQueryParameter("limit", limit.toString())
            .addQueryParameter("tipo", tipo)
            .addQueryParameter("count", "1")
            .apply {
                val genres = genresFilter?.selectedCsv()
                    ?.takeIf { it.isNotBlank() }
                    ?: featuredFilter?.toUriPart()?.takeIf { it.isNotBlank() }
                genres?.let { addQueryParameter("genere", it) }

                countryFilter?.selectedCsv()?.takeIf { it.isNotBlank() }?.let {
                    addQueryParameter("paese", it)
                }
                yearFilter?.toUriPart()?.takeIf { it.isNotBlank() }?.let {
                    addQueryParameter("anno", it)
                }
                scoreFilter?.toUriPart()?.takeIf { it.isNotBlank() }?.let {
                    addQueryParameter("valutazione", it)
                }
                viewsFilter?.toUriPart()?.takeIf { it.isNotBlank() }?.let {
                    addQueryParameter("views", it)
                }
                serviceFilter?.toUriPart()?.takeIf { it.isNotBlank() }?.let {
                    addQueryParameter("servizio", it)
                }
                qualityFilter?.toUriPart()?.takeIf { it.isNotBlank() }?.let {
                    addQueryParameter("qualita", it)
                }
                ageFilter?.toUriPart()?.takeIf { it.isNotBlank() }?.let {
                    addQueryParameter("altro", it)
                }
                val sort = sortFilter?.toUriPart()?.takeIf { it.isNotBlank() } ?: "Data di aggiornamento"
                addQueryParameter("sort", sort)
            }
            .build()

        val archiveResponse = client.get(apiUrl, apiHeaders).parseAs<ArchiveResponse>()
        val entries = archiveResponse.items
            .filter { it.kind.isNullOrBlank() || it.kind.equals(expectedKind, ignoreCase = true) }
            .map { it.toSAnime() }

        val total = archiveResponse.count ?: Int.MAX_VALUE
        val hasNextPage = (offset + archiveResponse.items.size) < total && archiveResponse.items.size == limit
        return AnimesPage(entries, hasNextPage)
    }

    // =========================== Anime Details ============================

    override fun getAnimeUrl(anime: SAnime): String = "$cleanBaseUrl/titles/${anime.url}"

    override suspend fun fetchAnimeUpdate(
        anime: SAnime,
        episodes: List<SEpisode>,
        fetchDetails: Boolean,
        fetchEpisodes: Boolean,
    ): SAnimeUpdate {
        if (!fetchDetails && !fetchEpisodes) return SAnimeUpdate(anime, episodes)

        val response = client.get(getAnimeUrl(anime), apiHeaders)
        val showUrl = response.request.url
        val bodyText = response.peekBody(Long.MAX_VALUE).string()
        val doc = org.jsoup.Jsoup.parse(bodyText, showUrl.toString())

        val jsonData = runCatching {
            extractInertiaData(bodyText)?.parseAs<SingleShowResponse>()?.props
        }.getOrNull()

        val updatedAnime = if (fetchDetails) {
            val propsTitle = jsonData?.title
            if (propsTitle != null) {
                propsTitle.toSAnimeUpdate(intl).apply {
                    url = anime.url
                    this.title = propsTitle.name
                    thumbnail_url = anime.thumbnail_url
                }
            } else {
                SAnime.create().apply {
                    url = anime.url
                    title = doc.selectFirst("meta[property=og:title]")
                        ?.attr("content")
                        ?.substringBefore(" - ")
                        ?.trim()
                        ?.takeIf { it.isNotBlank() }
                        ?: anime.title
                    description = doc.selectFirst("p.tc-plot")?.text()?.trim()
                        ?: doc.selectFirst("meta[property=og:description]")?.attr("content")?.trim()
                    thumbnail_url = doc.selectFirst("meta[property=og:image]")
                        ?.attr("content")
                        ?.trim()
                        ?.takeIf { it.isNotBlank() }
                        ?: anime.thumbnail_url
                }
            }
        } else {
            anime
        }

        val updatedEpisodes = if (fetchEpisodes) {
            if (jsonData?.title != null) {
                episodeList(jsonData, showUrl)
            } else {
                extractHtmlEpisodes(doc, showUrl, updatedAnime.title)
            }
        } else {
            episodes
        }

        return SAnimeUpdate(
            anime = updatedAnime,
            episodes = updatedEpisodes,
        )
    }

    override val hasRelatedAnime = true

    override val relatedAnimeBySearch = true

    override suspend fun fetchRelatedAnime(anime: SAnime): List<Related> {
        val sliders = runCatching {
            val bodyText = client.get(getAnimeUrl(anime), apiHeaders).peekBody(Long.MAX_VALUE).string()
            extractInertiaData(bodyText)?.parseAs<SingleShowResponse>()?.props?.sliders
        }.getOrNull()

        return sliders.orEmpty().map { slider ->
            Related(slider.label, slider.titles.map { it.toSAnime(imageCdn) })
        }
    }

    // ============================== Episodes ==============================

    override fun getEpisodeUrl(episode: SEpisode): String =
        if (episode.url.startsWith("http")) episode.url else "$siteUrl/watch/${episode.url}"

    private suspend fun episodeList(data: SingleShowResponse.SingleShowObject, showUrl: HttpUrl): List<SEpisode> {
        val episodeList = mutableListOf<SEpisode>()

        if (data.title == null) return emptyList()

        if (data.loadedSeason == null) {
            episodeList.add(
                SEpisode.create().apply {
                    name = "Film"
                    url = data.title.id.toString()
                    date_upload = with(data.title) {
                        (release_date ?: last_air_date)?.let(::parseDate)
                            ?: (created_at ?: updated_at)?.let(::parseDateTime)
                            ?: 0L
                    }
                },
            )
        } else {
            val seasonIntl = intl["season"]
            val episodeIntl = intl["episode"]

            val allSeasonEpisodes = coroutineScope {
                data.title.seasons.map { season ->
                    async {
                        val episodes = if (season.id == data.loadedSeason.id) {
                            data.loadedSeason.episodes
                        } else {
                            runCatching {
                                val seasonBody = client.get("$showUrl/season-${season.number}", apiHeaders)
                                    .peekBody(Long.MAX_VALUE).string()
                                extractInertiaData(seasonBody)
                                    ?.parseAs<SingleShowResponse>()
                                    ?.props?.loadedSeason?.episodes
                            }.getOrNull().orEmpty()
                        }
                        Pair(season, episodes)
                    }
                }.awaitAll()
            }

            allSeasonEpisodes.forEach { (season, episodeData) ->
                episodeData.forEach { episode ->
                    episodeList.add(
                        SEpisode.create().apply {
                            name = "$seasonIntl ${season.number} $episodeIntl ${episode.number} - ${episode.name}"
                            url = "${data.title.id}?episode_id=${episode.id}&next_episode=1"
                            date_upload = season.release_date?.let(::parseDate)
                                ?: (episode.created_at ?: episode.updated_at)?.let(::parseDateTime)
                                ?: 0L
                        },
                    )
                }
            }
        }

        val episodes = episodeList
            .mapIndexed { index, episode ->
                episode.apply {
                    episode_number = (index + 1).toFloat()
                }
            }
            .reversed()

        return data.title.preview?.let {
            episodes +
                SEpisode.create().apply {
                    name = "Preview"
                    episode_number = 0F
                    url = it.embed_url
                }
        } ?: episodes
    }

    private suspend fun extractHtmlEpisodes(
        doc: Document,
        showUrl: HttpUrl,
        fallbackTitle: String,
    ): List<SEpisode> {
        val allEpisodes = mutableListOf<SEpisode>()
        val seenUrls = HashSet<String>()

        fun collectFromDoc(sourceDoc: Document, fallbackSeason: Int = 1) {
            val cards = sourceDoc.select(
                "div.tc-episodes a.tc-ep-card[href], " +
                    ".tc-ep-row a[href*='/watching'], " +
                    "a.tc-ep-card[href]",
            )
            for (card in cards) {
                val href = card.attr("href").trim()
                val fullUrl = showUrl.resolve(href)?.toString() ?: continue
                if (!seenUrls.add(fullUrl)) continue

                val parsed = fullUrl.toHttpUrlOrNull()
                val seasonNum = parsed?.queryParameter("s")?.toIntOrNull() ?: fallbackSeason
                val epNum = parsed?.queryParameter("e")?.toIntOrNull()
                    ?: card.selectFirst("div.tc-ep-number, .ep-num, .num")?.text()?.trim()?.toIntOrNull()
                    ?: (allEpisodes.size + 1)

                val epTitle = card.selectFirst("div.tc-ep-titlerow, .tc-ep-title, .ep-title")?.text()?.trim()
                    ?.takeIf { it.isNotBlank() && it != fallbackTitle }

                allEpisodes.add(
                    SEpisode.create().apply {
                        name = if (epTitle != null) {
                            "${intl["season"]} $seasonNum ${intl["episode"]} $epNum - $epTitle"
                        } else {
                            "${intl["season"]} $seasonNum ${intl["episode"]} $epNum"
                        }
                        url = fullUrl
                        episode_number = (seasonNum * 10000 + epNum).toFloat()
                    },
                )
            }
        }

        val initialSeason = doc.select("select.tc-season-native option[value]")
            .indexOfFirst { it.hasAttr("selected") }
            .takeIf { it >= 0 }
            ?.plus(1)
            ?: 1

        collectFromDoc(doc, initialSeason)

        val seasonCount = doc.select("select.tc-season-native option[value]").size
        if (seasonCount > 1) {
            for (seasonNumber in 1..seasonCount) {
                val seasonUrl = showUrl.newBuilder().setQueryParameter("s", seasonNumber.toString()).build()
                val seasonDoc = runCatching { client.get(seasonUrl, apiHeaders).asJsoup() }.getOrNull() ?: continue
                collectFromDoc(seasonDoc, seasonNumber)
            }
        }

        Log.d(TAG, "extractHtmlEpisodes: total=${allEpisodes.size}, seasons=$seasonCount")

        if (allEpisodes.isEmpty()) {
            val watchHref = doc.selectFirst("a.tc-play[href]")?.attr("href")?.trim()
            val watchUrl = if (!watchHref.isNullOrBlank()) {
                showUrl.resolve(watchHref)?.toString() ?: "$showUrl/watching"
            } else {
                "$showUrl/watching"
            }
            return listOf(
                SEpisode.create().apply {
                    name = if (showType == "movie") "Film" else "Episodio 1"
                    url = watchUrl
                    episode_number = 1F
                },
            )
        }

        return allEpisodes.sortedByDescending { it.episode_number }
    }

    // ============================ Video Links =============================

    override suspend fun fetchHosterList(episode: SEpisode): List<Hoster> {
        val url = episode.url

        if (url.contains(".m3u8")) {
            return listOf(
                Hoster(
                    hosterUrl = url,
                    hosterName = "vidxgo HLS",
                    internalData = HosterData(
                        playlistUrl = url,
                        fallbackUrl = null,
                        warmUp = true,
                        referer = DEFAULT_PLAYER_REFERER,
                    ).toJsonString(),
                ),
            )
        }

        val iframeUrl = if (url.contains("/watching") || url.startsWith("https://")) {
            if (url.contains("/watching")) {
                val watchResponse = client.get(url, headers)
                val bodyText = watchResponse.peekBody(Long.MAX_VALUE).string()
                val unescaped = bodyText.replace("\\/", "/")
                val watchDoc = org.jsoup.Jsoup.parse(bodyText, url)

                val directMaster = MASTER_M3U8_REGEX.find(unescaped)?.value
                if (directMaster != null) {
                    return listOf(
                        Hoster(
                            hosterUrl = directMaster,
                            hosterName = "vidxgo HLS",
                            internalData = HosterData(
                                playlistUrl = directMaster,
                                fallbackUrl = null,
                                warmUp = true,
                                referer = DEFAULT_PLAYER_REFERER,
                            ).toJsonString(),
                        ),
                    )
                }

                watchDoc.selectFirst("iframe[src]")?.attr("abs:src")?.trim()
                    ?: PLAYER_URL_REGEX.find(unescaped)?.value
                    ?: error("Failed to extract iframe from watching page")
            } else {
                url
            }
        } else {
            client.get("$siteUrl/iframe/$url", headers).use {
                it.asJsoup()
                    .selectFirst("iframe[src]")?.attr("abs:src")
                    ?: error("Failed to extract iframe")
            }
        }
        return vixCloudHosters(iframeUrl)
    }

    private suspend fun vixCloudHosters(iframeUrl: String): List<Hoster> {
        val iframeHeaders = playerHeaders(iframeUrl).newBuilder()
            .set("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8")
            .build()

        val iframeResponse = client.get(iframeUrl, iframeHeaders)
        val effectiveReferer = iframeResponse.request.url.toString()
        val iframe = iframeResponse.asJsoup()

        val script = iframe.selectFirst("script:containsData(masterPlaylist)")?.data()
            ?: run {
                Log.w(TAG, "masterPlaylist not found at ${iframe.location()} (title='${iframe.title()}')")
                error("Failed to extract masterPlaylist script")
            }
        val playlistUrl = PLAYLIST_URL_REGEX.find(script)?.groupValues?.get(1)
            ?: error("Failed to extract playlist URL")
        val token = TOKEN_REGEX.find(script)?.groupValues?.get(1)
            ?: error("Failed to extract token")
        val expires = EXPIRES_REGEX.find(script)?.groupValues?.get(1)
            ?: error("Failed to extract expires")

        val canPlayFhd = CAN_PLAY_FHD_REGEX.find(script)?.groupValues?.get(1) == "true"

        val servers = STREAMS_REGEX.find(script)?.groupValues?.get(1)
            ?.let { streams ->
                runCatching { streams.parseAs<List<StreamServer>>() }
                    .onFailure { Log.w(TAG, "Could not parse window.streams: $it") }
                    .getOrNull()
            }
            .orEmpty()
            .sortedByDescending(StreamServer::isActive)

        val masterPlUrl = buildMasterPlaylistUrl(playlistUrl, token, expires, canPlayFhd)

        return servers.mapIndexed { index, server ->
            val serverPlaylistUrl = buildMasterPlaylistUrl(server.url, token, expires, canPlayFhd)
            Hoster(
                hosterUrl = serverPlaylistUrl,
                hosterName = server.name ?: "Server ${index + 1}",
                internalData = HosterData(
                    playlistUrl = serverPlaylistUrl,
                    fallbackUrl = masterPlUrl,
                    warmUp = index == 0,
                    referer = effectiveReferer,
                ).toJsonString(),
            )
        }.ifEmpty {
            listOf(
                Hoster(
                    hosterUrl = masterPlUrl,
                    hosterName = "VixCloud",
                    internalData = HosterData(
                        playlistUrl = masterPlUrl,
                        fallbackUrl = null,
                        warmUp = true,
                        referer = effectiveReferer,
                    ).toJsonString(),
                ),
            )
        }
    }

    override suspend fun fetchVideoList(hoster: Hoster): List<Video> {
        val data = hoster.internalData.parseAs<HosterData>()
        val streamHeaders = playerHeaders(data.referer ?: DEFAULT_PLAYER_REFERER)
        val hlsExtractor = PlaylistUtils(client, streamHeaders)

        val videos = withContext(Dispatchers.IO) {
            val mirrorVideos = try {
                hlsExtractor.extractFromHls(playlistUrl = data.playlistUrl)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Mirror ${hoster.hosterName} failed: $e")
                emptyList()
            }
            mirrorVideos.ifEmpty {
                ensureActive()
                data.fallbackUrl?.takeIf { it != data.playlistUrl }
                    ?.let { hlsExtractor.extractFromHls(playlistUrl = it) }
                    .orEmpty()
            }
        }
        return videos.dedupeTracks(data.warmUp, streamHeaders)
    }

    private fun List<Video>.dedupeTracks(warmUp: Boolean, streamHeaders: Headers): List<Video> {
        val videos = map { video ->
            Video(
                videoUrl = video.videoUrl,
                videoTitle = video.videoTitle,
                resolution = video.resolution,
                bitrate = video.bitrate,
                headers = video.headers ?: streamHeaders,
                preferred = video.preferred,
                subtitleTracks = video.subtitleTracks.distinctBy(Track::url),
                audioTracks = video.audioTracks.distinctBy(Track::url),
                timestamps = video.timestamps,
                mpvArgs = video.mpvArgs,
                ffmpegStreamArgs = video.ffmpegStreamArgs,
                ffmpegVideoArgs = video.ffmpegVideoArgs,
                internalData = video.internalData,
                initialized = video.initialized,
            )
        }
        if (warmUp) {
            videos.firstOrNull()?.let { subtitleInterceptor.warmUp(client, it.subtitleTracks, it.headers ?: streamHeaders) }
        }
        return videos
    }

    private fun buildMasterPlaylistUrl(base: String, token: String, expires: String, canPlayFhd: Boolean) = base + (if ('?' in base) '&' else '?') + (if (canPlayFhd) "h=1&" else "") + "token=$token&expires=$expires&lang=$lang"

    // ============================= Utilities ==============================

    private fun parseTileGrid(doc: Document, selector: String): AnimesPage {
        val targetKind = expectedKind
        val tiles = doc.select(selector).ifEmpty { doc.select("a.tile-image") }

        val seen = HashSet<String>()
        val animeList = tiles.mapNotNull { el ->
            val kind = el.attr("data-kind").lowercase(Locale.ROOT)
            if (kind.isNotBlank() && kind != targetKind) return@mapNotNull null

            val slug = el.attr("href").trim().substringAfter("/titles/", "").trim('/')
            if (slug.isBlank() || !seen.add(slug)) return@mapNotNull null

            val titleText = el.attr("data-title").ifBlank { el.attr("alt") }.trim()
            if (titleText.isBlank()) return@mapNotNull null

            val preview = el.attr("data-preview").ifBlank {
                el.selectFirst("img.img-desktop")?.attr("src")
                    ?: el.selectFirst("img")?.attr("src")
                    ?: ""
            }.trim()

            SAnime.create().apply {
                title = titleText
                url = slug
                if (preview.isNotBlank()) thumbnail_url = preview
            }
        }

        return AnimesPage(animeList, hasNextPage = false)
    }

    private fun browseHasNextPage(response: Response, size: Int): Boolean {
        val url = response.request.url
        return when {
            url.encodedPath.contains(TOP10_TRENDING_REGEX) -> true
            size < PAGE_SIZE -> false
            url.encodedPath.endsWith("/archive") -> (url.queryParameter("page")?.toIntOrNull() ?: 1) < MAX_ARCHIVE_PAGES
            else -> true
        }
    }

    private fun extractInertiaData(body: String): String? = org.jsoup.Jsoup.parse(body)
        .selectFirst("div#app[data-page]")
        ?.attr("data-page")
        ?.replace("&quot;", "\"")
        ?.takeIf { it.isNotBlank() }

    override fun List<Video>.sortVideos(): List<Video> {
        val quality = preferences.getString(PREF_QUALITY_KEY, PREF_QUALITY_DEFAULT)!!

        return sortedWith(
            compareBy(
                { it.videoTitle.contains("${quality}p") },
                { QUALITY_REGEX.find(it.videoTitle)?.groupValues?.get(1)?.toIntOrNull() ?: 0 },
            ),
        ).reversed()
    }

    companion object {
        private const val TAG = "StreamingCommunity"
        private const val DEFAULT_PLAYER_ORIGIN = "https://v.vidxgo.co"
        private const val DEFAULT_PLAYER_REFERER = "https://v.vidxgo.co/"
        private const val PAGE_SIZE = 60
        private const val MAX_ARCHIVE_PAGES = 20

        private val TOP10_TRENDING_REGEX = Regex("""/browse/(top10|trending)""")
        private val PLAYLIST_URL_REGEX = Regex("""url: ?'(.*?)'""")
        private val EXPIRES_REGEX = Regex("""'expires': ?'(\d+)'""")
        private val TOKEN_REGEX = Regex("""'token': ?'([\w-]+)'""")
        private val STREAMS_REGEX = Regex("""window\.streams\s*=\s*(\[.*?\}\s*\])""", RegexOption.DOT_MATCHES_ALL)
        private val CAN_PLAY_FHD_REGEX = Regex("""window\.canPlayFHD\s*=\s*(\w+)""")
        private val QUALITY_REGEX = Regex("""(\d+)p""")
        private val MASTER_M3U8_REGEX = Regex("""https?://[^\s"'<>]+/master\.m3u8[^\s"'<>]*""")
        private val PLAYER_URL_REGEX = Regex("""https?://[^\s"'<>]+(?:vidxgo|vixcloud|embed|iframe)[^\s"'<>]*""")

        private const val PREF_QUALITY_KEY = "preferred_quality"
        private val PREF_QUALITY_ENTRIES = listOf("1080p", "720p", "480p", "360p")
        private val PREF_QUALITY_VALUES = listOf("1080", "720", "480", "360")
        private val PREF_QUALITY_DEFAULT = PREF_QUALITY_VALUES.first()

        private val DATE_TIME_FORMATTER by lazy {
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.ROOT).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
        }

        private val DATE_FORMATTER by lazy {
            SimpleDateFormat("yyyy-MM-dd", Locale.ROOT)
        }

        internal fun parseStatus(statusString: String?): Int = when (statusString) {
            "Ended" -> SAnime.COMPLETED
            "Released" -> SAnime.COMPLETED
            "Returning Series" -> SAnime.ONGOING
            "Canceled" -> SAnime.CANCELLED
            else -> SAnime.UNKNOWN
        }

        private fun parseDateTime(dateStr: String): Long = DATE_TIME_FORMATTER.tryParse(dateStr)

        private fun parseDate(dateStr: String): Long = DATE_FORMATTER.tryParse(dateStr)
    }

    // ============================== Settings ==============================

    private fun updateDomain(domain: String) {
        val normalized = domain.trimEnd('/')
        Log.i(TAG, "Updating domain to: $normalized")
        preferences.edit().putString(CustomUrlPreferences.PREF_BASE_URL_KEY, normalized).apply()
    }

    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        screen.addListPreference(
            key = PREF_QUALITY_KEY,
            title = "Preferred quality",
            entries = PREF_QUALITY_ENTRIES,
            entryValues = PREF_QUALITY_VALUES,
            default = PREF_QUALITY_DEFAULT,
            summary = "%s",
        )
    }

    // ============================== Filters ===============================

    override fun getFilterList(): AnimeFilterList = AnimeFilterList(
        GenresFilter(intl),
        CountryFilter(intl),
        SortFilter(intl),
        ScoreFilter(intl),
        YearFilter(intl),
        ViewsFilter(),
        ServiceFilter(intl),
        QualityFilter(intl),
        AgeFilter(intl),
        AnimeFilter.Separator(),
        FeaturedFilter(intl),
    )
}