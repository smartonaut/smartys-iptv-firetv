package com.smartys.iptv

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * XMLTV-EPG aus mehreren Quellen. Vorrang hat immer der Anbieter, das
 * Panel-Backup ergaenzt nur:
 *
 * 1. Anbieter (`xmltv.php` der Line) — Zuordnung ueber tvg-id, dann Anzeigename
 * 2. eigener EPG-Link aus den Einstellungen (Receiver, anderer Anbieter)
 * 3. Panel-Backup [PANEL_EPG_URL] — wird IMMER geladen, auch wenn der Anbieter
 *    Daten liefert. Ein gefuelltes Anbieter-EPG laesst trotzdem einzelne Sender
 *    aus (VOX, VOXup, sixx, 3sat, arte, Kabel Eins Classics, HGTV, Sky Showcase,
 *    Sky Sport News, Sky Replay, Sky Cinema Action/Premieren, ProSieben MAXX,
 *    DMAX, KiKA, Syfy ...); genau diese fuellt das Backup.
 * 4. epg.pw (optional, Zeiten oft falsch)
 *
 * Jede Quelle liegt in einem eigenen Index und wird nur nach erfolgreichem
 * Parsen ersetzt. Ein Fehler beim Panel-Backup (oder ein 404/500) darf die
 * Anbieter-Daten deshalb niemals loeschen — die bleiben einfach stehen.
 */
object XmltvEpg {

    /** Ergaenzendes EPG-Backup des eigenen Panels. Wird immer mitgeladen. */
    const val PANEL_EPG_URL = "https://panel.smartys.tech/epg/DE.xml"

    /** Freies Fallback-EPG (epg.pw), nur auf Wunsch. */
    private const val EPG_PW_URL = "https://epg.pw/xmltv/epg_DE.xml.gz"

    private const val CACHE_PROVIDER = "xmltv.xml"
    private const val CACHE_EXTRA = "epg_extra.xml"
    private const val CACHE_PANEL = "epg_panel_DE.xml"
    private const val CACHE_FALLBACK = "epg_pw_de.xml"

    private const val TTL_PROVIDER = 12 * 3600 * 1000L
    private const val TTL_EXTRA = 6 * 3600 * 1000L
    private const val TTL_PANEL = 24 * 3600 * 1000L
    private const val TTL_FALLBACK = 24 * 3600 * 1000L

    /**
     * Zeitfenster fuer den Index. LITE (alte Fire-TV-Sticks, 875 MB RAM,
     * 96/256 MB Heap) haelt nur 24 h vor und 3 h zurueck — das reicht fuer
     * "jetzt/danach" und halbiert den Speicherbedarf gegenueber 72 h.
     */
    private val windowBackH = if (BuildConfig.LITE_DEVICE) 3 else 6
    private val windowAheadH = if (BuildConfig.LITE_DEVICE) 24 else 72

    /** Beschreibung: im LITE-Build deckeln (groesster Speicherposten), sonst voll. */
    private fun desc(d: String?): String? =
        if (BuildConfig.LITE_DEVICE) d?.trim()?.take(180) else d?.trim()

    // Je Quelle ein eigener Index. Reihenfolge des Vorrangs steht in quellen().
    @Volatile private var provider = EpgSource()
    @Volatile private var extra = EpgSource()
    @Volatile private var panel = EpgSource()
    @Volatile private var fallback = EpgSource()

    @Volatile private var loaded = false
    @Volatile private var extraLoaded = false
    @Volatile private var panelLoaded = false
    @Volatile private var fallbackLoaded = false

    @Volatile private var providerLoading = false
    @Volatile private var extraLoading = false
    @Volatile private var panelLoading = false
    @Volatile private var fallbackLoading = false

    // Ende des jeweils letzten Programms je Quelle (0 = unbekannt).
    // Ist das Ende vor "jetzt", ist die Quelle abgelaufen und wird ignoriert.
    @Volatile private var providerEndMs = 0L
    @Volatile private var extraEndMs = 0L
    @Volatile private var panelEndMs = 0L
    @Volatile private var fallbackEndMs = 0L

