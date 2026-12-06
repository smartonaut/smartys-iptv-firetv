package com.smartys.iptv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Tests für die EPG-Zuordnung: Namensnormalisierung, Aliasse und der Vorrang
 * der Quellen (Anbieter zuerst, Panel-Backup ergänzt nur).
 *
 * Die geprüften Funktionen liegen in [EpgCore] und haben bewusst keinen
 * Android-Bezug — deshalb laufen diese Tests auf der JVM.
 */
class EpgCoreTest {

    private val now = 1_800_000_000_000L   // fester Zeitpunkt, unabhängig von der Uhr

    private fun prog(title: String, start: Long, stop: Long) =
        XmltvProgramme(start, stop, title, null)

    // ---------- Normalisierung ----------

    @Test
    fun normNameEntferntLaenderUndQualitaetsPraefixe() {
        assertEquals("daserste", EpgCore.normName("DE - Das Erste HD"))
        assertEquals("orf1", EpgCore.normName("[AT] ORF 1"))
        assertEquals("rtl", EpgCore.normName("[4K] DE - RTL UHD"))
        assertEquals("vox", EpgCore.normName("[DE] VOX FHD"))
        assertEquals("sixx", EpgCore.normName("|DE| sixx"))
        assertEquals("kika", EpgCore.normName("DE - KiKA HD"))
        assertEquals("skycinemapremiere", EpgCore.normName("DE - Sky Cinema Premiere"))
    }

    @Test
    fun cleanDisplayTitleLaesstNamenOhnePraefixUnberuehrt() {
        assertEquals("Das Erste", EpgCore.cleanDisplayTitle("Das Erste"))
        // Qualitaets-Suffixe bleiben in der ANZEIGE stehen (nur normName
        // entfernt sie fuer den Vergleich).
        assertEquals("Sky Cinema Action HD", EpgCore.cleanDisplayTitle("Sky Cinema Action HD"))
    }

    @Test
    fun aliasSkyCinemaPremierenZeigtAufPremiere() {
        // Playlist schreibt "Premieren", das Panel-Backup "Premiere".
        assertEquals("skycinemapremiere", EpgCore.aliasKey("skycinemapremieren"))
        assertNull(EpgCore.aliasKey("vox"))
    }

    @Test
    fun aliasDeluxeMusikZeigtAufDeluxeMusic() {
        // Playlist "Deluxe Musik", Panel-Backup "Deluxe Music".
        assertEquals("deluxemusic", EpgCore.aliasKey("deluxemusik"))
        val panel = EpgSource(byName = mapOf("deluxemusic" to listOf(prog("Musik", now, now + 60_000))))

        val treffer = EpgCore.programmesFrom(listOf(panel), null, "Deluxe Musik")

        assertEquals(1, treffer.size)
        assertEquals("Musik", treffer.first().title)
    }

    @Test
    fun namenMitSonderzeichenMatchenDirekt() {
        // "E!" und "n-tv" brauchen keinen Alias: normalisiert sind beide gleich.
        assertEquals("eentertainment", EpgCore.normName("E! Entertainment"))
        assertEquals("eentertainment", EpgCore.normName("DE - E! Entertainment"))
        assertEquals("n-tv", EpgCore.normName("n-tv"))
        assertEquals("n-tv", EpgCore.normName("DE - n-tv"))

        val panel = EpgSource(
            byName = mapOf(
                "eentertainment" to listOf(prog("E!", now, now + 60_000)),
                "n-tv" to listOf(prog("Nachrichten", now, now + 60_000))
            )
        )
        assertEquals("E!", EpgCore.programmesFrom(listOf(panel), null, "E! Entertainment HD").first().title)
        assertEquals("Nachrichten", EpgCore.programmesFrom(listOf(panel), null, "DE - n-tv").first().title)
    }

    @Test
    fun daznBar1WirdNichtAufDazn1Gemappt() {
        // "DAZN Bar 1" hat weder im Panel noch bei epg.pw einen eigenen Eintrag.
        // Es gibt bewusst KEIN Alias auf "DAZN 1" — lieber kein EPG als ein
        // falscher Programmplan.
        assertEquals("daznbar1", EpgCore.normName("DAZN Bar 1"))
        assertNull(EpgCore.aliasKey("daznbar1"))
        val panel = EpgSource(byName = mapOf("dazn1" to listOf(prog("DAZN 1", now, now + 60_000))))
        assertTrue(EpgCore.programmesFrom(listOf(panel), null, "DAZN Bar 1").isEmpty())
    }

    // ---------- Quellen-Vorrang ----------

