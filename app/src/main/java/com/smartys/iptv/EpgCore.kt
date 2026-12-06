package com.smartys.iptv

/**
 * Reine EPG-Regeln ohne Android-Abhaengigkeiten: Namensnormalisierung, Aliasse,
 * Quellen-Vorrang und "Jetzt/Danach".
 *
 * Warum getrennt: Diese Regeln entscheiden, ob ein Sender ueberhaupt EPG bekommt.
 * Sie muessen deshalb lokal per JUnit pruefbar sein (EpgCoreTest). Der XMLTV-Leser
 * in [XmltvEpg] braucht dagegen Android-Klassen (XmlPullParser, Context, Log) und
 * laesst sich auf der JVM nicht ausfuehren.
 */

/** Ein Programmblock aus XMLTV. Zeiten sind UTC-Millisekunden. */
data class XmltvProgramme(
    val start: Long,
    val stop: Long,
    val title: String,
    val desc: String?
)

/**
 * Eine XMLTV-Quelle, zweifach indexiert:
 * - [byId]: channel-id -> Programme (Anbieter-tvg-id, Panel-Kennung)
 * - [byName]: normalisierter Anzeigename -> Programme (Receiver, Panel-Backup)
 */
data class EpgSource(
    val byId: Map<String, List<XmltvProgramme>> = emptyMap(),
    val byName: Map<String, List<XmltvProgramme>> = emptyMap()
) {
    fun isEmpty(): Boolean = byId.isEmpty() && byName.isEmpty()
}

object EpgCore {

    /**
     * Aliasse fuer Sender, deren Name in Playlist und EPG-Quelle abweicht.
     * Schluessel = normalisierter Playlist-Name, Wert = normalisierter EPG-Name.
     *
     * `skycinemapremieren`: Playlists schreiben den Sender plural
     * ("Sky Cinema Premieren"), das Panel-Backup fuehrt ihn singular
     * ("Sky Cinema Premiere"). Ohne Alias bliebe der Sender ohne EPG.
     *
     * `deluxemusik`: Playlist schreibt "Deluxe Musik", das Panel "Deluxe Music".
     */
    private val ALIASES: Map<String, String> = mapOf(
        "ard" to "daserste",
        "erstes" to "daserste",
        "skycinemapremieren" to "skycinemapremiere",
        "deluxemusik" to "deluxemusic"
    )

    fun aliasKey(key: String): String? = ALIASES[key]

    /**
     * Kanalname fuer die Anzeige bereinigen: entfernt Laender- und
     * Quellen-Praefixe ("[DE] ", "[4K] ", "(AT) ", "|TR| ", "DE - ", "DE-").
     */
    fun cleanDisplayTitle(t: String?): String {
        if (t.isNullOrBlank()) return ""
        var s = t.trim()
        var prev = ""
        while (prev != s) {
            prev = s
            s = s.replace(
                Regex("^(?:\\[[^\\]]{1,10}\\]|\\([^\\)]{1,10}\\)|\\|[^\\|]{1,10}\\|)\\s*", RegexOption.IGNORE_CASE),
                ""
            )
            s = s.replace(Regex("^[A-Za-z]{2,4}\\s*[-:|/•~]\\s*"), "")
            s = s.replace(Regex("^[A-Za-z]{2}-(?![A-Za-z]{3,}\\b)"), "")
        }
        return s.trim().ifEmpty { t }
    }

    /** Kanalname normalisieren fuer den Vergleich: "DE - SKY SPORT TENNIS FHD" -> "skysporttennis". */
    fun normName(n: String): String = cleanDisplayTitle(n).lowercase()
        .replace("uhd", "").replace("fhd", "").replace("hd", "")
        .replace("4k", "").replace("ä", "a").replace("ö", "o").replace("ü", "u")
        .replace("ß", "ss").replace(".", "").replace(":", "").replace("+", "")
        .replace("&", "").replace("(", "").replace(")", "").replace("!", "")
        .replace(" ", "").trim()

    /** Programme einer Quelle per Anzeigename, inklusive Alias. */
    fun named(source: EpgSource, channelName: String?): List<XmltvProgramme> {
        if (channelName.isNullOrBlank()) return emptyList()
        val key = normName(channelName)
        if (key.isEmpty()) return emptyList()
        source.byName[key]?.let { if (it.isNotEmpty()) return it }
        aliasKey(key)?.let { alias -> source.byName[alias]?.let { if (it.isNotEmpty()) return it } }
        return emptyList()
    }

