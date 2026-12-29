package fr.gael.chateau

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

enum class Sky(val label: String) {
    Clear("Beau"), Cloudy("Nuages"), Overcast("Couvert"), Fog("Brouillard"), Rain("Pluie"), Snow("Neige"), Storm("Orage");

    companion object {
        /** Codes météo WMO, ceux qu'utilise Open-Meteo. */
        fun of(code: Int) = when (code) {
            0, 1 -> Clear
            2 -> Cloudy
            45, 48 -> Fog
            in 51..67, in 80..82 -> Rain
            in 71..77, 85, 86 -> Snow
            in 95..99 -> Storm
            else -> Overcast
        }

        fun isHeavy(code: Int) = code in setOf(65, 67, 75, 82, 86, 95, 96, 99)
    }
}

/** Ce que le château doit montrer. [temp] est null pendant l'aperçu. */
data class Weather(val sky: Sky, val day: Boolean, val heavy: Boolean = false, val temp: Int? = null)

class City(val name: String, val region: String, val lat: Double, val lon: Double)

/**
 * Météo de la ville tapée dans Options, lue sur Open-Meteo. La position du téléphone n'est jamais demandée :
 * seules les coordonnées de la ville, arrondies, sont envoyées.
 */
object WeatherStore {
    var city by mutableStateOf<String?>(null)
        private set
    private var real by mutableStateOf<Weather?>(null)
    private var preview by mutableStateOf<Weather?>(null)

    val now: Weather? get() = preview ?: real

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var loading: Job? = null
    private var showing: Job? = null
    private var tried = 0L

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("meteo", Context.MODE_PRIVATE)

    /** Remet à jour l'affichage, et redemande la météo si la dernière a plus de 45 minutes. */
    fun refresh(context: Context, force: Boolean = false) {
        val ctx = context.applicationContext
        val p = prefs(ctx)
        city = p.getString("ville", null)
        if (city == null) {
            real = null
            return
        }
        read(ctx)
        val t = System.currentTimeMillis()
        val age = t - p.getLong("quand", 0L)
        if (!force && (age in 0..2_700_000L || t - tried in 0..600_000L)) return
        if (loading?.isActive == true && !force) return
        tried = t
        loading?.cancel()
        loading = scope.launch {
            val lat = p.getString("lat", null) ?: return@launch
            val lon = p.getString("lon", null) ?: return@launch
            val json = get(
                "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon&current=temperature_2m,weather_code" +
                    "&daily=sunrise,sunset&timeformat=unixtime&timezone=auto&forecast_days=1",
            ) ?: return@launch
            runCatching {
                val current = json.getJSONObject("current")
                val daily = json.getJSONObject("daily")
                p.edit()
                    .putInt("temp", current.getDouble("temperature_2m").roundToInt())
                    .putInt("code", current.getInt("weather_code"))
                    .putLong("lever", daily.getJSONArray("sunrise").getLong(0))
                    .putLong("coucher", daily.getJSONArray("sunset").getLong(0))
                    .putLong("quand", System.currentTimeMillis())
                    .apply()
            }
            read(ctx)
        }
    }

    private fun read(ctx: Context) {
        val p = prefs(ctx)
        val t = System.currentTimeMillis()
        // Trop vieux : mieux vaut un ciel par défaut qu'une météo fausse.
        if (t - p.getLong("quand", 0L) !in 0..14_400_000L) {
            real = null
            return
        }
        val code = p.getInt("code", 0)
        val day = p.getBoolean("jour", true) && isDay(t / 1000, p.getLong("lever", 0L), p.getLong("coucher", 0L))
        real = Weather(Sky.of(code), day, Sky.isHeavy(code), p.getInt("temp", 0))
    }

    /** On compare l'heure du jour seulement, pour que le calcul reste bon passé minuit. */
    fun isDay(now: Long, sunrise: Long, sunset: Long): Boolean {
        if (sunrise <= 0L || sunset <= sunrise) return false
        return Math.floorMod(now - sunrise, 86_400L) < sunset - sunrise
    }

    /** Null si le service ne répond pas, une liste vide si la ville est introuvable. */
    suspend fun search(name: String): List<City>? {
        val q = withContext(Dispatchers.IO) { URLEncoder.encode(name.trim(), "UTF-8") }
        val json = get("https://geocoding-api.open-meteo.com/v1/search?name=$q&count=5&language=fr&format=json") ?: return null
        val list = json.optJSONArray("results") ?: return emptyList()
        return (0 until list.length()).map { i ->
            val o = list.getJSONObject(i)
            City(
                o.getString("name"),
                listOf(o.optString("admin2"), o.optString("admin1"), o.optString("country")).filter { it.isNotEmpty() }.distinct().take(3).joinToString(", "),
                o.getDouble("latitude"), o.getDouble("longitude"),
            )
        }
    }

    fun choose(ctx: Context, c: City) {
        fun round(v: Double) = ((v * 100).roundToInt() / 100.0).toString()
        prefs(ctx).edit().putString("ville", c.name).putString("lat", round(c.lat)).putString("lon", round(c.lon)).remove("quand").apply()
        refresh(ctx, force = true)
    }

    fun forget(ctx: Context) {
        val day = dayAllowed(ctx)
        loading?.cancel()
        prefs(ctx).edit().clear().putBoolean("jour", day).apply()
        refresh(ctx)
    }

    fun dayAllowed(ctx: Context) = prefs(ctx).getBoolean("jour", true)
    fun setDay(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean("jour", on).apply()
        refresh(ctx)
    }

    /** Montre tous les temps à la suite sur l'accueil, quatre secondes chacun. */
    fun demo() {
        showing?.cancel()
        showing = scope.launch {
            try {
                listOf(
                    Weather(Sky.Clear, true), Weather(Sky.Rain, true), Weather(Sky.Storm, false, heavy = true),
                    Weather(Sky.Snow, false), Weather(Sky.Fog, true),
                ).forEach {
                    preview = it
                    delay(4_000)
                }
            } finally {
                preview = null
            }
        }
    }

    private suspend fun get(url: String): JSONObject? = withContext(Dispatchers.IO) {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 10_000
            c.readTimeout = 10_000
            if (c.responseCode != 200) null else JSONObject(c.inputStream.bufferedReader().use { it.readText() })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } finally {
            c.disconnect()
        }
    }
}