    private const val RAND_MS = 15 * 60 * 1000L

    var lastRefreshMs: Long = 0
        private set

    fun isReady(): Boolean = loaded || panelLoaded
    fun hasProviderData(): Boolean = provider.byId.isNotEmpty()
    fun hasPanelData(): Boolean = !panel.isEmpty()

    // ---------- Laden ----------

    /**
     * Anbieter-XMLTV laden. Cache: filesDir/xmltv.xml, aelter als 12 h => neu.
     * Rueckgabe true, wenn ein Index (neu oder aus dem Cache) bereitsteht.
     */
    suspend fun ensureLoaded(ctx: Context, xmltvUrl: String, forceRefresh: Boolean = false): Boolean =
        withContext(Dispatchers.IO) {
            if (loaded && !forceRefresh) return@withContext true
            if (providerLoading) return@withContext loaded
            providerLoading = true
            try {
                val ok = lade(
                    ctx, CACHE_PROVIDER, xmltvUrl, TTL_PROVIDER, forceRefresh,
                    withIds = true, fenster = BuildConfig.LITE_DEVICE
                ) { src, ende ->
                    provider = src
                    providerEndMs = ende
                }
                if (ok) {
                    loaded = true
                    lastRefreshMs = System.currentTimeMillis()
                }
                loaded
            } finally {
                providerLoading = false
            }
        }

    /**
     * Zusaetzlicher EPG-Link aus den Einstellungen (Receiver/anderer Anbieter).
     * Kanalsuche ueber Kennung und Anzeigename. Fehlschlag ist unkritisch.
     */
    suspend fun ensureExtraLoaded(ctx: Context, url: String, forceRefresh: Boolean = false): Boolean {
        if (url.isBlank()) return false
        return withContext(Dispatchers.IO) {
            if (extraLoaded && !forceRefresh) return@withContext true
            if (extraLoading) return@withContext extraLoaded
            extraLoading = true
            try {
                val ok = lade(
                    ctx, CACHE_EXTRA, url, TTL_EXTRA, forceRefresh,
                    withIds = !BuildConfig.LITE_DEVICE, fenster = BuildConfig.LITE_DEVICE
                ) { src, ende ->
                    extra = src
                    extraEndMs = ende
                }
                if (ok) extraLoaded = true
                extraLoaded
            } finally {
                extraLoading = false
            }
        }
    }

    /**
     * Panel-Backup ([PANEL_EPG_URL]) laden — IMMER, unabhaengig davon, ob der
     * Anbieter Daten geliefert hat. Der Index wird nur bei Erfolg ersetzt; ein
     * Panel-Fehler laesst Anbieter- und Zusatzdaten unberuehrt.
     */
    suspend fun loadPanelBackup(ctx: Context, forceRefresh: Boolean = false): Boolean =
        withContext(Dispatchers.IO) {
            if (panelLoaded && !forceRefresh) return@withContext true
            if (panelLoading) return@withContext panelLoaded
            panelLoading = true
            try {
                val ok = lade(
                    ctx, CACHE_PANEL, PANEL_EPG_URL, TTL_PANEL, forceRefresh,
                    withIds = !BuildConfig.LITE_DEVICE, fenster = true
                ) { src, ende ->
                    panel = src
                    panelEndMs = ende
                }
                if (ok) {
                    panelLoaded = true
                    lastRefreshMs = System.currentTimeMillis()
                }
                panelLoaded
            } finally {
                panelLoading = false
            }
        }

    /** Freies epg.pw-EPG (optional). Fehlschlag ist unkritisch. */
    suspend fun loadFallback(ctx: Context, forceRefresh: Boolean = false): Boolean =
        withContext(Dispatchers.IO) {
            if (fallbackLoaded && !forceRefresh) return@withContext true
            if (fallbackLoading) return@withContext fallbackLoaded
            fallbackLoading = true
            try {
                val ok = lade(
                    ctx, CACHE_FALLBACK, EPG_PW_URL, TTL_FALLBACK, forceRefresh,
                    withIds = false, fenster = BuildConfig.LITE_DEVICE
                ) { src, ende ->
                    fallback = src
                    fallbackEndMs = ende
                }
                if (ok) fallbackLoaded = true
                fallbackLoaded
            } finally {
                fallbackLoading = false
            }
        }

