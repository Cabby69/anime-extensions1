package eu.kanade.tachiyomi.animeextension.it.newpornads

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

    override fun getFilterList(): AnimeFilterList = AnimeFilterList(
        CategoryGroup(getNewPornAdsCategories().map { CategoryOption(it) }),
    )

    private data class CategoryEntry(val label: String, val slug: String)
    private class CategoryOption(val entry: CategoryEntry) : AnimeFilter.CheckBox(entry.label)
    private class CategoryGroup(categories: List<CategoryOption>) : AnimeFilter.Group<CategoryOption>("Categorie", categories)

    private fun getNewPornAdsCategories(): List<CategoryEntry> = listOf(
        CategoryEntry("18-25", "18-25"),
        CategoryEntry("2024 Brazzers Videos", "2024-brazzers-videos"),
        CategoryEntry("2025 Brazzers Videos", "2025-brazzers-videos"),
        CategoryEntry("Actrices porno españolas", "actrices-porno-espanolas"),
        CategoryEntry("AF Referral", "af-referral"),
        CategoryEntry("AI Porn", "ai-porn"),
        CategoryEntry("aidra fox", "aidra-fox"),
        CategoryEntry("Alexa pearl daddario nudes", "alexa-pearl-daddario-nudes"),
        CategoryEntry("alexa pearl", "alexa-pearl"),
        CategoryEntry("Alexandra daddario nudes", "alexandra-daddario-nudes"),
        CategoryEntry("Amateur", "amateur"),
        CategoryEntry("Anal", "anal"),
        CategoryEntry("anal-hook", "anal-hook"),
        CategoryEntry("anal-queen", "anal-queen"),
        CategoryEntry("anal-slut", "anal-slut"),
        CategoryEntry("anal-whore", "anal-whore"),
        CategoryEntry("Angela white", "angela-white"),
        CategoryEntry("Angelina castro", "angelina-castro"),
        CategoryEntry("Animated sex", "animated-sex"),
        CategoryEntry("Annie knight", "annie-knight"),
        CategoryEntry("Arab", "arab"),
        CategoryEntry("Area51", "area51"),
        CategoryEntry("Aria lee porn", "aria-lee-porn"),
        CategoryEntry("aria lee", "aria-lee"),
        CategoryEntry("aria six", "aria-six"),
        CategoryEntry("Asia six", "asia-six"),
        CategoryEntry("Asian", "asian"),
        CategoryEntry("Asmr New Videos", "asmr-new-videos"),
        CategoryEntry("ASMR", "asmr"),
        CategoryEntry("Aubree valentine", "aubree-valentine"),
        CategoryEntry("babe", "babe"),
        CategoryEntry("Babes", "babes"),
        CategoryEntry("Babysitter", "babysitter"),
        CategoryEntry("BangBros", "bangbros"),
        CategoryEntry("Bareback", "bareback"),
        CategoryEntry("bbc porn", "bbc-porn"),
        CategoryEntry("bbc", "bbc"),
        CategoryEntry("BBW", "bbw"),
        CategoryEntry("BDSM", "bdsm"),
        CategoryEntry("Bear", "bear"),
        CategoryEntry("Behind The Scenes", "behind-the-scenes"),
        CategoryEntry("BellesaFilms", "bellesafilms"),
        CategoryEntry("BiEmpire", "biempire"),
        CategoryEntry("big ass anal", "big-ass-anal"),
        CategoryEntry("Big ass", "big-ass"),
        CategoryEntry("Big Boobs anal", "big-boobs-anal"),
        CategoryEntry("Big Boobs", "big-boobs"),
        CategoryEntry("Big Butts", "big-butts"),
        CategoryEntry("Big cock", "big-cock"),
        CategoryEntry("Big Dick", "big-dick"),
        CategoryEntry("Big natural tits", "big-natural-tits"),
        CategoryEntry("Big pussy", "big-pussy"),
        CategoryEntry("Big Tits World", "big-tits-world"),
        CategoryEntry("Big Tits", "big-tits"),
        CategoryEntry("big-booty", "big-booty"),
        CategoryEntry("big-butt", "big-butt"),
        CategoryEntry("big-clit", "big-clit"),
        CategoryEntry("Bigstr", "bigstr"),
        CategoryEntry("Bigtits", "bigtits"),
        CategoryEntry("black cock", "black-cock"),
        CategoryEntry("Black girl porn", "black-girl-porn"),
        CategoryEntry("Black", "black"),
        CategoryEntry("black-and-white", "black-and-white"),
        CategoryEntry("blair williams", "blair-williams"),
        CategoryEntry("bleach hntai", "bleach-hntai"),
        CategoryEntry("Blonde", "blonde"),
        CategoryEntry("Blowjob", "blowjob"),
        CategoryEntry("Bondage", "bondage"),
        CategoryEntry("Bonnie blue video", "bonnie-blue-video"),
        CategoryEntry("Boobs and tits sucking", "boobs-and-tits-sucking"),
        CategoryEntry("Boobshub", "boobshub"),
        CategoryEntry("boundhub", "boundhub"),
        CategoryEntry("Brazilian", "brazilian"),
        CategoryEntry("Brazzera", "brazzera"),
        CategoryEntry("Brazzers 2023", "brazzers-2023"),
        CategoryEntry("Brazzers 2024", "brazzers-2024"),
        CategoryEntry("Brazzers 2025 Latest Video", "brazzers-2025-latest-video"),
        CategoryEntry("Brazzers 2025", "brazzers-2025"),
        CategoryEntry("Brazzers 2026", "brazzers-2026"),
        CategoryEntry("Brazzers 2026", "bzz"),
        CategoryEntry("Brazzers Ads", "brazzers-ads"),
        CategoryEntry("Brazzers anal", "brazzers-anal"),
        CategoryEntry("Brazzers Babes", "brazzers-babes"),
        CategoryEntry("Brazzers big ass", "brazzers-big-ass"),
        CategoryEntry("Brazzers big cock", "brazzers-big-cock"),
        CategoryEntry("Brazzers Bigstr", "brazzers-bigstr"),
        CategoryEntry("Brazzers Bra", "brazzers-bra"),
        CategoryEntry("Brazzers cam", "brazzers-cam"),
        CategoryEntry("Brazzers casino", "brazzers-casino"),
        CategoryEntry("Brazzers chat​", "brazzers-chat"),
        CategoryEntry("Brazzers chatting", "brazzers-chatting"),
        CategoryEntry("Brazzers Free Videos", "brazzers-free-videos"),
        CategoryEntry("Brazzers HD Video", "brazzers-hd-video"),
        CategoryEntry("Brazzers hd", "brazzers-hd"),
        CategoryEntry("Brazzers home maid", "brazzers-home-maid"),
        CategoryEntry("Brazzers Hottest Videos", "brazzers-hottest-videos"),
        CategoryEntry("Brazzers lifetime", "brazzers-lifetime"),
        CategoryEntry("Brazzers like sites Videos", "brazzers-like-sites-videos"),
        CategoryEntry("Brazzers live", "brazzers-live"),
        CategoryEntry("Brazzers New", "brazzers-new"),
        CategoryEntry("Brazzers official site", "brazzers-official-site"),
        CategoryEntry("Brazzers porn 2023", "brazzers-porn-2023"),
        CategoryEntry("Brazzers pornos", "brazzers-pornos"),
        CategoryEntry("Brazzers similar sites videos", "brazzers-similar-sites-videos"),
        CategoryEntry("Brazzers today sex", "brazzers-today-sex"),
        CategoryEntry("Brazzers today", "brazzers-today"),
        CategoryEntry("Brazzers toys​ sex", "brazzers-toys-sex"),
        CategoryEntry("Brazzers webcam videos", "brazzers-webcam-videos"),
        CategoryEntry("Brazzers xxx", "brazzers-xxx"),
        CategoryEntry("Brazzers", "brazzers"),
        CategoryEntry("BrazzersVR", "brazzersvr"),
        CategoryEntry("bridgette b", "bridgette-b"),
        CategoryEntry("British", "british"),
        CategoryEntry("Bromo", "bromo"),
        CategoryEntry("Brunette", "brunette"),
        CategoryEntry("Bzz 2026", "bzz-2026"),
        CategoryEntry("Cameltoe xxx", "cameltoe-xxx"),
        CategoryEntry("Cams", "cams"),
        CategoryEntry("Canal porno", "canal-porno"),
        CategoryEntry("Carmen cazadora porn", "carmen-cazadora-porn"),
        CategoryEntry("Carmen Luvana", "carmen-luvana"),
        CategoryEntry("Carolina", "carolina"),
        CategoryEntry("Cartoons", "cartoons"),
        CategoryEntry("Casting", "casting"),
        CategoryEntry("Celebrity", "celebrity"),
        CategoryEntry("Cheerleader porn", "cheerleader-porn"),
        CategoryEntry("Christmas", "christmas"),
        CategoryEntry("Chubby", "chubby"),
        CategoryEntry("Claudia bavel porno E", "claudia-bavel-porno-e"),
        CategoryEntry("Claudia Bavel porno", "claudia-bavel-porno"),
        CategoryEntry("Closed Captions", "closed-captions"),
        CategoryEntry("college (18+)", "college-18"),
        CategoryEntry("College", "college"),
        CategoryEntry("Compilation", "compilation"),
        CategoryEntry("Coños Peludos porno E", "conos-peludos-porno-e"),
        CategoryEntry("Cosplay", "cosplay"),
        CategoryEntry("cowgirl", "cowgirl"),
        CategoryEntry("cream", "cream"),
        CategoryEntry("Creampie", "creampie"),
        CategoryEntry("Cuckhold on face", "cuckhold-on-face"),
        CategoryEntry("Cuckold", "cuckold"),
        CategoryEntry("culona", "culona"),
        CategoryEntry("cumload", "cumload"),
        CategoryEntry("Cumloader", "cumloader"),
        CategoryEntry("cumlouder", "cumlouder"),
        CategoryEntry("Cumshot", "cumshot"),
        CategoryEntry("cumshots on ebony", "cumshots-on-ebony"),
        CategoryEntry("Cunnilingus", "cunnilingus"),
        CategoryEntry("curvy", "curvy"),
        CategoryEntry("cute", "cute"),
        CategoryEntry("Czech", "czech"),
        CategoryEntry("Daddy", "daddy"),
        CategoryEntry("Daddy4K", "daddy4k"),
        CategoryEntry("Damion dayski", "damion-dayski"),
        CategoryEntry("Dating", "dating"),
        CategoryEntry("Dee williams bhabi porn", "dee-williams-bhabi-porn"),
        CategoryEntry("deep-throat", "deep-throat"),
        CategoryEntry("Desi actor porn", "desi-actor-porn"),
        CategoryEntry("Desi Aunty XXX", "desi-aunty-xxx"),
        CategoryEntry("Desi bhabhi porn", "desi-bhabhi-porn"),
        CategoryEntry("Desi Bhabhi Sex Videos", "desi-bhabhi-sex-videos"),
        CategoryEntry("Desi Masala XXX", "desi-masala-xxx"),
        CategoryEntry("Desi sex video", "desi-sex-video"),
        CategoryEntry("Desi", "desi"),
        CategoryEntry("Desi49 Videos", "desi49-videos"),
        CategoryEntry("Digital Playground", "digital-playground"),
        CategoryEntry("dilf", "dilf"),
        CategoryEntry("doggystyle", "doggystyle"),
        CategoryEntry("Dom/Sub", "dom-sub"),
        CategoryEntry("Double Penetration", "double-penetration"),
        CategoryEntry("Down purnell nude", "down-purnell-nude"),
        CategoryEntry("Down syndrome porn", "down-syndrome-porn"),
        CategoryEntry("Dutch", "dutch"),
        CategoryEntry("Ella purnell", "ella-purnell"),
        CategoryEntry("Erito", "erito"),
        CategoryEntry("Erome porn", "erome-porn"),
        CategoryEntry("EromeHub", "eromehub"),
        CategoryEntry("Euro", "euro"),
        CategoryEntry("Exclusive", "exclusive"),
        CategoryEntry("Face Sitting", "face-sitting"),
        CategoryEntry("facial-cumshot", "facial-cumshot"),
        CategoryEntry("FakeHub", "fakehub"),
        CategoryEntry("Family therapy porn", "family-therapy-porn"),
        CategoryEntry("FamilySinners", "familysinners"),
        CategoryEntry("Familystrokes", "familystrokes"),
        CategoryEntry("fat ass in porn", "fat-ass-in-porn"),
        CategoryEntry("Featured", "featured"),
        CategoryEntry("Feet", "feet"),
        CategoryEntry("Female Friendly", "female-friendly"),
        CategoryEntry("Femme", "femme"),
        CategoryEntry("Fetish", "fetish"),
        CategoryEntry("Fingering", "fingering"),
        CategoryEntry("First Time", "first-time"),
        CategoryEntry("Fisting", "fisting"),
        CategoryEntry("florence pugh nude", "florence-pugh-nude"),
        CategoryEntry("Foro porno", "foro-porno"),
        CategoryEntry("Fortnite sex", "fortnite-sex"),
        CategoryEntry("Free mobile porn", "free-mobile-porn"),
        CategoryEntry("Free Porn Videos", "free-porn-videos"),
        CategoryEntry("French", "french"),
        CategoryEntry("Fuck my wife", "fuck-my-wife"),
        CategoryEntry("Futanari", "futanari"),
        CategoryEntry("Gabe carter", "gabe-carter"),
        CategoryEntry("gabue carter", "gabue-carter"),
        CategoryEntry("Gaming", "gaming"),
        CategoryEntry("Gangbang", "gangbang"),
        CategoryEntry("Gay Bi Empire", "gay-bi-empire"),
        CategoryEntry("Gay Biphoria", "gay-biphoria"),
        CategoryEntry("Gay", "gay"),
        CategoryEntry("Gifted", "gifted"),
        CategoryEntry("Gigi dior", "gigi-dior"),
        CategoryEntry("Gigibunny", "gigibunny"),
        CategoryEntry("gigiibunny", "gigiibunny"),
        CategoryEntry("Gilfed", "gilfed"),
        CategoryEntry("Gina gerson porn", "gina-gerson-porn"),
        CategoryEntry("gina gerson", "gina-gerson"),
        CategoryEntry("Golden Shower", "golden-shower"),
        CategoryEntry("Group Sex", "group-sex"),
        CategoryEntry("Group", "group"),
        CategoryEntry("Haley nicole", "haley-nicole"),
        CategoryEntry("Handjob", "handjob"),
        CategoryEntry("handsome-man", "handsome-man"),
        CategoryEntry("hard sex", "hard-sex"),
        CategoryEntry("hardcore anál", "hardcore-anal"),
        CategoryEntry("Hardcore", "hardcore"),
        CategoryEntry("Harley quinn 34", "harley-quinn-34"),
        CategoryEntry("harley quinn r34", "harley-quinn-r34"),
        CategoryEntry("Hazel hayley", "hazel-hayley"),
        CategoryEntry("hazey haley", "hazey-haley"),
        CategoryEntry("HD Porn", "hd-porn"),
        CategoryEntry("HD Videos", "hd-videos"),
        CategoryEntry("HD", "hd"),
        CategoryEntry("Hentai - Uncensored", "hentai-uncensored"),
        CategoryEntry("Hentai Male", "hentai-male"),
        CategoryEntry("Hentai Pros", "hentai-pros"),
        CategoryEntry("Hentai", "hentai"),
        CategoryEntry("Hindi Porn Video", "hindi-porn-video"),
        CategoryEntry("Hindi Sex Stories", "hindi-sex-stories"),
        CategoryEntry("home porn king", "home-porn-king"),
        CategoryEntry("Hot girls naked", "hot-girls-naked"),
        CategoryEntry("hot grils pron", "hot-grils-pron"),
        CategoryEntry("Hot milfs naked", "hot-milfs-naked"),
        CategoryEntry("hot milfs", "hot-milfs"),
        CategoryEntry("Hot pornbabe", "hot-pornbabe"),
        CategoryEntry("hot sex", "hot-sex"),
        CategoryEntry("Hotmilfs", "hotmilfs"),
        CategoryEntry("Icon Male", "icon-male"),
        CategoryEntry("IGaming", "igaming"),
        CategoryEntry("India summer", "india-summer"),
        CategoryEntry("Indian Aunty", "indian-aunty"),
        CategoryEntry("Indian Desi Porn", "indian-desi-porn"),
        CategoryEntry("Indian jada stevens", "indian-jada-stevens"),
        CategoryEntry("Indian", "indian"),
        CategoryEntry("Interracial", "interracial"),
        CategoryEntry("Jada stevens", "jada-stevens"),
        CategoryEntry("japanese girl porn", "japanese-girl-porn"),
        CategoryEntry("japanese mom porn", "japanese-mom-porn"),
        CategoryEntry("Japanese", "japanese"),
        CategoryEntry("Jasmine sherni", "jasmine-sherni"),
        CategoryEntry("Jav porn", "jav-porn"),
        CategoryEntry("Johnny Rapid", "johnny-rapid"),
        CategoryEntry("Johnny Sins", "johnny-sins"),
        CategoryEntry("Joymii", "joymii"),
        CategoryEntry("Julie cash", "julie-cash"),
        CategoryEntry("just for fans", "just-for-fans"),
        CategoryEntry("Justthegays", "justthegays"),
        CategoryEntry("Kate winslet nude", "kate-winslet-nude"),
        CategoryEntry("Katie kush", "katie-kush"),
        CategoryEntry("Latina anal", "latina-anal"),
        CategoryEntry("Latina", "latina"),
        CategoryEntry("Latinas gayporno", "latinas-gayporno"),
        CategoryEntry("Latino", "latino"),
        CategoryEntry("Lesbian", "lesbian"),
        CategoryEntry("Lexi luna porn", "lexi-luna-porn"),
        CategoryEntry("Lezdombliss", "lezdombliss"),
        CategoryEntry("LilHumpers", "lilhumpers"),
        CategoryEntry("LillHumpers", "lillhumpers"),
        CategoryEntry("Lilly lar mar", "lilly-lar-mar"),
        CategoryEntry("Lily phillips naked", "lily-phillips-naked"),
        CategoryEntry("Lily phillips nude", "lily-phillips-nude"),
        CategoryEntry("Lily phillips porn", "lily-phillips-porn"),
        CategoryEntry("lindsey lee porn", "lindsey-lee-porn"),
        CategoryEntry("Lipstick", "lipstick"),
        CategoryEntry("LISA ANN", "lisa-ann"),
        CategoryEntry("Little puck", "little-puck"),
        CategoryEntry("Liz cambage nude", "liz-cambage-nude"),
        CategoryEntry("Look At Her Now", "look-at-her-now"),
        CategoryEntry("Lucie wilde", "lucie-wilde"),
        CategoryEntry("MaleAccess", "maleaccess"),
        CategoryEntry("Mandy muse porn", "mandy-muse-porn"),
        CategoryEntry("Manga porn E", "manga-porn-e"),
        CategoryEntry("Margot robbie naked", "margot-robbie-naked"),
        CategoryEntry("Massage pornmovie", "massage-pornmovie"),
        CategoryEntry("Massage", "massage"),
        CategoryEntry("Masturbation", "masturbation"),
        CategoryEntry("Matthew Camp", "matthew-camp"),
        CategoryEntry("MatthewCamp", "matthewcamp"),
        CategoryEntry("Mature nl", "mature-nl"),
        CategoryEntry("maturenl", "maturenl"),
        CategoryEntry("Maximo Garcia", "maximo-garcia"),
        CategoryEntry("Megan fox nude", "megan-fox-nude"),
        CategoryEntry("Mellanie monroe porn", "mellanie-monroe-porn"),
        CategoryEntry("Melody marks porn", "melody-marks-porn"),
        CategoryEntry("Men", "men"),
        CategoryEntry("MetroHD", "metrohd"),
        CategoryEntry("Mexican porni", "mexican-porni"),
        CategoryEntry("Mia khalifa real name", "mia-khalifa-real-name"),
        CategoryEntry("Milf", "anal-viral"),
        CategoryEntry("MILF", "milf"),
        CategoryEntry("MILFED", "milfed"),
        CategoryEntry("Milfy", "milfy"),
        CategoryEntry("missa x", "missa-x"),
        CategoryEntry("Mofos x", "mofos-x"),
        CategoryEntry("Mofos", "mofos"),
        CategoryEntry("Mom comes first", "mom-comes-first"),
        CategoryEntry("Mom like big", "mom-like-big"),
        CategoryEntry("Mom pov", "mom-pov"),
        CategoryEntry("Mommy", "mommy"),
        CategoryEntry("Momos x", "momos-x"),
        CategoryEntry("Moms fucking", "moms-fucking"),
        CategoryEntry("moms fuckung", "moms-fuckung"),
        CategoryEntry("Momswap", "momswap"),
        CategoryEntry("mr lucky pov", "mr-lucky-pov"),
        CategoryEntry("Mr luckypov", "mr-luckypov"),
        CategoryEntry("multiple-cumshots", "multiple-cumshots"),
        CategoryEntry("multiple-orgasms", "multiple-orgasms"),
        CategoryEntry("Muscle", "muscle"),
        CategoryEntry("My Dirty Hobby", "my-dirty-hobby"),
        CategoryEntry("My perv family", "my-perv-family"),
        CategoryEntry("myfriendsfeet", "myfriendsfeet"),
        CategoryEntry("Mylf", "mylf"),
        CategoryEntry("mypervyfamily", "mypervyfamily"),
        CategoryEntry("Naughty a.eruca", "naughty-a-eruca"),
        CategoryEntry("Naughty America", "naughty-america"),
        CategoryEntry("New Brazz", "new-brazz"),
        CategoryEntry("New Brazzers Ads", "new-brazzers-ads"),
        CategoryEntry("New Porn Ads", "new-porn-ads"),
        CategoryEntry("Newbrazz", "newbrazz"),
        CategoryEntry("Noir Male", "noir-male"),
        CategoryEntry("Nude bhabhi", "nude-bhabhi"),
        CategoryEntry("Nude wife", "nude-wife"),
        CategoryEntry("Nutaku", "nutaku"),
        CategoryEntry("Nutra", "nutra"),
        CategoryEntry("OKxxx", "okxxx"),
        CategoryEntry("Old/Young", "old-young"),
        CategoryEntry("Online brazzers com", "online-brazzers-com"),
        CategoryEntry("Only porn", "only-porn"),
        CategoryEntry("Orgasm", "orgasm"),
        CategoryEntry("Orgy", "orgy"),
        CategoryEntry("Papi", "papi"),
        CategoryEntry("Passionate", "passionate"),
        CategoryEntry("Pawg", "pawg"),
        CategoryEntry("Perfect girl girl porn", "perfect-girl-girl-porn"),
        CategoryEntry("Perfect porn", "perfect-porn"),
        CategoryEntry("petite", "petite"),
        CategoryEntry("Pissing", "pissing"),
        CategoryEntry("Podcast", "podcast"),
        CategoryEntry("Popular With Women", "popular-with-women"),
        CategoryEntry("Porn 2027", "porn-2027"),
        CategoryEntry("Porn in stepmom", "porn-in-stepmom"),
        CategoryEntry("Porn Stars", "porn-stars"),
        CategoryEntry("pornass big", "pornass-big"),
        CategoryEntry("Pornmass big", "pornmass-big"),
        CategoryEntry("Porno españolas E", "porno-espanolas-e"),
        CategoryEntry("Porno tetonas E", "porno-tetonas-e"),
        CategoryEntry("pornô trio", "porno-trio"),
        CategoryEntry("Pornstar martini", "pornstar-martini"),
        CategoryEntry("Pornstar", "pornstar"),
        CategoryEntry("Pornstars parody", "pornstars-parody"),
        CategoryEntry("Pornstars today", "pornstars-today"),
        CategoryEntry("Porntn", "porntn"),
        CategoryEntry("Post", "post"),
        CategoryEntry("POV", "pov"),
        CategoryEntry("Private", "private"),
        CategoryEntry("property sex", "property-sex"),
        CategoryEntry("PropertySex", "propertysex"),
        CategoryEntry("Public sex", "public-sex"),
        CategoryEntry("Public", "public"),
        CategoryEntry("Pure Taboo", "pure-taboo"),
        CategoryEntry("puretaboo", "puretaboo"),
        CategoryEntry("Pussy fucking", "pussy-fucking"),
        CategoryEntry("Pussy Licking", "pussy-licking"),
        CategoryEntry("Queer", "queer"),
        CategoryEntry("Real cheating porn", "real-cheating-porn"),
        CategoryEntry("real teacher porn", "real-teacher-porn"),
        CategoryEntry("Reality Dudes", "reality-dudes"),
        CategoryEntry("Reality Kings", "reality-kings"),
        CategoryEntry("Reality", "reality"),
        CategoryEntry("Realitykings", "realitykings"),
        CategoryEntry("real-orgasm", "real-orgasm"),
        CategoryEntry("Realty nude", "realty-nude"),
        CategoryEntry("Redhead", "redhead"),
        CategoryEntry("riding creampie", "riding-creampie"),
        CategoryEntry("Riley reid", "riley-reid"),
        CategoryEntry("Romantic", "romantic"),
        CategoryEntry("Rough Sex", "rough-sex"),
        CategoryEntry("Samanthar conner", "samanthar-conner"),
        CategoryEntry("Sara blonde", "sara-blonde"),
        CategoryEntry("Savannah sixx", "savannah-sixx"),
        CategoryEntry("School", "school"),
        CategoryEntry("schoolgirl", "schoolgirl"),
        CategoryEntry("Scissoring", "scissoring"),
        CategoryEntry("Sean Cody", "sean-cody"),
        CategoryEntry("Seexavi binf", "seexavi-binf"),
        CategoryEntry("seexi vedio", "seexi-vedio"),
        CategoryEntry("sex videos indian s", "sex-videos-indian-s"),
        CategoryEntry("Sexmex", "sexmex"),
        CategoryEntry("Sexo casero", "sexo-casero"),
        CategoryEntry("Sexo porn", "sexo-porn"),
        CategoryEntry("Sexy", "sexy"),
        CategoryEntry("SexyHub", "sexyhub"),
        CategoryEntry("SFW", "sfw"),
        CategoryEntry("Shaved pussy", "shaved-pussy"),
        CategoryEntry("She freaky", "she-freaky"),
        CategoryEntry("Shemaletube", "shemaletube"),
        CategoryEntry("She's freaky", "shes-freaky"),
        CategoryEntry("Sisi rose", "sisi-rose"),
        CategoryEntry("skinny", "skinny"),
        CategoryEntry("Skylar maexo onlyfans", "skylar-maexo-onlyfans"),
        CategoryEntry("Small Tits", "small-tits"),
        CategoryEntry("Solo Female", "solo-female"),
        CategoryEntry("Solo Male", "solo-male"),
        CategoryEntry("Sophia locke", "sophia-locke"),
        CategoryEntry("Spicevids", "spicevids"),
        CategoryEntry("Squirt", "squirt"),
        CategoryEntry("Squirted", "squirted"),
        CategoryEntry("step daddy porn", "step-daddy-porn"),
        CategoryEntry("Step mom lovers", "step-mom-lovers"),
        CategoryEntry("Step Mom", "step-mom"),
        CategoryEntry("StepMom", "stepmom"),
        CategoryEntry("Straight Guys", "straight-guys"),
        CategoryEntry("Stud", "stud"),
        CategoryEntry("submissive porn", "submissive-porn"),
        CategoryEntry("Sydney sweeney sex scene", "sydney-sweeney-sex-scene"),
        CategoryEntry("Taboo Amateurs", "taboo-amateurs"),
        CategoryEntry("Taboo Male", "taboo-male"),
        CategoryEntry("Taboo", "taboo"),
        CategoryEntry("Tasty blacks", "tasty-blacks"),
        CategoryEntry("Tattooed Men", "tattooed-men"),
        CategoryEntry("Tattoos", "tattoos"),
        CategoryEntry("Teacher", "teacher"),
        CategoryEntry("Teen fuck", "teen-fuck"),
        CategoryEntry("Teen", "teen"),
        CategoryEntry("teenagers in nude", "teenagers-in-nude"),
        CategoryEntry("Thai", "thai"),
        CategoryEntry("Threesome daphne", "threesome-daphne"),
        CategoryEntry("Threesome", "threesome"),
        CategoryEntry("TikTok Porn", "tiktok-porn"),
        CategoryEntry("timtales", "timtales"),
        CategoryEntry("tits naked", "tits-naked"),
        CategoryEntry("Toys", "toys"),
        CategoryEntry("Trans Angels", "trans-angels"),
        CategoryEntry("Trans Lesbian", "trans-lesbian"),
        CategoryEntry("Transsensual", "transsensual"),
        CategoryEntry("Tribbing", "tribbing"),
        CategoryEntry("Tries kelly dunn", "tries-kelly-dunn"),
        CategoryEntry("Tushy com", "tushy-com"),
        CategoryEntry("Tushy", "tushy"),
        CategoryEntry("Twink (18+)", "twink-18"),
        CategoryEntry("Twink Pop", "twink-pop"),
        CategoryEntry("Twisted Families", "twisted-families"),
        CategoryEntry("Twistys anal", "twistys-anal"),
        CategoryEntry("Twistys", "twistys"),
        CategoryEntry("Uncategorized", "uncategorized"),
        CategoryEntry("Up Comming", "up-comming"),
        CategoryEntry("Upcoming videos", "upcoming-videos"),
        CategoryEntry("Valeria steele", "valeria-steele"),
        CategoryEntry("VAN WYlde", "van-wylde"),
        CategoryEntry("Vanessa hudgens nude", "vanessa-hudgens-nude"),
        CategoryEntry("Vard", "vard"),
        CategoryEntry("Verified Amateurs", "verified-amateurs"),
        CategoryEntry("Victoria justice porn", "victoria-justice-porn"),
        CategoryEntry("Video Asmr Porn", "video-asmr-porn"),
        CategoryEntry("Videos pornosaceros", "videos-pornosaceros"),
        CategoryEntry("Village Sex MMS", "village-sex-mms"),
        CategoryEntry("Vintage", "vintage"),
        CategoryEntry("Virtual Reality", "virtual-reality"),
        CategoryEntry("Watch pussied", "watch-pussied"),
        CategoryEntry("Watershed", "watershed"),
        CategoryEntry("Webcam", "webcam"),
        CategoryEntry("wet pussied", "wet-pussied"),
        CategoryEntry("Wet Pussy", "wet-pussy"),
        CategoryEntry("What boys want", "what-boys-want"),
        CategoryEntry("WhyNotBi", "whynotbi"),
        CategoryEntry("wife swaping pron", "wife-swaping-pron"),
        CategoryEntry("Wife swapping pron", "wife-swapping-pron"),
        CategoryEntry("wifelovers", "wifelovers"),
        CategoryEntry("Wifer khan porn", "wifer-khan-porn"),
        CategoryEntry("Wifesvers", "wifesvers"),
        CategoryEntry("wild-sex", "wild-sex"),
        CategoryEntry("www porn hut", "www-porn-hut"),
        CategoryEntry("Yasmin khan porn", "yasmin-khan-porn"),
        CategoryEntry("Yiny on porn", "yiny-on-porn"),
        CategoryEntry("you porn", "you-porn"),
        CategoryEntry("Younizz", "younizz"),
        CategoryEntry("Zoey holloway", "zoey-holloway"),
        CategoryEntry("💙OnlyFans", "onlyfans"),
    )
}