    /**
     * Programme eines Senders INNERHALB einer Quelle: erst exakte Kennung,
     * dann Anzeigename (mit Alias), zuletzt die Kennung als Klartextname
     * (manche Anbieter schreiben den Sendernamen direkt in die channel-id).
     */
    fun programmes(source: EpgSource, channelId: String?, channelName: String?): List<XmltvProgramme> {
        if (!channelId.isNullOrBlank()) {
            source.byId[channelId]?.let { if (it.isNotEmpty()) return it }
        }
        named(source, channelName).let { if (it.isNotEmpty()) return it }
        if (!channelId.isNullOrBlank()) {
            named(source, channelId).let { if (it.isNotEmpty()) return it }
        }
        return emptyList()
    }

    /**
     * Quellen-Kette: Die erste Quelle mit Daten gewinnt. Der Aufrufer ordnet
     * die Quellen nach Vorrang (Anbieter zuerst, Panel-Backup danach), damit
     * das Backup nur Sender fuellt, die der Anbieter auslaesst.
     */
    fun programmesFrom(
        sources: List<EpgSource>,
        channelId: String?,
        channelName: String?
    ): List<XmltvProgramme> {
        for (source in sources) {
            val treffer = programmes(source, channelId, channelName)
            if (treffer.isNotEmpty()) return treffer
        }
        return emptyList()
    }

    /**
     * Index einer geparsten XMLTV-Datei bauen.
     *
     * @param withIds false blendet [EpgSource.byId] aus (LITE-Geraete: spart
     *                Heap, Zuordnung laeuft dann nur ueber den Namen).
     */
    fun source(
        byId: Map<String, List<XmltvProgramme>>,
        channelNames: Map<String, String>,
        withIds: Boolean = true
    ): EpgSource {
        val byName = HashMap<String, List<XmltvProgramme>>()
        // 1. display-name der Datei ist die eigentliche Zuordnung.
        channelNames.forEach { (id, name) ->
            val progs = byId[id]
            if (progs.isNullOrEmpty()) return@forEach
            val key = normName(name)
            if (key.isEmpty()) return@forEach
            if (!byName.containsKey(key)) byName[key] = progs
        }
        // 2. Kennungen, die selbst ein Klartextname sind.
        byId.forEach { (id, progs) ->
            val key = normName(id)
            if (key.isNotEmpty() && progs.isNotEmpty() && !byName.containsKey(key)) byName[key] = progs
        }
        return EpgSource(if (withIds) byId else emptyMap(), byName)
    }

    /** Quelle gilt als aktuell, wenn ihr letztes Programm nicht lange vorbei ist. */
    fun fresh(endMs: Long, now: Long, toleranceMs: Long): Boolean =
        endMs > 0L && endMs > now - toleranceMs

    /** "Jetzt" + "Danach" aus einer sortierten Programmliste. */
    fun nowAndNext(
        progs: List<XmltvProgramme>,
        now: Long
    ): Pair<XmltvProgramme?, XmltvProgramme?> {
        if (progs.isEmpty()) return null to null
        // binaere Suche: letztes Programm mit start <= now
        var lo = 0
        var hi = progs.size - 1
        var cur: XmltvProgramme? = null
        while (lo <= hi) {
            val mid = (lo + hi) / 2
            if (progs[mid].start <= now) {
                cur = progs[mid]
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        if (cur != null && cur.stop in 1..now) cur = null   // Luecke zwischen zwei Sendungen
        val next: XmltvProgramme? = if (cur != null) {
            // "Danach" = erste Sendung nach dem Ende der laufenden; bei
            // Ueberlappungen (EPG-Muell) die naechste nach dem Start.
            val byStop = progs.indexOfFirst { cur.stop > 0 && it.start >= cur.stop }
            if (byStop >= 0) progs[byStop] else progs.getOrNull(progs.indexOf(cur) + 1)
        } else {
            progs.getOrNull(progs.indexOfFirst { it.start > now })
        }
        return cur to next
    }
}