    /**
     * Eine Quelle laden und ihren Index NUR bei Erfolg uebernehmen.
     *
     * Reihenfolge: frisch herunterladen -> in die .part-Datei parsen -> bei
     * Erfolg Datei und Index tauschen. Schlaegt Download oder Parse fehl,
     * bleibt die alte Cache-Datei samt altem Index stehen (abgelaufener Cache
     * ist besser als gar kein EPG, und ein kaputter Panel-Link darf die
     * Anbieter-Daten nicht mitreissen).
     */
    private fun lade(
        ctx: Context,
        datei: String,
        url: String,
        ttlMs: Long,
        forceRefresh: Boolean,
        withIds: Boolean,
        fenster: Boolean,
        uebernehmen: (EpgSource, Long) -> Unit
    ): Boolean {
        val cache = File(ctx.filesDir, datei)
        val veraltet = forceRefresh || !cache.exists() ||
            System.currentTimeMillis() - cache.lastModified() > ttlMs
        if (veraltet) {
            val tmp = File(ctx.filesDir, "$datei.part")
            try {
                Log.d("SmartysIPTV", "EPG Download: $datei <- ${LogMask.url(url)}")
                download(url, tmp)
                if (tmp.length() == 0L) throw java.io.IOException("leere Antwort")
                val parsed = parse(tmp, fenster)
                if (parsed.byId.isEmpty()) throw java.io.IOException("keine Sendungen")
                if (!tmp.renameTo(cache)) {
                    tmp.copyTo(cache, overwrite = true)
                    tmp.delete()
                }
                uebernehmen(EpgCore.source(parsed.byId, parsed.channelNames, withIds), endeMs(parsed))
                Log.d("SmartysIPTV", "EPG ok: $datei (${cache.length()} bytes, ${parsed.byId.size} Kennungen)")
                return true
            } catch (e: Exception) {
                Log.w("SmartysIPTV", "EPG-Quelle fehlgeschlagen ($datei): ${e.message}")
                tmp.delete()
            }
        }
        // Bisherigen Cache verwenden (auch wenn er alt ist).
        if (!cache.exists()) return false
        return try {
            val parsed = parse(cache, fenster)
            if (parsed.byId.isEmpty()) return false
            uebernehmen(EpgCore.source(parsed.byId, parsed.channelNames, withIds), endeMs(parsed))
            true
        } catch (e: Exception) {
            Log.w("SmartysIPTV", "EPG-Cache unlesbar ($datei): ${e.message}")
            false
        }
    }

