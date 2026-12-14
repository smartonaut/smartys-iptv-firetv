package com.smartys.iptv

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.util.Base64
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Speichert die Xtream-Zugangsdaten verschlüsselt auf dem Gerät.
 * NICHT im Klartext, NICHT hardcodiert.
 *
 * Drei Speicher-Pfade, gesteuert über BuildConfig.USE_KEYSTORE_STORE + API-Level:
 *  - tv-Flavor (FireTV, API >= 23): EncryptedSharedPreferences (unverändert, wie v0.8.6).
 *  - phone-Flavor (Handy, Android 16): direkter Android-Keystore
 *    (SecureStore) — EncryptedSharedPreferences crasht auf Android 15/16.
 *  - lite/tv auf API < 23 (Fire OS 5, Stick 1./2. Gen): normale Prefs +
 *    software-seitige AES-GCM-Verschlüsselung mit aus dem Geräte-Seed
 *    abgeleitetem Schlüssel. MasterKey/AndroidKeyStore-AES-GCM existiert erst
 *    ab API 23 — der bisherige Aufruf von EncryptedSharedPreferences.create
 *    crashte beim ersten Zugriff (Bug-Report P1-3).
 *
 * Player-ID und Pairing-Passwort liegen bewusst in einer EIGENEN, unverschlüsselten
 * Datei (smartys_iptv_identity): beide sind nicht sensitiv (öffentliche Kennung bzw.
 * deterministisch aus ANDROID_ID abgeleitet) und sind damit auto-backup-fähig, ohne
 * dass Line-Zugangsdaten in die Google-Cloud wandern (Bug-Report P2-11).
 *
 * Fail-closed (Bug-Report P2-12): schlägt die Verschlüsselung fehl, wird NICHTS
 * gespeichert; schlägt die Entschlüsselung fehl, kommt null zurück (saubere
 * Neuanlage) — nie ein Ciphertext als „Wert“.
 */
object CredStore {

    private const val PREFS = "smartys_iptv_creds"
    private const val ID_PREFS = "smartys_iptv_identity"
    private const val K_URL = "provider_url"
    private const val K_USER = "username"
    private const val K_PASS = "password"
    private const val K_PROVIDERS = "providers_json"
    private const val K_PLAYER_ID = "player_id"
    private const val K_PAIRING_PW = "pairing_pw"
    /** Herkunft der Player-ID: "hw-v1" (stabil abgeleitet) | "random" (nicht stabil). */
    private const val K_PLAYER_ID_SOURCE = "player_id_source"

    private val useKeystore = BuildConfig.USE_KEYSTORE_STORE
    /** EncryptedSharedPreferences braucht API 23 (MasterKey via AndroidKeyStore). */
    private val useEncryptedPrefs = !useKeystore && Build.VERSION.SDK_INT >= 23
    /** API < 23 im tv/lite-Pfad: Software-Verschlüsselung statt Keystore. */
    private val useSwStore = !useKeystore && !useEncryptedPrefs

    private fun prefs(ctx: Context): SharedPreferences =
        if (useEncryptedPrefs) {
            runCatching {
                EncryptedSharedPreferences.create(
                    ctx,
                    PREFS,
                    MasterKey.Builder(ctx)
                        .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                        .build(),
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
                )
            }.getOrElse {
                // z. B. Restore aus dem Google-Backup mit fremdem Masterkey:
                // die Datei ist unlesbar. Werte verwerfen statt crashen — die
                // App geht damit sauber in Login/Pairing (Bug-Report P2-11).
                android.util.Log.e("SmartysIPTV",
                    "EncryptedSharedPreferences nicht lesbar — lokaler Neuanfang", it)
                val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                p.edit().clear().commit()
                p
            }
        } else {
            // phone: normale Prefs + SecureStore-Wertverschlüsselung;
            // lite/tv auf API < 23: normale Prefs + SW-Schlüssel (swEncrypt).
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        }

    // ---------- API < 23 Software-Fallback ----------

    private const val SW_PREFIX = "enc1:"
    private const val SW_ITERATIONS = 10_000
    private val SW_SALT = "smartys-iptv-sw-store-v1".toByteArray(Charsets.UTF_8)

    /** Schlüssel aus dem Geräte-Seed (ANDROID_ID + Hersteller + Modell). Kein
     *  Keystore-Härtung, aber kein Klartext — auf API-22-Geräten die beste
     *  verfügbare Stufe (der eigentliche Pairing-Schutz sitzt im Panel). */
    private fun swKey(ctx: Context): ByteArray? {
        val seed = PlayerIdentity.deviceSeed(ctx)
        if (seed.isEmpty()) return null
        return runCatching {
            SecCrypto.pbkdf2HmacSha256(seed, SW_SALT, SW_ITERATIONS, 32)
        }.getOrNull()
    }

