# Smartys Player — ProGuard/R8-Regeln (Release, Bug-Report P2-16)
#
# Media3 und Compose bringen eigene Consumer-Rules mit; hier stehen die
# Reflexions-Inseln, die R8 sonst wegoptimiert: Gson-Modelle, Retrofit-
# Interfaces und die App-Einstiegspunkte.

# --- App-Einstiegspunkte (Manifest-Referenzen) ---
-keep class com.smartys.iptv.MainActivity { *; }
-keep class com.smartys.iptv.IptvApp { *; }

# --- Gson: Modelle werden per Reflexion befuellt (Unsafe + @SerializedName).
# Ohne diese Rules verschwinden Felder bzw. Typ-Informationen und Panels
# liefern nur noch null-Felder.
-keepattributes Signature, *Annotation*
-keep class com.google.gson.reflect.TypeToken { *; }
-keep class * extends com.google.gson.reflect.TypeToken
-keepclassmembers,allowobfuscation class com.smartys.iptv.** {
    @com.google.gson.annotations.SerializedName <fields>;
}
-keep class com.smartys.iptv.UserInfo { *; }
-keep class com.smartys.iptv.ServerInfo { *; }
-keep class com.smartys.iptv.PanelAuth { *; }
-keep class com.smartys.iptv.Category { *; }
-keep class com.smartys.iptv.LiveStream { *; }
-keep class com.smartys.iptv.EpgEntry { *; }
-keep class com.smartys.iptv.ShortEpg { *; }
-keep class com.smartys.iptv.VodStream { *; }
-keep class com.smartys.iptv.SeriesStream { *; }
-keep class com.smartys.iptv.VodInfo { *; }
-keep class com.smartys.iptv.SeriesEpisode { *; }
-keep class com.smartys.iptv.SeriesSeason { *; }
-keep class com.smartys.iptv.SeriesInfo { *; }

# --- Retrofit: HTTP-Interfaces nur per Annotation auffindbar halten ---
-if interface * { @retrofit2.http.* <methods>; }
-keep,allowobfuscation interface <1>
-keep,allowobfuscation,allowshrinking class kotlin.coroutines.Continuation
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn retrofit2.**

# --- Tink/AndroidKeyStore (security-crypto, EncryptedSharedPreferences) ---
-keep class com.google.crypto.tink.** { *; }
-dontwarn com.google.crypto.tink.**

# --- Compose/Media3-Laufzeit: bekannte optionale Pfad-Abhaengigkeiten ---
-dontwarn androidx.media3.**
-dontwarn android.telephony.**