    private fun download(url: String, target: File) {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 10_000
        conn.readTimeout = 120_000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", "SmartysIPTV-Android")
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw java.io.IOException("HTTP $code")
            conn.inputStream.use { input ->
                val bp = BufferedInputStream(input, 1 shl 16)
                bp.mark(4)
                val kopf = ByteArray(2)
                val gelesen = bp.read(kopf)
                bp.reset()
                val quelle = if (gelesen == 2 && kopf[0] == 0x1f.toByte() && kopf[1] == 0x8b.toByte())
                    java.util.zip.GZIPInputStream(bp) else bp
                target.outputStream().use { quelle.copyTo(it, 1 shl 16) }
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun endeMs(parsed: Parsed): Long =
        parsed.byId.values.maxOfOrNull { liste -> liste.maxOfOrNull { it.stop } ?: 0L } ?: 0L

    // ---------- Parsen ----------

    private class Parsed(
        val byId: Map<String, List<XmltvProgramme>>,
        val channelNames: Map<String, String>
    )

    /**
     * XMLTV-Streaming-Parser. Liefert Programme je channel-id und die
     * display-names (fuer die Namenszuordnung des Panel-Backups).
     */
    private fun parse(file: File, fenster: Boolean): Parsed {
        val byId = HashMap<String, MutableList<XmltvProgramme>>()
        val channelNames = HashMap<String, String>()
        val now = System.currentTimeMillis()
        // Anbieter-XMLTV lesen tv/phone wie bisher vollstaendig; LITE begrenzt.
        // Das Panel-Backup (38 MB, ~100k Sendungen) wird IMMER begrenzt: mehr
        // als ein paar Tage braucht weder "jetzt/danach" noch das Tages-Grid,
        // und der zweite Vollindex wuerde auf Fire-TV-Sticks den Heap sprengen.
        val windowStart = if (fenster) now - windowBackH * 3600 * 1000L else 0L
        val windowEnd = if (fenster) now + windowAheadH * 3600 * 1000L else Long.MAX_VALUE
        val factory = XmlPullParserFactory.newInstance()
        factory.isNamespaceAware = false
        val parser = factory.newPullParser()
        FileInputStream(file).use { fis ->
            parser.setInput(fis, "utf-8")
            var event = parser.eventType
            var channelElement: String? = null
            var curChannel: String? = null
            var curStart = 0L
            var curStop = 0L
            var curTitle: String? = null
            var curDesc: String? = null
            var inDisplay = false
            var inTitle = false
            var inDesc = false
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> when (parser.name) {
                        "channel" -> channelElement = parser.getAttributeValue(null, "id")
                        "display-name" -> inDisplay = true
                        "programme" -> {
                            curChannel = parser.getAttributeValue(null, "channel")
                            curStart = parseXmltvTime(parser.getAttributeValue(null, "start"))
                            curStop = parseXmltvTime(parser.getAttributeValue(null, "stop"))
                            curTitle = null
                            curDesc = null
                        }
                        "title" -> inTitle = true
                        "desc" -> inDesc = true
                    }
                    XmlPullParser.TEXT -> {
                        if (inDisplay) {
                            val id = channelElement
                            val name = parser.text?.trim()
                            if (id != null && !name.isNullOrEmpty() && !channelNames.containsKey(id)) {
                                channelNames[id] = name
                            }
                        }
                        if (inTitle) curTitle = parser.text
                        if (inDesc) curDesc = parser.text
                    }
                    XmlPullParser.END_TAG -> when (parser.name) {
                        "display-name" -> inDisplay = false
                        "channel" -> channelElement = null
                        "title" -> inTitle = false
                        "desc" -> inDesc = false
                        "programme" -> {
                            val ch = curChannel
                            // Auf schwachen Geraeten (Fire TV Stick, 96/256 MB Heap) darf
                            // nicht das GANZE XMLTV im Speicher landen: nur ein Fenster
                            // behalten (6 h zurueck bis 72 h voraus, LITE enger).
                            if (ch != null && curTitle != null && curStart > 0 &&
                                curStop > windowStart && curStart < windowEnd
                            ) {
                                byId.getOrPut(ch) { mutableListOf() }.add(
                                    XmltvProgramme(
                                        curStart,
                                        curStop,
                                        curTitle!!.trim(),
                                        desc(curDesc)   // Beschreibung deckeln — groesster Posten
                                    )
                                )
                            }
                            inTitle = false
                            inDesc = false
                        }
                    }
                }
                event = parser.next()
            }
        }
        byId.values.forEach { it.sortBy { p -> p.start } }
        return Parsed(byId, channelNames)
    }

