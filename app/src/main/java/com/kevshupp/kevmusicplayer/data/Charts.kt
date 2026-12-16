package com.kevshupp.kevmusicplayer.data

import android.content.Context
import android.telephony.TelephonyManager
import com.kevshupp.kevmusicplayer.data.telegram.LibraryMatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONObject
import java.util.Locale

/**
 * Qué rankings de Deezer ver: el del país del usuario (elegible en el perfil), el mundial y los de los países
 * de los artistas que escucha (MusicBrainz dice de dónde es cada uno). Se actualizan una vez al día.
 */
object Charts {
    private const val KEY_COUNTRY = "charts_country"
    private const val WORLD = 3155776842L
    private const val LATIN = 16014323343L
    private const val KPOP = 4096400722L
    /** Con menos parte de las escuchas, un país no sale como extra. */
    private const val MIN_SHARE = 0.10

    /** "Top <país>" de "Deezer Charts". */
    private val COUNTRIES = mapOf(
        "AR" to 1279119721L, "AU" to 1313616925L, "BO" to 1362495515L, "BR" to 1111141961L, "CA" to 1652248171L,
        "CL" to 1279119121L, "CO" to 1116188451L, "CR" to 1313618455L, "DE" to 1111143121L, "EC" to 1362501235L,
        "ES" to 1116190041L, "FR" to 1109890291L, "GB" to 1111142221L, "GT" to 1279118671L, "HN" to 1116190301L,
        "IT" to 1116187241L, "JM" to 1362508575L, "JP" to 1362508955L, "KR" to 1362510315L, "MX" to 1111142361L,
        "NL" to 1266971851L, "PE" to 1362518525L, "PT" to 1362519755L, "PY" to 1362520135L, "SE" to 1313620305L,
        "SV" to 1362523615L, "US" to 1313621735L, "VE" to 1362527605L
    )
    private val LATIN_AMERICA = setOf("AR", "BO", "BR", "CL", "CO", "CR", "CU", "DO", "EC", "GT", "HN", "MX", "NI", "PA", "PE", "PR", "PY", "SV", "UY", "VE")

    val supported: List<Pair<String, String>>
        get() = COUNTRIES.keys.map { it to Locale("", it).displayCountry }.sortedBy { it.second }

    private var chosen: MutableStateFlow<String?>? = null

    /** El país elegido en el perfil; null = el que diga el teléfono. */
    fun choice(context: Context): StateFlow<String?> = chosen ?: MutableStateFlow(
        context.getSharedPreferences("settings_prefs", Context.MODE_PRIVATE).getString(KEY_COUNTRY, null)
    ).also { chosen = it }

    fun choose(context: Context, code: String?) {
        context.getSharedPreferences("settings_prefs", Context.MODE_PRIVATE).edit().putString(KEY_COUNTRY, code).apply()
        choice(context)
        chosen?.value = code
    }

    /** SIM, red o, sin ellas, la región del idioma (que en un teléfono en "es-US" diría EE. UU.). */
    fun detected(context: Context): String {
        val phone = context.getSystemService(TelephonyManager::class.java)
        return listOf(phone?.simCountryIso, phone?.networkCountryIso, context.resources.configuration.locales[0].country)
            .firstOrNull { !it.isNullOrBlank() }.orEmpty().uppercase()
    }

    /** Ids de las listas a mostrar, en orden. [plays] = artista principal → reproducciones. */
    fun select(own: String, plays: Map<String, Int>, countryOf: Map<String, String>): List<Long> {
        val total = plays.values.sum().coerceAtLeast(1).toDouble()
        val byCountry = plays.entries.groupBy { countryOf[it.key].orEmpty() }.mapValues { e -> e.value.sumOf { it.value } / total }
        val extras = byCountry.filter { it.key != own && it.key in COUNTRIES && it.value >= MIN_SHARE }
            .entries.sortedByDescending { it.value }.take(3).map { it.key }
        val latin = own in LATIN_AMERICA || byCountry.filterKeys { it in LATIN_AMERICA }.values.sum() >= MIN_SHARE
        return buildList {
            COUNTRIES[own]?.let(::add)
            add(WORLD)
            if (latin) add(LATIN)
            extras.forEach { add(COUNTRIES.getValue(it)) }
            if ((byCountry["KR"] ?: 0.0) >= MIN_SHARE) add(KPOP)
        }
    }

    suspend fun ids(context: Context, songs: List<AudioFile>): List<Long> {
        val artists = NewReleases.topArtists(songs, 15)
        val plays = songs.filter { it.playCount > 0 }.groupBy { NewReleases.mainArtist(it.artist) }
            .filterKeys { it in artists }.mapValues { e -> e.value.sumOf { it.playCount } }
        val own = choice(context).value ?: detected(context)
        return select(own, plays, countries(context, artists))
    }

    /** País de cada artista según MusicBrainz, guardado para siempre (una consulta por segundo como máximo). */
    private suspend fun countries(context: Context, artists: List<String>): Map<String, String> = withContext(Dispatchers.IO) {
        val cache = context.getSharedPreferences("artist_countries", Context.MODE_PRIVATE)
        artists.associateWith { name ->
            cache.getString(name, null) ?: try {
                delay(1100)
                lookup(name).also { cache.edit().putString(name, it).apply() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "" // sin red: se reintenta otro día
            }
        }
    }

    private fun lookup(name: String): String {
        val url = "https://musicbrainz.org/ws/2/artist".toHttpUrl().newBuilder()
            .addQueryParameter("query", "artist:\"${name.replace("\"", "")}\"")
            .addQueryParameter("limit", "5").addQueryParameter("fmt", "json").build()
        val request = Request.Builder().url(url)
            .header("User-Agent", "KevMusicPlayer ( https://github.com/KevshuppD/KevMusicPlayer )").build()
        HttpClients.shared.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw java.io.IOException("MusicBrainz ${response.code}")
            val found = JSONObject(response.body!!.string()).optJSONArray("artists") ?: return ""
            val wanted = LibraryMatcher.normalize(name)
            return (0 until found.length()).map(found::getJSONObject)
                .firstOrNull { LibraryMatcher.normalize(it.optString("name")) == wanted }?.optString("country").orEmpty()
        }
    }
}
