package eu.kanade.tachiyomi.animeextension.it.hentaiworld

import androidx.preference.ListPreference
import androidx.preference.PreferenceScreen
import aniyomi.lib.doodextractor.DoodExtractor
import aniyomi.lib.streamtapeextractor.StreamTapeExtractor
import aniyomi.lib.vidguardextractor.VidGuardExtractor
import aniyomi.lib.vidhideextractor.VidHideExtractor
import eu.kanade.tachiyomi.animesource.ConfigurableAnimeSource
import eu.kanade.tachiyomi.animesource.model.AnimeFilter
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.Hoster
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.util.asJsoup
import keiyoushi.annotation.Source
import keiyoushi.network.get
import keiyoushi.utils.getPreferencesLazy
import keiyoushi.utils.parseAs
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import org.jsoup.nodes.Element

@Source
class HENTAIWORLD(
    override val name: String,
    override val baseUrl: String,
    override val lang: String,
    override val id: Long,
) : AnimeHttpSource(),
    ConfigurableAnimeSource {

    override val supportsLatest = true

    override val client by lazy {
        network.client.newBuilder()
            .addInterceptor(ShittyRedirectionInterceptor(network.client))
            .build()
    }

    private val preferences by getPreferencesLazy()

    override fun headersBuilder() = super.headersBuilder()
        .add("Referer", "$baseUrl/")

    // Popular Anime - Same Format as Search

    override fun popularAnimeRequest(page: Int): Request = GET("$baseUrl/archive?page=$page", headers)

    override fun popularAnimeParse(response: Response): AnimesPage = searchAnimeParse(response)

    // Latest

    override fun latestUpdatesRequest(page: Int): Request {
        val url = if (page > 1) "$baseUrl/latest-episodes?page=$page" else "$baseUrl/latest-episodes"
        return GET(url, headers)
    }

    override fun latestUpdatesParse(response: Response): AnimesPage {
        val document = response.asJsoup()
        val elements = document.select(
            "section.day-group div.grid.grid-eps a.card.card-ep[href], div#home-eps a.card.card-ep[href], a.card.card-ep[href]",
        )

        val items = elements.mapNotNull { element ->
            val rawHref = resolveUrl(
                element.absUrl("href").ifBlank { element.attr("href") },
            )
            if (rawHref.isBlank()) return@mapNotNull null

            val img = element.selectFirst("div.card-cover span.ratio img, div.card-cover img")
            val thumbUrl = extractImageUrl(img)

            val rawTitle = element.selectFirst("div.card-body h3.card-title, h3.card-title, .card-title, h3")
                ?.text()?.trim()
                .orEmpty()
                .ifBlank { img?.attr("alt")?.trim().orEmpty() }

            val cleanTitle = cleanAnimeTitle(rawTitle)
            if (cleanTitle.isBlank()) return@mapNotNull null

            SAnime.create().apply {
                setUrlWithoutDomain(rawHref)
                title = cleanTitle
                thumbnail_url = thumbUrl
            }
        }

        val hasNext = document.selectFirst("nav.pager a[rel=next], a.page-link[rel=next]") != null
        return AnimesPage(items, hasNext)
    }

    // Search

    override fun searchAnimeRequest(page: Int, query: String, filters: AnimeFilterList): Request {
        val params = getSearchParameters(filters)
        val encodedQuery = query.trim()
        return GET("$baseUrl/archive?search=$encodedQuery&page=$page$params", headers)
    }

    override fun searchAnimeParse(response: Response): AnimesPage {
        val document = response.asJsoup()
        val items = document.select("div#ar-grid div.ar-item a.ar[href], div.ar-item a.ar[href]")
            .mapNotNull(::searchAnimeFromElement)
        val hasNext = document.selectFirst("nav.pager a[rel=next], a.page-link[rel=next]") != null
        return AnimesPage(items, hasNext)
    }

    private fun searchAnimeFromElement(element: Element): SAnime? {
        val href = resolveUrl(element.absUrl("href").ifBlank { element.attr("href") })
        if (href.isBlank()) return null

        val img = element.selectFirst("span.ar-cover span.ratio img, span.ar-cover img")
        val rawTitle = element.selectFirst("span.ar-body b.ar-title, b.ar-title, .ar-title")
            ?.text()?.trim()
            .orEmpty()
            .ifBlank { img?.attr("alt")?.trim().orEmpty() }

        val cleanTitle = cleanAnimeTitle(rawTitle)
        if (cleanTitle.isBlank()) return null

        return SAnime.create().apply {
            setUrlWithoutDomain(href)
            title = cleanTitle
            thumbnail_url = extractImageUrl(img)
        }
    }

    // Details

    override fun animeDetailsParse(response: Response): SAnime {
        val document = response.asJsoup()
        val anime = SAnime.create()

        val posterLink = document.selectFirst("a.w-poster[href]")
        val coverImg = document.selectFirst(
            "a.w-poster span.ratio img, a.w-poster img, div.dt-poster div.dt-cover img, div.dt-poster img, div.w-poster span.ratio img, div.w-poster img, span.ar-cover span.ratio img, span.ar-cover img, div.card-cover span.ratio img, div.card-cover img",
        )
        val extractedThumb = extractImageUrl(coverImg)
        if (!extractedThumb.isNullOrBlank()) {
            anime.thumbnail_url = extractedThumb
        }

        val rawTitle = document.selectFirst("div.dt-main h1, h1, span.ar-body b.ar-title, b.ar-title, div.card-body h3.card-title, h3.card-title")
            ?.text()?.trim()
            .orEmpty()
            .ifBlank { coverImg?.attr("alt")?.trim().orEmpty() }
            .ifBlank { posterLink?.attr("aria-label")?.removePrefix("Scheda di ")?.trim().orEmpty() }

        val cleanedTitle = cleanAnimeTitle(rawTitle)
        if (cleanedTitle.isNotBlank()) {
            anime.title = cleanedTitle
        }

        anime.description = document.selectFirst("section.dt-plot, section.box.w-info, span.ar-desc")?.text()?.trim()
        anime.genre = document.select("div.dt-genres a").joinToString(", ") { it.text().trim() }
            .ifBlank {
                document.selectFirst("div.dt-genres")?.text()?.trim()
                    ?: document.selectFirst("span.ar-genres")?.text()?.trim()
            }

        val infoText = document.select("aside.dt-side section.box[aria-labelledby=h-info]").text()
        anime.status = parseStatus(infoText)
        return anime
    }

    private fun parseStatus(statusString: String): Int = when {
        statusString.contains("In corso", ignoreCase = true) -> SAnime.ONGOING
        statusString.contains("Finito", ignoreCase = true) ||
            statusString.contains("Completato", ignoreCase = true) -> SAnime.COMPLETED
        else -> SAnime.UNKNOWN
    }

    // Episodes

    override fun episodeListParse(response: Response): List<SEpisode> {
        val document = response.asJsoup()
        val epLinks = document.select("div.eplist-items a.eplist-item[href]")
            .ifEmpty { document.select("div#ep-grid div.ep-item a[href]") }

        if (epLinks.isNotEmpty()) {
            return epLinks.mapNotNull { link ->
                val href = resolveUrl(link.absUrl("href").ifBlank { link.attr("href") })
                if (href.isBlank()) return@mapNotNull null

                val epNumStr = getNumberFromEpsString(href.substringAfterLast("/"))
                    .ifBlank { getNumberFromEpsString(link.text()) }
                val epNum = epNumStr.toFloatOrNull() ?: 1F

                SEpisode.create().apply {
                    setUrlWithoutDomain(href)
                    episode_number = epNum
                    name = if (epNumStr.isNotBlank()) "Episodio $epNumStr" else link.text().trim().ifBlank { "Episodio" }
                }
            }.distinctBy { it.url }.reversed()
        }

        val currentUrl = document.location()
        if (currentUrl.contains("/watch/")) {
            val epNumStr = getNumberFromEpsString(currentUrl.substringAfterLast("/"))
            return listOf(
                SEpisode.create().apply {
                    setUrlWithoutDomain(currentUrl)
                    episode_number = epNumStr.toFloatOrNull() ?: 1F
                    name = if (epNumStr.isNotBlank()) "Episodio $epNumStr" else "Episodio"
                },
            )
        }

        return emptyList()
    }

    private fun getNumberFromEpsString(epsStr: String): String = Regex("""(\d+(?:\.\d+)?)""").find(epsStr)?.groupValues?.get(1).orEmpty()

    private fun cleanAnimeTitle(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        if (Regex("""^episodi[oio]?\s*\d+(?:\.\d+)?(?:\s*[-–|•].*)?$""", RegexOption.IGNORE_CASE).matches(trimmed)) {
            return ""
        }
        return trimmed
            .replace(Regex("""\s*[-–|•/]\s*episodi[oio]?\s*\d+(?:\.\d+)?.*$""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s+ep\.?\s*\d+(?:\.\d+)?.*$""", RegexOption.IGNORE_CASE), "")
            .trim()
    }

    private fun extractImageUrl(img: Element?): String? {
        if (img == null) return null
        val candidates = listOf(
            img.attr("src"),
            img.attr("abs:src"),
            img.attr("data-src"),
            img.attr("abs:data-src"),
            img.attr("data-lazy-src"),
            img.attr("abs:data-lazy-src"),
        )
        for (candidate in candidates) {
            val resolved = resolveUrl(candidate)
            if (resolved.isNotBlank() && !resolved.startsWith("data:image", ignoreCase = true)) {
                return resolved
            }
        }
        return null
    }

    private fun resolveUrl(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return ""
        return when {
            trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true) -> trimmed
            trimmed.startsWith("//") -> "https:$trimmed"
            trimmed.startsWith("/") -> "$baseUrl$trimmed"
            else -> "$baseUrl/$trimmed"
        }
    }

    // Video urls

    override fun hosterListRequest(episode: SEpisode): Request = GET(baseUrl + episode.url, headers)

    override fun hosterListParse(response: Response): List<Hoster> {
        val document = response.asJsoup()
        val copyrightError = document.select("div.alert.alert-primary:contains(Copyright)")
        if (copyrightError.hasText()) throw Exception(copyrightError.text())

        val episodeUrl = document.location()
        return document.select("div.w-server div.srv-list button.srv").mapIndexedNotNull { index, btn ->
            val kind = btn.attr("data-kind").trim()
            val src = btn.attr("data-src").trim()
            if (src.isEmpty()) return@mapIndexedNotNull null

            val serverName = btn.attr("data-server").trim()
                .ifBlank { btn.text().trim() }
                .ifBlank { "Server ${index + 1}" }

            Hoster(
                hosterUrl = src,
                hosterName = serverName,
                internalData = "$kind|$episodeUrl",
            )
        }
    }

    override suspend fun getVideoList(hoster: Hoster): List<Video> {
        val rawUrl = hoster.hosterUrl
        if (rawUrl.isEmpty()) return emptyList()

        val parts = hoster.internalData.split("|", limit = 2)
        val refererUrl = parts.getOrNull(1).orEmpty().ifBlank { "$baseUrl/" }

        val kind = parts.getOrNull(0).orEmpty()
        if (kind.equals("direct", ignoreCase = true) ||
            rawUrl.contains(".mp4", ignoreCase = true) ||
            rawUrl.contains(".m3u8", ignoreCase = true)
        ) {
            return listOf(
                Video(videoUrl = rawUrl, videoTitle = hoster.hosterName),
            ).sortVideos()
        }

        val url = if (rawUrl.contains("/api/episode/info")) {
            val apiHeaders = headers.newBuilder()
                .add("Accept", "application/json, text/javascript, */*; q=0.01")
                .add("Content-Type", "application/json")
                .add("Host", baseUrl.toHttpUrl().host)
                .add("Referer", refererUrl)
                .add("X-Requested-With", "XMLHttpRequest")
                .build()
            client.get(rawUrl, apiHeaders).parseAs<ServerResponse>().grabber
        } else {
            rawUrl
        }

        return when {
            hoster.hosterName.contains("HentaiWorld Server", ignoreCase = true) ||
                hoster.hosterName.contains("AnimeWorld Server", ignoreCase = true) -> {
                listOf(Video(videoUrl = url, videoTitle = hoster.hosterName))
            }
            url.contains("https://doo") -> {
                DoodExtractor(client).videoFromUrl(url, redirect = true)?.let(::listOf).orEmpty()
            }
            url.contains("streamtape") -> {
                StreamTapeExtractor(client).videoFromUrl(url.replace("/v/", "/e/"))?.let(::listOf).orEmpty()
            }
            url.contains("streamhide") -> {
                VidHideExtractor(client, headers).videosFromUrl(url)
            }
            url.contains("vidguard") || url.contains("listeamed") -> {
                VidGuardExtractor(client).videosFromUrl(url)
            }
            else -> emptyList()
        }.sortVideos()
    }

    override fun List<Hoster>.sortHosters(): List<Hoster> {
        val server = preferences.getString("preferred_server", "HentaiWorld")!!
        return sortedByDescending { it.hosterName.contains(server, ignoreCase = true) }
    }

    override fun seasonListParse(response: Response): List<SAnime> = throw UnsupportedOperationException()

    override fun List<Video>.sortVideos(): List<Video> {
        val quality = preferences.getString("preferred_quality", "1080")!!
        val server = preferences.getString("preferred_server", "HentaiWorld")!!

        return sortedWith(
            compareBy(
                { it.videoTitle.lowercase().contains(server.lowercase()) },
                { it.videoTitle.lowercase().contains(quality.lowercase()) },
            ),
        ).reversed()
    }

    // Filters

    internal class Genre(val id: String, name: String) : AnimeFilter.CheckBox(name)
    private class GenreList(genres: List<Genre>) : AnimeFilter.Group<Genre>("Generi", genres)
    private fun getGenres() = listOf(
        Genre("and", "Mode: AND"),
        Genre("3", "Arti Marziali"),
        Genre("5", "Avanguardia"),
        Genre("2", "Avventura"),
        Genre("1", "Azione"),
        Genre("47", "Bambini"),
        Genre("4", "Commedia"),
        Genre("6", "Demoni"),
        Genre("7", "Drammatico"),
        Genre("8", "Ecchi"),
        Genre("9", "Fantasy"),
        Genre("10", "Gioco"),
        Genre("11", "Harem"),
        Genre("43", "Hentai"),
        Genre("13", "Horror"),
        Genre("14", "Josei"),
        Genre("16", "Magia"),
        Genre("18", "Mecha"),
        Genre("19", "Militari"),
        Genre("21", "Mistero"),
        Genre("20", "Musicale"),
        Genre("22", "Parodia"),
        Genre("23", "Polizia"),
        Genre("24", "Psicologico"),
        Genre("46", "Romantico"),
        Genre("26", "Samurai"),
        Genre("28", "Sci-Fi"),
        Genre("27", "Scolastico"),
        Genre("29", "Seinen"),
        Genre("25", "Sentimentale"),
        Genre("30", "Shoujo"),
        Genre("31", "Shoujo Ai"),
        Genre("32", "Shounen"),
        Genre("33", "Shounen Ai"),
        Genre("34", "Slice of Life"),
        Genre("35", "Spazio"),
        Genre("37", "Soprannaturale"),
        Genre("36", "Sport"),
        Genre("12", "Storico"),
        Genre("38", "Superpoteri"),
        Genre("39", "Thriller"),
        Genre("40", "Vampiri"),
        Genre("48", "Veicoli"),
        Genre("41", "Yaoi"),
        Genre("42", "Yuri"),
    )

    internal class Season(val id: String, name: String) : AnimeFilter.CheckBox(name)
    private class SeasonList(seasons: List<Season>) : AnimeFilter.Group<Season>("Stagioni", seasons)
    private fun getSeasons() = listOf(
        Season("winter", "Inverno"),
        Season("spring", "Primavera"),
        Season("summer", "Estate"),
        Season("fall", "Autunno"),
        Season("unknown", "Sconosciuto"),
    )

    internal class Year(val id: String) : AnimeFilter.CheckBox(id)
    private class YearList(years: List<Year>) : AnimeFilter.Group<Year>("Anno di Uscita", years)
    private fun getYears() = listOf(
        Year("1966"), Year("1967"), Year("1969"), Year("1970"), Year("1973"),
        Year("1974"), Year("1975"), Year("1977"), Year("1978"), Year("1979"),
        Year("1980"), Year("1981"), Year("1982"), Year("1983"), Year("1984"),
        Year("1985"), Year("1986"), Year("1987"), Year("1988"), Year("1989"),
        Year("1990"), Year("1991"), Year("1992"), Year("1993"), Year("1994"),
        Year("1995"), Year("1996"), Year("1997"), Year("1998"), Year("1999"),
        Year("2000"), Year("2001"), Year("2002"), Year("2003"), Year("2004"),
        Year("2005"), Year("2006"), Year("2007"), Year("2008"), Year("2009"),
        Year("2010"), Year("2011"), Year("2012"), Year("2013"), Year("2014"),
        Year("2015"), Year("2016"), Year("2017"), Year("2018"), Year("2019"),
        Year("2020"), Year("2021"), Year("2022"), Year("2023"), Year("2024"),
        Year("2025"), Year("2026"),
    )

    internal class Type(val id: String, name: String) : AnimeFilter.CheckBox(name)
    private class TypeList(types: List<Type>) : AnimeFilter.Group<Type>("Tipo", types)
    private fun getTypes() = listOf(
        Type("0", "Anime"),
        Type("4", "Movie"),
        Type("1", "OVA"),
        Type("2", "ONA"),
        Type("3", "Special"),
        Type("5", "Music"),
    )

    internal class State(val id: String, name: String) : AnimeFilter.CheckBox(name)
    private class StateList(states: List<State>) : AnimeFilter.Group<State>("Stato", states)
    private fun getStates() = listOf(
        State("0", "In corso"),
        State("1", "Finito"),
        State("2", "Non rilasciato"),
        State("3", "Droppato"),
    )

    internal class Studio(val input: String, name: String) : AnimeFilter.Text(name)

    internal class Sub(val id: String, name: String) : AnimeFilter.CheckBox(name)
    private class SubList(subs: List<Sub>) : AnimeFilter.Group<Sub>("Sottotitoli", subs)
    private fun getSubs() = listOf(
        Sub("0", "Subbato"),
        Sub("1", "Doppiato"),
    )

    internal class Audio(val id: String, name: String) : AnimeFilter.CheckBox(name)
    private class AudioList(audios: List<Audio>) : AnimeFilter.Group<Audio>("Audio", audios)
    private fun getAudios() = listOf(
        Audio("jp", "Giapponese"),
        Audio("it", "Italiano"),
        Audio("ch", "Cinese"),
        Audio("kr", "Coreano"),
        Audio("en", "Inglese"),
    )

    private class OrderFilter :
        AnimeFilter.Select<String>(
            "Ordine",
            arrayOf(
                "Standard",
                "Ultime Aggiunte",
                "Lista A-Z",
                "Lista Z-A",
                "Più Vecchi",
                "Più Recenti",
                "Più Visti",
            ),
            0,
        )

    private fun getSearchParameters(filters: AnimeFilterList): String {
        var totalstring = ""

        filters.forEach { filter ->
            when (filter) {
                is GenreList -> {
                    filter.state.forEach { Genre ->
                        if (Genre.state) {
                            totalstring += if (Genre.id == "and") {
                                "&genre_mode=and"
                            } else {
                                "&genre=" + Genre.id
                            }
                        }
                    }
                }

                is SeasonList -> {
                    filter.state.forEach { Season ->
                        if (Season.state) {
                            totalstring += "&season=" + Season.id
                        }
                    }
                }

                is YearList -> {
                    filter.state.forEach { Year ->
                        if (Year.state) {
                            totalstring += "&year=" + Year.id
                        }
                    }
                }

                is TypeList -> {
                    filter.state.forEach { Type ->
                        if (Type.state) {
                            totalstring += "&type=" + Type.id
                        }
                    }
                }

                is StateList -> {
                    filter.state.forEach { State ->
                        if (State.state) {
                            totalstring += "&status=" + State.id
                        }
                    }
                }

                is Studio -> {
                    if (filter.state.isNotEmpty()) {
                        val studios = filter.state.split(",").toTypedArray()
                        for (x in studios.indices) {
                            totalstring += "&studio=" + studios[x]
                        }
                    }
                }

                is SubList -> {
                    filter.state.forEach { Sub ->
                        if (Sub.state) {
                            totalstring += "&dub=" + Sub.id
                        }
                    }
                }

                is AudioList -> {
                    filter.state.forEach { Audio ->
                        if (Audio.state) {
                            totalstring += "&language=" + Audio.id
                        }
                    }
                }

                is OrderFilter -> {
                    if (filter.values[filter.state] == "Standard") totalstring += "&sort=0"
                    if (filter.values[filter.state] == "Ultime Aggiunte") totalstring += "&sort=1"
                    if (filter.values[filter.state] == "Lista A-Z") totalstring += "&sort=2"
                    if (filter.values[filter.state] == "Lista Z-A") totalstring += "&sort=3"
                    if (filter.values[filter.state] == "Più Vecchi") totalstring += "&sort=4"
                    if (filter.values[filter.state] == "Più Recenti") totalstring += "&sort=5"
                    if (filter.values[filter.state] == "Più Visti") totalstring += "&sort=6"
                }

                else -> {}
            }
        }
        return totalstring
    }

    override fun getFilterList(): AnimeFilterList = AnimeFilterList(
        GenreList(getGenres()),
        SeasonList(getSeasons()),
        YearList(getYears()),
        TypeList(getTypes()),
        StateList(getStates()),
        AnimeFilter.Header("Usa la virgola per separare i diversi studio"),
        Studio("", "Studio"),
        SubList(getSubs()),
        AudioList(getAudios()),
        OrderFilter(),
    )

    // Preferences

    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        ListPreference(screen.context).apply {
            key = "preferred_quality"
            title = "Preferred quality"
            entries = arrayOf("1080p", "720p", "480p", "360p")
            entryValues = arrayOf("1080", "720", "480", "360")
            setDefaultValue("1080")
            summary = "%s"

            setOnPreferenceChangeListener { _, newValue ->
                val selected = newValue as String
                val index = findIndexOfValue(selected)
                val entry = entryValues[index] as String
                preferences.edit().putString(key, entry).commit()
            }
        }.also(screen::addPreference)

        ListPreference(screen.context).apply {
            key = "preferred_server"
            title = "Preferred server"
            entries = arrayOf("HentaiWorld", "StreamHide", "Doodstream", "StreamTape", "VidGuard", "Listeamed")
            entryValues = arrayOf("HentaiWorld", "StreamHide", "Doodstream", "StreamTape", "VidGuard", "Listeamed")
            setDefaultValue("HentaiWorld")
            summary = "%s"

            setOnPreferenceChangeListener { _, newValue ->
                val selected = newValue as String
                val index = findIndexOfValue(selected)
                val entry = entryValues[index] as String
                preferences.edit().putString(key, entry).commit()
            }
        }.also(screen::addPreference)
    }

    // Utilities

    @Serializable
    class ServerResponse(
        val grabber: String,
    )
}
