package com.smartys.iptv

/**
 * Maskierung für Log-Ausgaben (Bug-Report P2-4).
 *
 * Xtream-Stream-URLs tragen Benutzer UND Passwort direkt im Pfad
 * (/live/<user>/<pass>/<id>.m3u8). Logcat ist per adb — auf Fire OS teils
 * auch über System-Logs — für jede App lesbar, die Zugangsdaten gehören
 * deshalb in keinen Log.
 */
object LogMask {

    /** /live|movie|series|timeshift/<user>/<pass>/ → /live/<mask>/<mask>/ (siehe CRED_PATH) */
    private val CRED_PATH = Regex("(/(?:live|movie|series|timeshift)/)[^/?]+/[^/?]+/")

    /** URL zum Loggen: Credentials im Pfad werden ersetzt, unbekannte
     *  Formate auf Schema+Host gekürzt (Query könnte user/pass enthalten). */
    fun url(u: String): String {
        val masked = CRED_PATH.replace(u) { m -> m.groupValues[1] + "*/*/" }
        if (masked != u) return masked
        val scheme = u.indexOf("//")
        val pathStart = u.indexOf('/', startIndex = if (scheme < 0) 0 else scheme + 2)
        return if (pathStart > 0) u.substring(0, pathStart) + "/…" else u
    }

    /** Benutzername anonymisieren (Login-Logs): nur Präfix bleibt sichtbar. */
    fun user(u: String): String = if (u.length <= 2) "**" else u.take(2) + "***"
}