    @Test
    fun anbieterHatVorrangVorPanelBackup() {
        val anbieterProgramm = prog("Anbieter-Sendung", now, now + 3_600_000)
        val panelProgramm = prog("Panel-Sendung", now, now + 3_600_000)
        val anbieter = EpgSource(byId = mapOf("vox.de" to listOf(anbieterProgramm)))
        val panel = EpgSource(byName = mapOf("vox" to listOf(panelProgramm)))

        val treffer = EpgCore.programmesFrom(listOf(anbieter, panel), "vox.de", "DE - VOX HD")

        assertEquals(1, treffer.size)
        assertEquals("Anbieter-Sendung", treffer.first().title)
    }

    @Test
    fun anbieterGewinntAuchUeberDenNamen() {
        val anbieter = EpgSource(byName = mapOf("vox" to listOf(prog("Anbieter", now, now + 60_000))))
        val panel = EpgSource(byName = mapOf("vox" to listOf(prog("Panel", now, now + 60_000))))

        assertEquals("Anbieter", EpgCore.programmesFrom(listOf(anbieter, panel), null, "DE - VOX HD").first().title)
    }

    @Test
    fun panelFuelltNurFehlendeSender() {
        // Anbieter kennt VOX, aber nicht sixx/3sat/arte.
        val anbieter = EpgSource(byId = mapOf("vox.de" to listOf(prog("Anbieter-VOX", now, now + 60_000))))
        val panel = EpgSource(
            byName = mapOf(
                "vox" to listOf(prog("Panel-VOX", now, now + 60_000)),
                "sixx" to listOf(prog("Panel-sixx", now, now + 60_000)),
                "3sat" to listOf(prog("Panel-3sat", now, now + 60_000))
            )
        )
        val kette = listOf(anbieter, panel)

        assertEquals("Anbieter-VOX", EpgCore.programmesFrom(kette, "vox.de", "DE - VOX HD").first().title)
        assertEquals("Panel-sixx", EpgCore.programmesFrom(kette, "unbekannt", "DE - sixx HD").first().title)
        assertEquals("Panel-3sat", EpgCore.programmesFrom(kette, "", "DE - 3sat HD").first().title)
    }

    @Test
    fun panelAliasLiefertSkyCinemaPremieren() {
        val anbieter = EpgSource(byId = mapOf("vox.de" to listOf(prog("VOX", now, now + 60_000))))
        val panel = EpgSource(
            byName = mapOf("skycinemapremiere" to listOf(prog("Film", now, now + 60_000)))
        )

        val treffer = EpgCore.programmesFrom(listOf(anbieter, panel), "kein.tvg.id", "DE - Sky Cinema Premieren HD")

        assertEquals(1, treffer.size)
        assertEquals("Film", treffer.first().title)
    }

    @Test
    fun panelFehlerLoeschtAnbieterDatenNicht() {
        // Panel-Load fehlgeschlagen => leere Panel-Quelle. Anbieter-Daten
        // müssen unverändert weiter geliefert werden.
        val anbieter = EpgSource(byId = mapOf("vox.de" to listOf(prog("Anbieter-VOX", now, now + 60_000))))
        val kette = listOf(anbieter, EpgSource())

        assertEquals("Anbieter-VOX", EpgCore.programmesFrom(kette, "vox.de", "DE - VOX HD").first().title)
        // Ein Sender, den nur das Panel hätte, bleibt leer — aber ohne Absturz.
        assertTrue(EpgCore.programmesFrom(kette, "x", "DE - sixx HD").isEmpty())
    }

    @Test
    fun unbekannterSenderBleibtLeer() {
        val panel = EpgSource(byName = mapOf("vox" to listOf(prog("VOX", now, now + 60_000))))
        assertTrue(EpgCore.programmesFrom(listOf(panel), null, "DE - Syfy HD").isEmpty())
    }

    // ---------- Index-Aufbau ----------

    @Test
    fun indexNutztDisplayNameUndKennungAlsNamen() {
        val progs = mapOf(
            "VOX.de" to listOf(prog("VOX-Sendung", now, now + 60_000)),
            "sixx.de" to listOf(prog("sixx-Sendung", now, now + 60_000))
        )
        val names = mapOf("VOX.de" to "DE - VOX")

        val quelle = EpgCore.source(progs, names)

        assertEquals(listOf("VOX-Sendung"), quelle.byName["vox"]?.map { it.title })
        // Kennung ohne display-name: "sixx.de" -> "sixxde"
        assertEquals(listOf("sixx-Sendung"), quelle.byName["sixxde"]?.map { it.title })
        assertEquals(2, quelle.byId.size)
    }

    @Test
    fun indexOhneIdsFuerLiteGeraete() {
        val progs = mapOf("VOX.de" to listOf(prog("VOX", now, now + 60_000)))
        val quelle = EpgCore.source(progs, mapOf("VOX.de" to "DE - VOX"), withIds = false)

        assertTrue(quelle.byId.isEmpty())
        assertFalse(quelle.isEmpty())
        assertEquals(1, EpgCore.programmes(quelle, "VOX.de", "DE - VOX").size)
    }

