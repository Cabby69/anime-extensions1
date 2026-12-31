package eu.kanade.tachiyomi.animeextension.all.streamingcommunity

import eu.kanade.tachiyomi.animesource.model.AnimeFilter
import keiyoushi.lib.i18n.Intl
import okhttp3.HttpUrl
import java.util.Calendar

internal object Filters {

    class FeaturedFilter(intl: Intl, val uri: String = "genere") :
        UriPartFilter(
            intl["featured"],
            arrayOf(
                Pair("<select>", ""),
                Pair(intl["action"], "Azione"),
                Pair(intl["action_adventure"], "Action & Adventure"),
                Pair(intl["adventure"], "Avventura"),
                Pair(intl["animation"], "Animazione"),
                Pair(intl["comedy"], "Commedia"),
                Pair(intl["crime"], "Crime"),
                Pair(intl["documentary"], "Documentario"),
                Pair(intl["drama"], "Drammatico"),
                Pair(intl["family"], "Famiglia"),
                Pair(intl["fantasy"], "Fantasy"),
                Pair(intl["history"], "Storia"),
                Pair(intl["horror"], "Horror"),
                Pair(intl["korean_drama"], "K-Drama"),
                Pair(intl["music"], "Musicale"),
                Pair(intl["mystery"], "Mistero"),
                Pair(intl["romance"], "Romantico"),
                Pair(intl["science_fiction"], "Fantascienza"),
                Pair(intl["thriller"], "Thriller"),
                Pair(intl["war"], "Guerra"),
                Pair(intl["western"], "Western"),
            ),
        )

    class GenresFilter(intl: Intl, uri: String = "genere") :
        UriMultiSelectFilter(
            intl["genres"],
            uri,
            arrayOf(
                Pair(intl["action"], "Azione"),
                Pair(intl["action_adventure"], "Action & Adventure"),
                Pair(intl["adventure"], "Avventura"),
                Pair(intl["animation"], "Animazione"),
                Pair(intl["comedy"], "Commedia"),
                Pair(intl["crime"], "Crime"),
                Pair(intl["documentary"], "Documentario"),
                Pair(intl["drama"], "Drammatico"),
                Pair(intl["family"], "Famiglia"),
                Pair(intl["fantasy"], "Fantasy"),
                Pair(intl["history"], "Storia"),
                Pair(intl["horror"], "Horror"),
                Pair(intl["kids"], "Bambini"),
                Pair(intl["korean_drama"], "K-Drama"),
                Pair(intl["music"], "Musicale"),
                Pair(intl["mystery"], "Mistero"),
                Pair(intl["reality"], "Reality"),
                Pair(intl["romance"], "Romantico"),
                Pair(intl["science_fiction"], "Fantascienza"),
                Pair(intl["thriller"], "Thriller"),
                Pair(intl["war"], "Guerra"),
                Pair(intl["western"], "Western"),
            ),
        )

    class CountryFilter(intl: Intl, uri: String = "paese") :
        UriMultiSelectFilter(
            "Paese",
            uri,
            arrayOf(
                Pair("Italia", "Italy"),
                Pair("Stati Uniti", "United States"),
                Pair("Giappone", "Japan"),
                Pair("Regno Unito", "United Kingdom"),
                Pair("Francia", "France"),
                Pair("Germania", "Germany"),
                Pair("Spagna", "Spain"),
                Pair("Corea del Sud", "South Korea"),
                Pair("Cina", "China"),
                Pair("Danimarca", "Denmark"),
            ),
        )

    class SortFilter(intl: Intl, val uri: String = "sort") :
        UriPartFilter(
            intl["sort_by"],
            arrayOf(
                Pair("Data di aggiornamento", "Data di aggiornamento"),
                Pair("Momento", "Momento"),
                Pair("Anno", "Anno"),
                Pair("Valutazione", "Valutazione"),
                Pair("Popolarità", "Popolarità"),
            ),
        )

    class YearFilter(intl: Intl, val uri: String = "anno") :
        UriPartFilter(
            intl["year"],
            arrayOf(Pair("<select>", "")) +
                (Calendar.getInstance().get(Calendar.YEAR) downTo 1970).map {
                    Pair(it.toString(), it.toString())
                },
        )

    class ScoreFilter(intl: Intl, val uri: String = "valutazione") :
        UriPartFilter(
            intl["score"],
            arrayOf(
                Pair("<select>", ""),
                Pair("5+", "5"),
                Pair("6+", "6"),
                Pair("7+", "7"),
                Pair("8+", "8"),
                Pair("9+", "9"),
            ),
        )

    class ViewsFilter(val uri: String = "views") :
        UriPartFilter(
            "Views",
            arrayOf(
                Pair("<select>", ""),
                Pair("1k+", "1k+"),
                Pair("5k+", "5k+"),
                Pair("10k+", "10k+"),
                Pair("25k+", "25k+"),
                Pair("50k+", "50k+"),
                Pair("100k+", "100k+"),
            ),
        )

    class ServiceFilter(intl: Intl, val uri: String = "servizio") :
        UriPartFilter(
            intl["service"],
            arrayOf(
                Pair("<select>", ""),
                Pair("Netflix", "Netflix"),
                Pair("Prime Video", "Prime Video"),
                Pair("Disney+", "Disney+"),
                Pair("Apple TV+", "Apple TV+"),
                Pair("NOW", "NOW"),
                Pair("Paramount+", "Paramount+"),
            ),
        )

    class QualityFilter(intl: Intl, val uri: String = "qualita") :
        UriPartFilter(
            intl["quality"],
            arrayOf(
                Pair("<select>", ""),
                Pair("HD", "HD"),
                Pair("SD", "SD"),
            ),
        )

    class AgeFilter(intl: Intl, val uri: String = "altro") :
        UriPartFilter(
            intl["age"],
            arrayOf(
                Pair("<select>", ""),
                Pair("12+", "12+"),
                Pair("14+", "14+"),
                Pair("16+", "16+"),
                Pair("18+", "18+"),
            ),
        )

    sealed class UriMultiSelectFilter(
        name: String,
        private val param: String,
        vals: Array<Pair<String, String>>,
    ) : AnimeFilter.Group<UriMultiSelectOption>(name, vals.map { UriMultiSelectOption(it.first, it.second) }) {
        fun selectedCsv(): String = state.filter { it.state }.joinToString(",") { it.value }

        fun addToUri(builder: HttpUrl.Builder) {
            val csv = selectedCsv()
            if (csv.isNotBlank()) {
                builder.addQueryParameter(param, csv)
            }
        }
    }

    class UriMultiSelectOption(name: String, val value: String) : AnimeFilter.CheckBox(name)

    open class UriPartFilter(
        displayName: String,
        private val vals: Array<Pair<String, String>>,
    ) : AnimeFilter.Select<String>(displayName, vals.map { it.first }.toTypedArray()) {
        fun toUriPart() = vals[state].second
        fun isEmpty() = vals[state].second == ""
        fun isDefault() = state == 0
    }
}
