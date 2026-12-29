/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package org.mozilla.fenix.foundry.results

import android.net.Uri
import android.util.Log
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

/**
 * Foundry's own answers for a search, from open sources, so a search still gets a card and a first result when Google
 * is slow or blocks Foundry (owner, 2026-12-29: "if they gatekeep, we just have to build our own"):
 * - **Cards (K):** time and maths/units worked out on the phone; weather from Open-Meteo (free, no key); people,
 *   places and things from Wikipedia's summary of an article whose title is the search itself.
 * - **First result (U2):** DuckDuckGo's plain results page, else Wikipedia's search.
 *
 * Requests say plainly that they come from Foundry (no disguise), one search at a time. Blocking: call off the main
 * thread.
 */
object FoundryOpenSearch {
    private const val LOG_TAG = "FoundryOpenSearch"
    private const val USER_AGENT = "Foundry-browser/0.1 (open search fallback)"
    private const val TIMEOUT_MS = 6_000

    /** A card for K: a small page of its own, and the page it opens to ([url]). */
    data class Card(val title: String, val url: String, val html: String)

    /** Foundry's own card for [query], or null. */
    fun card(query: String): Card? =
        runCatching { findCard(query.trim()) }
            .onFailure { Log.w(LOG_TAG, "card: $it") }
            .getOrNull()
            .also { Log.i(LOG_TAG, "own card: ${if (it != null) "found" else "none"}") }

    /** Foundry's own first web results for [query] (up to five), or none. */
    fun results(query: String): List<FoundrySource> =
        runCatching { findResults(query.trim()) }
            .onFailure { Log.w(LOG_TAG, "results: $it") }
            .getOrDefault(emptyList())
            .also { Log.i(LOG_TAG, "own results: ${it.size}") }

    // ---------------------------------------------------------------- cards

    private val TIME = Regex("""^(?:what(?:'s| is) the )?(?:current |local )?time (?:now )?(?:in|at) (.+?)\??$""")
    private val TIME_AFTER = Regex("""^(.+?) (?:local )?time(?: now)?\??$""")
    private val WEATHER = Regex("""^(?:what(?:'s| is) the )?weather (?:today |now )?(?:in|at|for) (.+?)\??$""")
    private val WEATHER_AFTER = Regex("""^(.+?) weather(?: today| now)?\??$""")
    private val WHO_WHAT = Regex("""^(?:who|what) (?:is|are|was|were) (?:the |a |an )?(.+?)\??$""")

    private fun findCard(q: String): Card? {
        val lower = q.lowercase(Locale.ROOT)
        calculate(lower)?.let { return it }
        convert(lower)?.let { return it }
        // "time in X" names a place for sure; "X time" only if X is a real town ("screen time" is not).
        TIME.find(lower)?.groupValues?.get(1)?.let { return place(it)?.let(::timeCard) }
        TIME_AFTER.find(lower)?.groupValues?.get(1)?.let { name ->
            place(name)?.takeIf { it.big }?.let { return timeCard(it) }
        }
        WEATHER.find(lower)?.groupValues?.get(1)?.let { return place(it)?.let(::weatherCard) }
        WEATHER_AFTER.find(lower)?.groupValues?.get(1)?.let { name ->
            place(name)?.takeIf { it.big }?.let { return weatherCard(it) }
        }
        return wikipedia(WHO_WHAT.find(lower)?.groupValues?.get(1) ?: lower)
    }

    /** A place found by name: Open-Meteo's geocoding (free, no key), which also gives its time zone. */
    private data class Place(
        val name: String,
        val country: String,
        val lat: Double,
        val lon: Double,
        val zone: String,
        /** A town of 50,000 or more, a capital or a country: safe to take from "X time" / "X weather". */
        val big: Boolean,
    )

    private fun place(name: String): Place? {
        val json = getJson("https://geocoding-api.open-meteo.com/v1/search?count=1&language=en&name=${Uri.encode(name)}")
        val r = json?.optJSONArray("results")?.optJSONObject(0) ?: return null
        return Place(
            r.optString("name"),
            r.optString("country"),
            r.optDouble("latitude"),
            r.optDouble("longitude"),
            r.optString("timezone").ifBlank { return null },
            r.optLong("population") >= BIG_TOWN || r.optString("feature_code").let { it == "PPLC" || it.startsWith("PCL") },
        )
    }

    private const val BIG_TOWN = 50_000L