    /**
     * "20260925090500 +0200" -> epoch millis (UTC).
     *
     * Bug-Report P2-19: numerische Umrechnung statt SimpleDateFormat pro
     * Sendung — beim Panel-Backup (~100k Programme) bedeutete ein neues
     * SDF-Objekt + TimeZone-Lookup je Zeile spuerbare Parse-Zeit und GC-Druck
     * auf dem Stick. Wie in webOS/xmltv-worker.js wird direkt gerechnet;
     * daysFromCivil ist der gangbare Algorithmus (Gregorianik, inkl. Schaltjahre).
     */
    private fun parseXmltvTime(s: String?): Long = try {
        if (s == null) 0L
        else {
            val core = s.substringBefore(" ").take(14)
            if (core.length < 14 || core.any { !it.isDigit() }) 0L
            else {
                // Offset "+0200" / "-0300": HHMM -> Sekunden
                val tzSecs: Int = when {
                    "+" in s -> s.substringAfterLast("+").let { o ->
                        (o.take(2).toIntOrNull() ?: 0) * 3600 + (o.drop(2).take(2).toIntOrNull() ?: 0) * 60
                    }
                    "-" in s.substring(9.coerceAtMost(s.length)) -> s.substringAfterLast("-").let { o ->
                        -((o.take(2).toIntOrNull() ?: 0) * 3600 + (o.drop(2).take(2).toIntOrNull() ?: 0) * 60)
                    }
                    else -> 0
                }
                val y = core.substring(0, 4).toInt()
                val mo = core.substring(4, 6).toInt()
                val d = core.substring(6, 8).toInt()
                val hh = core.substring(8, 10).toInt()
                val mi = core.substring(10, 12).toInt()
                val se = core.substring(12, 14).toInt()
                // XMLTV-Zeit ist LOCAL mit Offset; UTC = local - offset
                daysFromCivil(y, mo, d) * 86_400_000L +
                    hh * 3_600_000L + mi * 60_000L + se * 1_000L - tzSecs * 1_000L
            }
        }
    } catch (e: Exception) {
        0L
    }

    /** Tage seit 1970-01-01 (Howard Hinnant, days_from_civil). */
    private fun daysFromCivil(y: Int, m: Int, d: Int): Long {
        val yy = if (m <= 2) y - 1 else y
        val era = (if (yy >= 0) yy else yy - 399) / 400
        val yoe = yy - era * 400                                // [0, 399]
        val doy = (153 * (if (m > 2) m - 3 else m + 9) + 2) / 5 + d - 1  // [0, 365]
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy         // [0, 146096]
        return era * 146097L + doe - 719_468L
    }

    // ---------- Nachschlagen ----------

    /**
     * Aktive Quellen in Vorrangs-Reihenfolge. Abgelaufene Quellen fallen raus,
     * damit die naechste Quelle einspringt (alter Zustand: Anbieter-EPG von
     * gestern blockierte das Backup).
     */
    private fun quellen(): List<EpgSource> {
        val now = System.currentTimeMillis()
        val liste = ArrayList<EpgSource>(4)
        if (EpgCore.fresh(providerEndMs, now, RAND_MS)) liste += provider
        if (EpgCore.fresh(extraEndMs, now, RAND_MS)) liste += extra
        if (EpgCore.fresh(panelEndMs, now, RAND_MS)) liste += panel
        if (EpgCore.fresh(fallbackEndMs, now, RAND_MS)) liste += fallback
        return liste
    }

    /** Programme eines Senders aus allen Quellen (Anbieter zuerst). */
    fun programmesFor(channelId: String?, channelName: String?): List<XmltvProgramme> =
        EpgCore.programmesFrom(quellen(), channelId, channelName)

    fun programmesFor(channelId: String?): List<XmltvProgramme> = programmesFor(channelId, null)

    /** Programmliste nur per Name (Aufnahme-Dialog, wenn keine tvg-id existiert). */
    fun programmesForName(channelName: String?): List<XmltvProgramme> =
        EpgCore.programmesFrom(quellen(), null, channelName)

    fun getNowAndNext(
        channelId: String?,
        now: Long = System.currentTimeMillis()
    ): Pair<XmltvProgramme?, XmltvProgramme?> = EpgCore.nowAndNext(programmesFor(channelId), now)

    fun getNowAndNext(
        channelId: String?,
        channelName: String?,
        now: Long = System.currentTimeMillis()
    ): Pair<XmltvProgramme?, XmltvProgramme?> =
        EpgCore.nowAndNext(programmesFor(channelId, channelName), now)