    // ---------- Jetzt / Danach ----------

    @Test
    fun jetztUndDanach() {
        val progs = listOf(
            prog("Vorher", now - 7_200_000, now - 3_600_000),
            prog("Jetzt", now - 600_000, now + 1_200_000),
            prog("Danach", now + 1_200_000, now + 3_000_000)
        )
        val (cur, next) = EpgCore.nowAndNext(progs, now)
        assertEquals("Jetzt", cur?.title)
        assertEquals("Danach", next?.title)
    }

    @Test
    fun lueckeZwischenSendungenMeldetNurDanach() {
        val progs = listOf(
            prog("Vorbei", now - 3_600_000, now - 1_800_000),
            prog("Gleich", now + 600_000, now + 3_600_000)
        )
        val (cur, next) = EpgCore.nowAndNext(progs, now)
        assertNull(cur)
        assertEquals("Gleich", next?.title)
    }

    @Test
    fun leereListeMeldetNichts() {
        val (cur, next) = EpgCore.nowAndNext(emptyList(), now)
        assertNull(cur)
        assertNull(next)
    }

    @Test
    fun abgelaufeneQuelleGiltNichtAlsAktuell() {
        assertFalse(EpgCore.fresh(now - 60 * 60 * 1000, now, 15 * 60 * 1000))
        assertTrue(EpgCore.fresh(now + 60 * 60 * 1000, now, 15 * 60 * 1000))
        assertFalse(EpgCore.fresh(0L, now, 15 * 60 * 1000))
    }

    // ---------- Echter Datenbestand des Panels ----------

    /**
     * Prüft gegen das echte Panel-Backup, dass alle Sender, die im Anbieter-EPG
     * fehlen, dort auffindbar sind. Netzwerk-Test: nur mit
     * SMARTYS_EPG_INTEGRATION=1 (sonst übersprungen).
     */
    @Test
    fun panelBackupDecktFehlendeStandardSender() {
        assumeTrue(System.getenv("SMARTYS_EPG_INTEGRATION") == "1")
        val url = java.net.URL(XmltvEpg.PANEL_EPG_URL)
        val verbindung = url.openConnection() as java.net.HttpURLConnection
        verbindung.connectTimeout = 10_000
        verbindung.readTimeout = 120_000
        verbindung.setRequestProperty("User-Agent", "SmartysIPTV-Android-Test")
        val namen = HashSet<String>()
        try {
            assertEquals(200, verbindung.responseCode)
            // Kanaldefinitionen stehen vor dem ersten <programme>; nur dieser
            // Kopfteil wird gelesen (die Datei ist ~38 MB).
            verbindung.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                val regex = Regex("<display-name>([^<]*)</display-name>")
                while (true) {
                    val zeile = reader.readLine() ?: break
                    if (zeile.contains("<programme ")) break
                    regex.find(zeile)?.groupValues?.get(1)?.let { namen += EpgCore.normName(it) }
                }
            }
        } finally {
            verbindung.disconnect()
        }
        assertTrue("Panel-Backup ohne Kanaele", namen.size > 100)

        val sender = listOf(
            "VOX", "VOXup", "sixx", "3sat", "arte", "Kabel Eins Classics", "HGTV",
            "Sky Showcase", "Sky Sport News", "Sky Replay", "Sky Cinema Action",
            "Sky Cinema Premieren", "ProSieben MAXX", "DMAX", "KiKA", "Syfy",
            // Ohne Alias direkt gematcht:
            "E! Entertainment", "n-tv",
            // Alias deluxemusik -> deluxemusic:
            "Deluxe Musik"
        )
        val fehlend = mutableListOf<String>()
        sender.forEach { name ->
            // Playlist-Form und reine Form müssen beide aufloesen.
            listOf(name, "DE - $name HD").forEach { variante ->
                val key = EpgCore.normName(variante)
                val treffer = namen.contains(key) ||
                    (EpgCore.aliasKey(key)?.let { namen.contains(it) } == true)
                if (!treffer) fehlend += variante
            }
        }
        assertTrue("Panel-Backup kennt diese Sender nicht: $fehlend", fehlend.isEmpty())
        // Gegenprobe: "DAZN Bar 1" hat im Panel keinen eigenen Eintrag und wird
        // bewusst NICHT auf "DAZN 1" gemappt (kein erfundenes Mapping).
        assertFalse(
            "DAZN Bar 1 darf nicht auf DAZN 1 gemappt werden",
            namen.contains(EpgCore.normName("DAZN Bar 1"))
        )
        println("Panel-Backup: ${namen.size} Kanalnamen, alle ${sender.size} Sender gefunden")
    }
}