    private fun timeCard(p: Place): Card {
        val now = ZonedDateTime.now(ZoneId.of(p.zone))
        val time = now.format(DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH))
        val date = now.format(DateTimeFormatter.ofPattern("EEEE, d MMMM", Locale.ENGLISH))
        val offset = now.offset.id.let { if (it == "Z") "+00:00" else it }
        // The clock keeps time on its own (the page is a still copy otherwise).
        val clock = "<script>setInterval(()=>{document.getElementById('t').textContent=new Date()" +
            ".toLocaleTimeString('en-GB',{timeZone:'${p.zone}',hour:'2-digit',minute:'2-digit'})},1000)</script>"
        return Card(
            "Time in ${p.name}",
            "https://time.is/${Uri.encode(p.name.replace(' ', '_'))}",
            page(
                "Time in ${p.name}",
                "<div class=k>Local time · ${esc(p.name)}, ${esc(p.country)}</div><div class=big id=t>$time</div>" +
                    "<div>${esc(date)}</div><div class=k>UTC$offset · ${esc(p.zone)}</div>$clock",
            ),
        )
    }

    private fun weatherCard(p: Place): Card? {
        val json =
            getJson(
                "https://api.open-meteo.com/v1/forecast?latitude=${p.lat}&longitude=${p.lon}&timezone=auto&forecast_days=4" +
                    "&current=temperature_2m,apparent_temperature,relative_humidity_2m,weather_code,wind_speed_10m" +
                    "&daily=temperature_2m_max,temperature_2m_min,weather_code",
            ) ?: return null
        val now = json.optJSONObject("current") ?: return null
        val daily = json.optJSONObject("daily")
        val days = StringBuilder()
        val dates = daily?.optJSONArray("time")
        for (i in 0 until (dates?.length() ?: 0)) {
            val day = runCatching {
                java.time.LocalDate.parse(dates!!.getString(i)).dayOfWeek.name.take(3).lowercase().replaceFirstChar { it.uppercase() }
            }.getOrDefault("")
            val code = daily!!.optJSONArray("weather_code")?.optInt(i) ?: 0
            val hi = daily.optJSONArray("temperature_2m_max")?.optDouble(i)?.let(::deg) ?: ""
            val lo = daily.optJSONArray("temperature_2m_min")?.optDouble(i)?.let(::deg) ?: ""
            days.append("<div class=d><b>$day</b><span>${weatherSign(code)}</span>$hi / $lo</div>")
        }
        val code = now.optInt("weather_code")
        return Card(
            "Weather in ${p.name}",
            // A forecast made for people (Open-Meteo's own site is for developers).
            "https://www.windy.com/?${p.lat},${p.lon},10",
            page(
                "Weather in ${p.name}",
                "<div class=k>Weather · ${esc(p.name)}, ${esc(p.country)}</div>" +
                    "<div class=big>${weatherSign(code)} ${deg(now.optDouble("temperature_2m"))}</div>" +
                    "<div>${weatherText(code)} · feels ${deg(now.optDouble("apparent_temperature"))}</div>" +
                    "<div class=k>Humidity ${now.optInt("relative_humidity_2m")}% · " +
                    "wind ${now.optDouble("wind_speed_10m").toInt()} km/h</div><div class=days>$days</div>" +
                    "<div class=k>Open-Meteo</div>",
            ),
        )
    }

    private fun deg(c: Double) = "${Math.round(c)}°"

    /** WMO weather codes, as Open-Meteo gives them. */
    private fun weatherText(code: Int) = when (code) {
        0 -> "Clear"
        1, 2 -> "Partly cloudy"
        3 -> "Cloudy"
        45, 48 -> "Fog"
        in 51..57 -> "Drizzle"
        in 61..67, in 80..82 -> "Rain"
        in 71..77, 85, 86 -> "Snow"
        in 95..99 -> "Thunderstorm"
        else -> ""
    }

    private fun weatherSign(code: Int) = when (code) {
        0 -> "☀️"
        1, 2 -> "⛅"
        3, 45, 48 -> "☁️"
        in 51..67, in 80..82 -> "🌧️"
        in 71..77, 85, 86 -> "❄️"
        in 95..99 -> "⛈️"
        else -> ""
    }

    /**
     * Wikipedia's summary of the article named exactly like the search (after "who is"/"what is"), so "eiffel tower"
     * gets a card and "how to grow onions" doesn't get "Onion".
     */
    private fun wikipedia(subject: String): Card? {
        if (subject.split(' ').size > 6) return null
        val search =
            getJson(
                "https://en.wikipedia.org/w/api.php?action=query&list=search&srlimit=1&format=json&srsearch=${Uri.encode(subject)}",
            )
        val title = search?.optJSONObject("query")?.optJSONArray("search")?.optJSONObject(0)?.optString("title") ?: return null
        if (plain(title.substringBefore(" (")) != plain(subject)) return null
        val summary = getJson("https://en.wikipedia.org/api/rest_v1/page/summary/${Uri.encode(title.replace(' ', '_'))}")
            ?: return null
        if (summary.optString("type") != "standard") return null
        val page = summary.optJSONObject("content_urls")?.optJSONObject("mobile")?.optString("page")
            ?: "https://en.m.wikipedia.org/wiki/${Uri.encode(title.replace(' ', '_'))}"
        val picture = summary.optJSONObject("thumbnail")?.optString("source")
        return Card(
            title,
            page,
            page(
                title,
                (picture?.let { "<img src=\"${esc(it)}\" alt=\"\">" } ?: "") +
                    "<h1>${esc(summary.optString("title", title))}</h1>" +
                    "<div class=k>${esc(summary.optString("description"))}</div>" +
                    "<p>${esc(summary.optString("extract"))}</p><div class=k>Wikipedia</div>",
            ),
        )
    }

    private fun plain(text: String) = text.lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    // ---------------------------------------------------------------- maths and units, on the phone

    private val SUM = Regex("""^[\d\s.+\-*/x×÷^%()]+=?$""")

    private fun calculate(q: String): Card? {
        val text = q.removePrefix("what is ").removeSuffix("?").trim()
        if (!SUM.matches(text) || text.none { it in "+-*/x×÷^%" } || text.none { it.isDigit() }) return null
        // "555-1234" and "12/25" are a phone number and a date, not sums.
        if (' ' !in text && text.none { it in "+*x×÷^%()" }) return null
        val value = runCatching { Calc(text.removeSuffix("=")).parse() }.getOrNull() ?: return null
        if (value.isNaN() || value.isInfinite()) return null
        return numberCard("$text =", number(value), "https://www.wolframalpha.com/input?i=${Uri.encode(text)}")
    }

    /** A tiny calculator: + - * / ^ % and brackets. */
    private class Calc(src: String) {
        private val s = src.replace('x', '*').replace('×', '*').replace('÷', '/').replace(" ", "")
        private var i = 0

        fun parse(): Double = sum().also { require(i == s.length) }

        private fun sum(): Double {
            var v = product()
            while (i < s.length && s[i] in "+-") v = if (s[i++] == '+') v + product() else v - product()
            return v
        }

        private fun product(): Double {
            var v = power()
            while (i < s.length && s[i] in "*/%") {
                val op = s[i++]
                val r = power()
                v = when (op) { '*' -> v * r; '/' -> v / r; else -> v % r }
            }
            return v
        }

        private fun power(): Double {
            val base = unary()
            return if (i < s.length && s[i] == '^') { i++; Math.pow(base, power()) } else base
        }

        private fun unary(): Double = if (i < s.length && s[i] == '-') { i++; -unary() } else atom()

        private fun atom(): Double {
            if (i < s.length && s[i] == '(') {
                i++
                val v = sum()
                require(i < s.length && s[i] == ')')
                i++
                return v
            }
            val start = i
            while (i < s.length && (s[i].isDigit() || s[i] == '.')) i++
            return s.substring(start, i).toDouble()
        }
    }

    private val CONVERT = Regex("""^(?:convert )?(-?[\d.]+) ?([a-z°]+) (?:in|to|into) ([a-z°]+)\??$""")

    /** Units by name: their kind and size in that kind's base unit. */
    private val UNITS: Map<String, Pair<String, Double>> = buildMap {
        fun put(kind: String, size: Double, vararg names: String) = names.forEach { put(it, kind to size) }
        put("length", 1000.0, "km", "kilometer", "kilometers", "kilometre", "kilometres")
        put("length", 1.0, "m", "meter", "meters", "metre", "metres")
        put("length", 0.01, "cm", "centimeter", "centimeters", "centimetre", "centimetres")
        put("length", 0.001, "mm", "millimeter", "millimeters", "millimetre", "millimetres")
        put("length", 1609.344, "mi", "mile", "miles")
        put("length", 0.3048, "ft", "foot", "feet")
        put("length", 0.0254, "inch", "inches")
        put("length", 0.9144, "yd", "yard", "yards")
        put("mass", 1.0, "kg", "kilo", "kilos", "kilogram", "kilograms")
        put("mass", 0.001, "g", "gram", "grams")
        put("mass", 0.45359237, "lb", "lbs", "pound", "pounds")
        put("mass", 0.028349523125, "oz", "ounce", "ounces")
        put("volume", 1.0, "l", "liter", "liters", "litre", "litres")
        put("volume", 0.001, "ml", "milliliter", "milliliters", "millilitre", "millilitres")
        put("volume", 3.785411784, "gallon", "gallons", "gal")
        put("volume", 0.2365882365, "cup", "cups")
        put("temp", 0.0, "c", "°c", "celsius", "centigrade")
        put("temp", 1.0, "f", "°f", "fahrenheit")
        put("temp", 2.0, "k", "kelvin")
    }

    private fun convert(q: String): Card? {
        val m = CONVERT.find(q) ?: return null
        val amount = m.groupValues[1].toDoubleOrNull() ?: return null
        val (fromKind, from) = UNITS[m.groupValues[2]] ?: return null
        val (toKind, to) = UNITS[m.groupValues[3]] ?: return null
        if (fromKind != toKind) return null
        val result =
            if (fromKind == "temp") {
                val celsius = when (from) { 1.0 -> (amount - 32) * 5 / 9; 2.0 -> amount - 273.15; else -> amount }
                when (to) { 1.0 -> celsius * 9 / 5 + 32; 2.0 -> celsius + 273.15; else -> celsius }
            } else {
                amount * from / to
            }
        return numberCard(
            "${number(amount)} ${m.groupValues[2]} =",
            "${number(result)} ${m.groupValues[3]}",
            "https://www.wolframalpha.com/input?i=${Uri.encode(q)}",
        )
    }

    private fun number(v: Double): String =
        if (abs(v - Math.round(v)) < 1e-9 && abs(v) < 1e15) {
            Math.round(v).toString()
        } else {
            // Only zeros after a decimal point go ("176370" keeps its zero).
            "%.6g".format(Locale.ROOT, v).let { if ('.' in it && 'e' !in it) it.trimEnd('0').trimEnd('.') else it }
        }

    private fun numberCard(what: String, answer: String, url: String) =
        Card(answer, url, page(answer, "<div class=k>${esc(what)}</div><div class=big>${esc(answer)}</div>"))

    // ---------------------------------------------------------------- first results

    private val DDG_LINK = Regex("""class="result__a"[^>]*href="([^"]+)"[^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL)

    /** The first few web results: DuckDuckGo's plain page (no scripts), else Wikipedia's search. */
    private fun findResults(q: String): List<FoundrySource> {
        val ddg = runCatching {
            get("https://html.duckduckgo.com/html/?q=${Uri.encode(q)}")?.let { html ->
                DDG_LINK.findAll(html).mapNotNull { m ->
                    val href = m.groupValues[1].replace("&amp;", "&")
                    val url = Uri.parse(if (href.startsWith("//")) "https:$href" else href).getQueryParameter("uddg")
                        ?: href.takeIf { it.startsWith("http") }
                    // Ads go through DuckDuckGo's own y.js.
                    url?.takeIf { it.startsWith("http") && "duckduckgo.com" !in Uri.parse(it).host.orEmpty() }
                        ?.let { FoundrySource(it, m.groupValues[2].replace(Regex("<[^>]+>"), "").trim(), FoundrySource.Kind.PAGE) }
                }.take(MAX_RESULTS).toList()
            }
        }.getOrNull().orEmpty()
        if (ddg.isNotEmpty()) return ddg
        val search =
            getJson(
                "https://en.wikipedia.org/w/api.php?action=query&list=search&srlimit=$MAX_RESULTS&format=json&srsearch=${Uri.encode(q)}",
            )
        val found = search?.optJSONObject("query")?.optJSONArray("search") ?: return emptyList()
        return (0 until found.length()).mapNotNull { i ->
            val title = found.optJSONObject(i)?.optString("title") ?: return@mapNotNull null
            FoundrySource("https://en.m.wikipedia.org/wiki/${Uri.encode(title.replace(' ', '_'))}", title, FoundrySource.Kind.PAGE)
        }
    }

    private const val MAX_RESULTS = 5

    // ---------------------------------------------------------------- plumbing

    private fun get(address: String): String? {
        val connection = URL(address).openConnection() as HttpURLConnection
        return try {
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.setRequestProperty("User-Agent", USER_AGENT)
            connection.setRequestProperty("Accept-Language", "en")
            if (connection.responseCode !in 200..299) {
                Log.w(LOG_TAG, "${connection.responseCode} from ${Uri.parse(address).host}")
                null
            } else {
                connection.inputStream.bufferedReader().use { it.readText() }
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun getJson(address: String): JSONObject? = get(address)?.let { runCatching { JSONObject(it) }.getOrNull() }

    private fun esc(text: String) =
        text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    /** A card's page: centred, large, in the browser's theme. */
    private fun page(title: String, body: String) =
        "<!DOCTYPE html><html><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">" +
            "<title>${esc(title)}</title><style>" +
            ":root{color-scheme:light dark}body{margin:0;padding:14px 16px;font:16px/1.4 sans-serif;text-align:center;" +
            "background:Canvas;color:CanvasText}.k{opacity:.65;font-size:13px;margin:4px 0}.big{font-size:44px;" +
            "font-weight:600;margin:6px 0}h1{font-size:22px;margin:8px 0 2px}p{text-align:left;margin:10px 0}" +
            "img{max-width:40%;max-height:120px;border-radius:10px;float:right;margin:0 0 6px 10px}" +
            ".days{display:flex;justify-content:space-around;margin:10px 0}.d{display:flex;flex-direction:column;" +
            "font-size:13px}.d span{font-size:22px}</style></head><body>$body</body></html>"
}