    /** Beste verfuegbare Quelle: Anbieter -> eigener Link -> Panel-Backup -> epg.pw. */
    fun bestNowAndNext(
        channelId: String?,
        channelName: String?,
        now: Long = System.currentTimeMillis()
    ): Pair<XmltvProgramme?, XmltvProgramme?> = getNowAndNext(channelId, channelName, now)

    /** Programme eines Kanals im Zeitfenster [from, to] (fuer das Tages-Grid). */
    fun programmesInRange(
        channelId: String?,
        channelName: String?,
        from: Long,
        to: Long
    ): List<XmltvProgramme> =
        programmesFor(channelId, channelName).filter { it.stop > from && it.start < to }

    /** Laeuft gerade irgendeine Quelle mit aktuellen Daten? (fuer Hinweise im UI) */
    fun isProviderFresh(now: Long = System.currentTimeMillis()): Boolean =
        EpgCore.fresh(providerEndMs, now, RAND_MS)

    fun isExtraFresh(now: Long = System.currentTimeMillis()): Boolean =
        EpgCore.fresh(extraEndMs, now, RAND_MS)

    fun isPanelFresh(now: Long = System.currentTimeMillis()): Boolean =
        EpgCore.fresh(panelEndMs, now, RAND_MS)

    fun isFallbackFresh(now: Long = System.currentTimeMillis()): Boolean =
        EpgCore.fresh(fallbackEndMs, now, RAND_MS)

    /** Kanalname fuer die Anzeige bereinigen (Delegation, siehe EpgCore). */
    fun cleanDisplayTitle(t: String?): String = EpgCore.cleanDisplayTitle(t)

    /** Kanalname normalisieren (Delegation, siehe EpgCore). */
    fun normName(n: String): String = EpgCore.normName(n)

    /**
     * Format "HH:mm" aus epoch. Der SimpleDateFormat wird pro Thread
     * wiederverwendet (ThreadLocal, weil SDF nicht thread-safe ist) —
     * ein neues Objekt pro UI-Zeile war purer Abfall (Bug-Report P2-19).
     * Bei Locale-Wechsel wird die Instanz neu gebaut.
     */
    private val hhmmCache = ThreadLocal<Pair<Locale, SimpleDateFormat>>()
    fun hhmm(epoch: Long): String {
        val loc = Locale.getDefault()
        var entry = hhmmCache.get()
        if (entry == null || entry.first != loc) {
            entry = loc to SimpleDateFormat("HH:mm", loc)
            hhmmCache.set(entry)
        }
        return entry.second.format(Date(epoch))
    }

    /** Nur den Zusatz-Link-Cache verwerfen (Adresse hat sich geaendert). */
    fun clearExtraFile(ctx: Context) {
        runCatching { File(ctx.filesDir, CACHE_EXTRA).delete() }
        runCatching { File(ctx.filesDir, "$CACHE_EXTRA.part").delete() }
    }

    /** Loescht die zwischengespeicherten EPG-Dateien (erzwingt echten Neudownload). */
    fun clearFiles(ctx: Context) {
        listOf(CACHE_PROVIDER, CACHE_EXTRA, CACHE_PANEL, CACHE_FALLBACK).forEach { n ->
            runCatching { File(ctx.filesDir, n).delete() }
            runCatching { File(ctx.filesDir, "$n.part").delete() }
        }
        clearCache()
    }

    /** Leert alle In-Memory-Indizes (nach Cache-Loeschung). */
    fun clearCache() {
        synchronized(this) {
            provider = EpgSource()
            extra = EpgSource()
            panel = EpgSource()
            fallback = EpgSource()
            loaded = false
            extraLoaded = false
            panelLoaded = false
            fallbackLoaded = false
            providerEndMs = 0L
            extraEndMs = 0L
            panelEndMs = 0L
            fallbackEndMs = 0L
        }
    }
}