    /** Verschlüsselt zu "enc1:" + base64(iv || ciphertext). null bei Fehler. */
    private fun swEncrypt(ctx: Context, value: String): String? = runCatching {
        val key = swKey(ctx) ?: return@runCatching null
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"))
        val iv = cipher.iv
        SW_PREFIX + Base64.encodeToString(iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
    }.getOrNull()

    private fun swDecrypt(ctx: Context, tokenB64: String): String? = runCatching {
        val key = swKey(ctx) ?: return@runCatching null
        val raw = Base64.decode(tokenB64, Base64.NO_WRAP)
        if (raw.size <= 12) return@runCatching null
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, raw, 0, 12))
        String(cipher.doFinal(raw, 12, raw.size - 12), Charsets.UTF_8)
    }.getOrNull()

    // ---------- Sichere Wert-Zugriffe (fail-closed) ----------

    /**
     * Schreibt einen Wert verschlüsselt. Fail-closed: bei Verschlüsselungs-
     * FEHLER wird nichts gespeichert (früher: Klartext-Fallback!) und false
     * zurückgegeben. Der Aufrufer loggt; ein erzwungener Klartext wäre der
     * größere Schaden (Logcat/adb liest Prefs mit).
     */
    private fun putSecure(ctx: Context, p: SharedPreferences, key: String, value: String): Boolean {
        val stored = when {
            useKeystore -> SecureStore.encrypt(value)
            useSwStore -> swEncrypt(ctx, value)
            else -> value    // EncryptedSharedPreferences verschlüsselt selbst
        }
        if (stored == null) {
            android.util.Log.e("SmartysIPTV", "CredStore: '$key' nicht verschlüsselbar — Wert nicht gespeichert")
            return false
        }
        return p.edit().putString(key, stored).commit()
    }

    /**
     * Liest einen Wert entschlüsselt zurück. null wenn nicht vorhanden ODER
     * Entschlüsselung fehlschlägt (fail-closed: nie Ciphertext als „Wert“
     * weiterreichen — das erzeugte früher korrupte Player-IDs). null löst bei
     * ID/Pairing die deterministische Neuanlage, bei Lines den regulären
     * Login-Flow aus.
     */
    private fun getSecure(ctx: Context, p: SharedPreferences, key: String): String? {
        val stored = p.getString(key, null) ?: return null
        return when {
            useKeystore -> SecureStore.decrypt(stored).also {
                if (it == null) android.util.Log.e("SmartysIPTV",
                    "CredStore: '$key' nicht entschlüsselbar — Wert wird verworfen")
            }
            useSwStore -> {
                if (!stored.startsWith(SW_PREFIX)) {
                    android.util.Log.e("SmartysIPTV",
                        "CredStore: '$key' hat unbekanntes Format — Wert wird verworfen")
                    null
                } else swDecrypt(ctx, stored.removePrefix(SW_PREFIX))
            }
            else -> stored   // Entschlüsselung passiert transparent in den Prefs
        }
    }

    // ---------- Player-Identität (eigene, backup-fähige Datei) ----------

    private fun idPrefs(ctx: Context): SharedPreferences =
        ctx.getSharedPreferences(ID_PREFS, Context.MODE_PRIVATE)

    /**
     * Liest einen Identitäts-Wert; wandert ihn beim ersten Zugriff einmal aus
     * der (alten) verschlüsselten Cred-Datei hierher. Die ID bleibt dabei
     * UNANTASTBAR. runCatching: nach einem Cloud-Restore mit fremdem Masterkey
     * kann das Entschlüsseln werfen — dann wird der Wert verworfen und sauber
     * neu abgeleitet (deterministisch, also auf demselben Gerät identisch).
     */
    private fun identityOrMigrate(ctx: Context, key: String): String? {
        val idp = idPrefs(ctx)
        idp.getString(key, null)?.takeIf { it.isNotBlank() }?.let { return it }
        val old = runCatching { getSecure(ctx, prefs(ctx), key) }.getOrNull() ?: return null
        val edit = idp.edit().putString(key, old)
        if (key == K_PLAYER_ID && !idp.contains(K_PLAYER_ID_SOURCE)) {
            runCatching { getSecure(ctx, prefs(ctx), K_PLAYER_ID_SOURCE) }.getOrNull()
                ?.let { edit.putString(K_PLAYER_ID_SOURCE, it) }
        }
        edit.commit()
        return old
    }

    /**
     * Player-ID nach PLAYER-IDENTITY.md (v1). Auflösungsreihenfolge:
     *  1. Gespeicherte ID ist UNANTASTBAR — wird NIE neu abgeleitet, geändert
     *     oder migriert (die Panel-Line ist per AES-GCM-AAD an genau diese
     *     ID gebunden; eine andere ID = zugewiesene Line unwiederbringlich weg).
     *  2. Keine gespeicherte ID: deterministisch aus gerätestabilen Merkmalen
     *     ableiten (PlayerIdentity.deviceSeed: ANDROID_ID + Hersteller +
     *     Modell, NIE die Hardware-MAC) — dieselbe Hardware ergibt nach
     *     Neuinstallation/Reflash wieder dieselbe ID (Quelle "hw-v1").
     *  3. Sind keine Merkmale lesbar (ANDROID_ID leer): Zufall via
     *     SecureRandom (Quelle "random" — dann NICHT reinstall-stabil).
     *
     * Warum deterministische Ableitung VERTRETBAR ist, obwohl der frühere
     * Kommentar davor warnte (Rückrechenbarkeit zur Geräte-MAC): In den Seed
     * fließt KEINE MAC, sondern ANDROID_ID + Build.MANUFACTURER + Build.MODEL.
     * ANDROID_ID ist seit Android 8 pro App-Signaturschlüssel + Nutzer stabil
     * und überlebt die Neuinstallation der App. Und die Player-ID ist ohnehin
     * KEIN Geheimnis, sondern eine öffentliche Kennung wie eine MAC (steht
     * lesbar im Pairing-Screen und in der Panel-URL) — die Sicherheit liegt
     * im Pairing-Passwort. SHA-256 ist irreversibel: aus der veröffentlichten
     * ID lässt sich nichts zurückrechnen, was nicht ohnehin öffentlich wäre.
     */
    @Synchronized
    fun playerId(ctx: Context): String {
        // Stufe 1: gespeicherte ID unantastbar, nur lesen (inkl. Migration
        // aus der alten verschlüsselten Datei).
        identityOrMigrate(ctx, K_PLAYER_ID)?.let { return it }
        // Stufe 2/3: deterministisch ableiten oder — ohne lesbare Merkmale — würfeln.
        val seed = PlayerIdentity.deviceSeed(ctx)
        val id: String
        val source: String
        if (seed.isNotEmpty()) {
            id = PlayerIdentity.derivePlayerId(seed)
            source = "hw-v1"
        } else {
            val bytes = ByteArray(6)
            java.security.SecureRandom().nextBytes(bytes)
            bytes[0] = ((bytes[0].toInt() and 0xFE) or 0x02).toByte()   // lokal administriert
            id = bytes.joinToString(":") { String.format("%02X", (it.toInt() and 0xFF)) }
            source = "random"
        }
        // commit() statt apply(): synchrone Disk-Speicherung. Die Player-ID ist
        // PAIRING-KRITISCH — ein verlorener async-Write wuerde beim naechsten
        // Start eine NEUE ID generieren und die Web-Registrierung entkoppeln.
        idPrefs(ctx).edit()
            .putString(K_PLAYER_ID, id)
            .putString(K_PLAYER_ID_SOURCE, source)
            .commit()
        return id
    }

    /**
     * Pairing-Passwort: vom Gerät generiert (12 Zeichen, kryptographisch sicher).
     * Wird beim ersten Start erzeugt und im Pairing-Screen angezeigt (IBPlayer-Modell);
     * mit Player-ID zusammen das Login für die Website.
     */
    @Synchronized
    fun pairingPw(ctx: Context): String {
        identityOrMigrate(ctx, K_PAIRING_PW)?.let { return it }
        // Deterministisch aus demselben Geraete-Seed wie die Player-ID.
        // Vorher wurde hier gewuerfelt und nur lokal gespeichert: nach einer
        // Neuinstallation kam ein NEUES Passwort heraus, das Panel kannte nur
        // das alte -> Pairing 401 -> App zeigte "Noch keine Playlist hinterlegt".
        // Jetzt ueberlebt das Passwort die Neuinstallation wie die Player-ID.
        val seed = PlayerIdentity.deviceSeed(ctx)
        val pw = if (seed.isNotEmpty()) {
            PlayerIdentity.derivePairingPw(seed)
        } else {
            // Keine lesbaren Geraetemerkmale: zwangslaeufig wuerfeln
            // (dann NICHT reinstall-stabil, wie bei der Player-ID).
            val CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghjkmnpqrstuvwxyz23456789"
            val rnd = java.security.SecureRandom()
            val sb = StringBuilder(12)
            val buf = ByteArray(12)
            rnd.nextBytes(buf)
            for (b in buf) sb.append(CHARS[Math.floorMod(b.toInt(), CHARS.length)])
            sb.toString()
        }
        // commit() wie bei der Player-ID: Pairing-Passwort darf niemals durch
        // einen verlorenen async-Write "neu generiert" werden.
        idPrefs(ctx).edit().putString(K_PAIRING_PW, pw).commit()
        return pw
    }

    fun save(ctx: Context, url: String, user: String, pass: String) {
        saveAll(ctx, listOf(Creds(url, user, pass)))
    }

    /** Speichert eine Liste von Providern (verschlüsselt, als JSON). */
    fun saveAll(ctx: Context, providers: List<Creds>) {
        val arr = org.json.JSONArray()
        providers.forEach { c ->
            arr.put(org.json.JSONObject().put("url", c.url).put("user", c.user)
                .put("pass", c.pass).put("epg", c.epgUrl))
        }
        val p = prefs(ctx)
        putSecure(ctx, p, K_PROVIDERS, arr.toString())
        // Legacy-Einzelfelder weiterhin pflegen (primary = erster) für Rückwärtskompatibilität
        val first = providers.firstOrNull()
        if (first != null) {
            putSecure(ctx, p, K_URL, first.url.trim().trimEnd('/'))
            putSecure(ctx, p, K_USER, first.user.trim())
            putSecure(ctx, p, K_PASS, first.pass)
        }
    }

    data class Creds(
        val url: String,
        val user: String,
        val pass: String,
        /** Optionaler eigener EPG-Link (z. B. XMLTV-Export eines Receivers). */
        val epgUrl: String = ""
    ) {
        /**
         * Stabiler Schluessel fuer die Profil-Bindung: URL + User. Ueberlebt
         * Umbenennungen der Line im Panel (anders als der Listen-Index).
         */
        val key: String get() = "$url|$user"
        fun streamUrl(streamId: String, ext: String = "m3u8"): String =
            "$url/live/$user/$pass/$streamId.$ext"

        fun movieUrl(streamId: String, ext: String = "mp4"): String =
            "$url/movie/$user/$pass/$streamId.$ext"

        fun seriesUrl(episodeId: String, ext: String = "mp4"): String =
            "$url/series/$user/$pass/$episodeId.$ext"

        /** Catch-up/Timeshift: start=Unix-Sekunden, duration=Archiv-Stunden. */
        fun timeshiftUrl(streamId: String, startEpoch: Long, durationHours: Int): String =
            "$url/timeshift/$user/$pass/$durationHours/$startEpoch/$streamId.m3u8"
    }

    fun load(ctx: Context): Creds? {
        val p = prefs(ctx)
        val url = getSecure(ctx, p, K_URL) ?: return null
        val user = getSecure(ctx, p, K_USER) ?: return null
        val pass = getSecure(ctx, p, K_PASS) ?: return null
        return Creds(url, user, pass)
    }

    /** Lädt ALLE gespeicherten Provider (JSON); Fallback auf Legacy-Einzelfeld. */
    fun loadAll(ctx: Context): List<Creds> {
        val p = prefs(ctx)
        val json = runCatching { getSecure(ctx, p, K_PROVIDERS) }.getOrNull()
        if (json != null) {
            return runCatching {
                val arr = org.json.JSONArray(json)
                (0 until arr.length()).map { i ->
                    val o = arr.getJSONObject(i)
                    Creds(o.getString("url"), o.getString("user"), o.getString("pass"),
                        o.optString("epg", ""))
                }
            }.getOrDefault(emptyList())
        }
        // Fallback: alter Einzel-Provider
        return runCatching { load(ctx) }.getOrNull()?.let { listOf(it) } ?: emptyList()
    }

    fun clear(ctx: Context): Boolean {
        val a = prefs(ctx).edit().clear().commit()
        val b = idPrefs(ctx).edit().clear().commit()
        return a && b
    }

    // ---------- Line-Labels (eigene Namen, keine Secrets -> Klartext-Prefs) ----------
    // Der User will Lines umbenennen ("Alex", "Wohnzimmer") statt die nackten
    // Xtream-Codes zu sehen. Key ist Creds.key (url|user), damit die Namen beim
    // Neuladen der Lines stabil bleiben.
    private const val LABELS_PREF = "smartys_line_labels"

    fun lineLabel(ctx: Context, key: String): String? =
        ctx.getSharedPreferences(LABELS_PREF, Context.MODE_PRIVATE)
            .getString(key, null)?.takeIf { it.isNotBlank() }

    fun setLineLabel(ctx: Context, key: String, name: String) {
        val sp = ctx.getSharedPreferences(LABELS_PREF, Context.MODE_PRIVATE)
        val trimmed = name.trim()
        if (trimmed.isEmpty()) sp.edit().remove(key).apply()
        else sp.edit().putString(key, trimmed).apply()
    }
}
