package eu.kanade.tachiyomi.animeextension.it.okxxx

import eu.kanade.tachiyomi.animesource.model.AnimeFilter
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

        thumbnail_url = thumb?.trim()
    }

    // --- CATALOGO / RICERCA ---

    override fun popularAnimeRequest(page: Int): Request {
        val url = if (page <= 1) "$siteUrl/category/cheating/" else "$siteUrl/category/cheating/page/$page/"
        return GET(url, headers)
    }

    override fun popularAnimeParse(response: Response): AnimesPage = parseVideoPage(response)

    override fun latestUpdatesRequest(page: Int): Request {
        val url = if (page <= 1) "$siteUrl/" else "$siteUrl/page/$page/"
        return GET(url, headers)
    }

    override fun latestUpdatesParse(response: Response): AnimesPage = parseVideoPage(response)

    override fun searchAnimeRequest(page: Int, query: String, filters: AnimeFilterList): Request {
        val selectedCategory = filters.filterIsInstance<CategoryGroup>()
            .firstOrNull()
            ?.state
            ?.firstOrNull { it.state }
            ?.entry

        if (selectedCategory != null && query.isBlank()) {
            val slug = selectedCategory.slug.trim('/')
            val url = if (page <= 1) {
                "$siteUrl/category/$slug/"
            } else {
                "$siteUrl/category/$slug/page/$page/"
            }
            return GET(url, headers)
        }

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
        val tagsList = doc.select("div.video-tags div.tags-list a.label")
            .mapNotNull { el ->
                el.attr("title").trim().ifBlank { el.text().trim() }.takeIf { it.isNotBlank() }
            }
            .distinct()

        return SAnime.create().apply {
            title = doc.selectFirst("h1")?.text()?.trim() ?: "Video"
            description = doc.selectFirst("meta[itemprop=description]")?.attr("content")?.trim()
            thumbnail_url = doc.selectFirst("meta[itemprop=thumbnailUrl]")?.attr("content")?.trim()
            genre = tagsList.joinToString(", ").takeIf { it.isNotBlank() }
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

    override fun getFilterList(): AnimeFilterList = AnimeFilterList(
        CategoryGroup(getOkxxxCategories().map { CategoryOption(it) }),
    )

    private data class CategoryEntry(val label: String, val slug: String)
    private class CategoryOption(val entry: CategoryEntry) : AnimeFilter.CheckBox(entry.label)
    private class CategoryGroup(categories: List<CategoryOption>) : AnimeFilter.Group<CategoryOption>("Categorie", categories)

    private fun getOkxxxCategories(): List<CategoryEntry> = listOf(
        CategoryEntry("18-25", "18-25"),
        CategoryEntry("2025 Brazzers Videos", "2025-brazzers-videos"),
        CategoryEntry("26-35", "26-35"),
        CategoryEntry("36-45", "36-45"),
        CategoryEntry("46+", "46"),
        CategoryEntry("AF Referral", "af-referral"),
        CategoryEntry("aidra fox", "aidra-fox"),
        CategoryEntry("Amateur", "amateur"),
        CategoryEntry("American", "american"),
        CategoryEntry("Anal Creampie", "anal-creampie"),
        CategoryEntry("Anal viral", "anal-viral"),
        CategoryEntry("Anal", "anal"),
        CategoryEntry("Anime", "anime"),
        CategoryEntry("Arab", "arab"),
        CategoryEntry("Asian", "asian"),
        CategoryEntry("BBW", "bbw"),
        CategoryEntry("BDSM", "bdsm"),
        CategoryEntry("Big Ass", "big-ass"),
        CategoryEntry("Big Tits", "big-tits"),
        CategoryEntry("big-booty", "big-booty"),
        CategoryEntry("big-butt", "big-butt"),
        CategoryEntry("big-cock", "big-cock"),
        CategoryEntry("Bisexual", "bisexual"),
        CategoryEntry("Blonde", "blonde"),
        CategoryEntry("Blowjob", "blowjob"),
        CategoryEntry("Bondage", "bondage"),
        CategoryEntry("Brazilian", "brazilian"),
        CategoryEntry("Brazzera", "brazzera"),
        CategoryEntry("Brazzers 2025 Latest Video", "brazzers-2025-latest-video"),
        CategoryEntry("Brazzers 2025", "brazzers-2025"),
        CategoryEntry("Brazzers 2026", "brazzers-2026"),
        CategoryEntry("Brazzers Ads", "brazzers-ads"),
        CategoryEntry("Brazzers cam", "brazzers-cam"),
        CategoryEntry("Brazzers HD Video", "brazzers-hd-video"),
        CategoryEntry("Brazzers hd", "brazzers-hd"),
        CategoryEntry("Brazzers lifetime", "brazzers-lifetime"),
        CategoryEntry("Brazzers New", "brazzers-new"),
        CategoryEntry("Brazzers xxx", "brazzers-xxx"),
        CategoryEntry("Brazzers", "brazzers"),
        CategoryEntry("Bromo", "bromo"),
        CategoryEntry("Brunette", "brunette"),
        CategoryEntry("Bzz 2026", "bzz-2026"),
        CategoryEntry("Bzz", "bzz"),
        CategoryEntry("Cams", "cams"),
        CategoryEntry("Canadian", "canadian"),
        CategoryEntry("carmen luvana", "carmen-luvana"),
        CategoryEntry("Casting", "casting"),
        CategoryEntry("Cheating", "cheating"),
        CategoryEntry("college (18+)", "college-18"),
        CategoryEntry("College", "college"),
        CategoryEntry("Compilation", "compilation"),
        CategoryEntry("Cosplay", "cosplay"),
        CategoryEntry("cowgirl", "cowgirl"),
        CategoryEntry("cream", "cream"),
        CategoryEntry("Creampie", "creampie"),
        CategoryEntry("cuckhold", "cuckhold"),
        CategoryEntry("Cuckold", "cuckold"),
        CategoryEntry("culona", "culona"),
        CategoryEntry("Cumshot", "cumshot"),
        CategoryEntry("curvy", "curvy"),
        CategoryEntry("cute", "cute"),
        CategoryEntry("Czech", "czech"),
        CategoryEntry("Daddy", "daddy"),
        CategoryEntry("Dating", "dating"),
        CategoryEntry("Deepthroat", "deepthroat"),
        CategoryEntry("Desi", "desi"),
        CategoryEntry("Doggy Style", "doggy-style"),
        CategoryEntry("Double Penetration", "double-penetration"),
        CategoryEntry("Ebony", "ebony"),
        CategoryEntry("Erito", "erito"),
        CategoryEntry("Euro", "euro"),
        CategoryEntry("European", "european"),
        CategoryEntry("Exclusive", "exclusive"),
        CategoryEntry("Exhibitionist", "exhibitionist"),
        CategoryEntry("Facial", "facial"),
        CategoryEntry("Fake Tits", "fake-tits"),
        CategoryEntry("FakeHub", "fakehub"),
        CategoryEntry("Featured", "featured"),
        CategoryEntry("Fetish", "fetish"),
        CategoryEntry("Fisting", "fisting"),
        CategoryEntry("Fitness", "fitness"),
        CategoryEntry("Footjob", "footjob"),
        CategoryEntry("free mobile porn", "free-mobile-porn"),
        CategoryEntry("Free Porn Videos", "free-porn-videos"),
        CategoryEntry("French", "french"),
        CategoryEntry("Futanari", "futanari"),
        CategoryEntry("gabue carter", "gabue-carter"),
        CategoryEntry("Gagging", "gagging"),
        CategoryEntry("Gangbang", "gangbang"),
        CategoryEntry("Gay", "gay"),
        CategoryEntry("German", "german"),
        CategoryEntry("Gilfed", "gilfed"),
        CategoryEntry("Granny", "granny"),
        CategoryEntry("Group Sex", "group-sex"),
        CategoryEntry("Gym", "gym"),
        CategoryEntry("Handjob", "handjob"),
        CategoryEntry("hard sex", "hard-sex"),
        CategoryEntry("Hardcore", "hardcore"),
        CategoryEntry("HD Videos", "hd-videos"),
        CategoryEntry("HD", "hd"),
        CategoryEntry("Hentai", "hentai"),
        CategoryEntry("Hidden Camera", "hidden-camera"),
        CategoryEntry("hot milfs", "hot-milfs"),
        CategoryEntry("hot sex", "hot-sex"),
        CategoryEntry("Icon Male", "icon-male"),
        CategoryEntry("IGaming", "igaming"),
        CategoryEntry("Indian", "indian"),
        CategoryEntry("Interracial", "interracial"),
        CategoryEntry("Interview", "interview"),
        CategoryEntry("Italian", "italian"),
        CategoryEntry("Japanese", "japanese"),
        CategoryEntry("Jav porn", "jav-porn"),
        CategoryEntry("Korean", "korean"),
        CategoryEntry("Latest Porn Videos", "latest-porn-videos"),
        CategoryEntry("latina anal", "latina-anal"),
        CategoryEntry("Latina", "latina"),
        CategoryEntry("Lesbian", "lesbian"),
        CategoryEntry("lindsey lee porn", "lindsey-lee-porn"),
        CategoryEntry("Maid", "maid"),
        CategoryEntry("Massage", "massage"),
        CategoryEntry("Masturbation", "masturbation"),
        CategoryEntry("Mature", "mature"),
        CategoryEntry("maturenl", "maturenl"),
        CategoryEntry("Men", "men"),
        CategoryEntry("MILF", "milf"),
        CategoryEntry("MILFED", "milfed"),
        CategoryEntry("Military", "military"),
        CategoryEntry("missa x", "missa-x"),
        CategoryEntry("Missionary", "missionary"),
        CategoryEntry("Mylf", "mylf"),
        CategoryEntry("Natural Tits", "natural-tits"),
        CategoryEntry("Newbrazz", "newbrazz"),
        CategoryEntry("Nurse", "nurse"),
        CategoryEntry("Nutra", "nutra"),
        CategoryEntry("Office", "office"),
        CategoryEntry("Only porn", "only-porn"),
        CategoryEntry("Onlyfans", "onlyfans"),
        CategoryEntry("Orgy", "orgy"),
        CategoryEntry("Outdoor", "outdoor"),
        CategoryEntry("Papi", "papi"),
        CategoryEntry("Petite", "petite"),
        CategoryEntry("Police", "police"),
        CategoryEntry("Porn 2027", "porn-2027"),
        CategoryEntry("pornass big", "pornass-big"),
        CategoryEntry("pornô trio", "porno-trio"),
        CategoryEntry("POV", "pov"),
        CategoryEntry("Public", "public"),
        CategoryEntry("Reality", "reality"),
        CategoryEntry("Redhead", "redhead"),
        CategoryEntry("Reverse Cowgirl", "reverse-cowgirl"),
        CategoryEntry("Rimming", "rimming"),
        CategoryEntry("Roleplay", "roleplay"),
        CategoryEntry("Romantic", "romantic"),
        CategoryEntry("Rough Sex", "rough-sex"),
        CategoryEntry("Russian", "russian"),
        CategoryEntry("Schoolgirl", "schoolgirl"),
        CategoryEntry("Secretary", "secretary"),
        CategoryEntry("seexi vedio", "seexi-vedio"),
        CategoryEntry("sex videos indian s", "sex-videos-indian-s"),
        CategoryEntry("Shemale", "shemale"),
        CategoryEntry("Slim", "slim"),
        CategoryEntry("Small Tits", "small-tits"),
        CategoryEntry("Softcore", "softcore"),
        CategoryEntry("Solo", "solo"),
        CategoryEntry("Spanish", "spanish"),
        CategoryEntry("Spit Roast", "spit-roast"),
        CategoryEntry("Sporty", "sporty"),
        CategoryEntry("Squirt", "squirt"),
        CategoryEntry("Squirted", "squirted"),
        CategoryEntry("Standing", "standing"),
        CategoryEntry("Step mom lovers", "step-mom-lovers"),
        CategoryEntry("Step Mom", "step-mom"),
        CategoryEntry("Step Sister", "step-sister"),
        CategoryEntry("Stepmom", "stepmom"),
        CategoryEntry("Strap-on", "strap-on"),
        CategoryEntry("Swinger", "swinger"),
        CategoryEntry("Taboo Male", "taboo-male"),
        CategoryEntry("Tall", "tall"),
        CategoryEntry("Teacher", "teacher"),
        CategoryEntry("Teen (18+)", "teen-18"),
        CategoryEntry("Threesome", "threesome"),
        CategoryEntry("Toys", "toys"),
        CategoryEntry("Trans", "trans"),
        CategoryEntry("Uniform", "uniform"),
        CategoryEntry("Voyeur", "voyeur"),
        CategoryEntry("wife swaping pron", "wife-swaping-pron"),
        CategoryEntry("Wife", "wife"),
        CategoryEntry("wifelovers", "wifelovers"),
        CategoryEntry("Yoga", "yoga"),
        CategoryEntry("you porn", "you-porn"),
        CategoryEntry("Young", "young"),
    )
}
