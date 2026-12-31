package au.com.whiterabbit.secretsquirrels.lora

import android.content.Context
import androidx.core.content.edit

/**
 * How secure text picks a bearer when more than one is available.
 *
 * `P2P_FIRST` (the testing-build default) tries nearby phone-to-phone carrying
 * first, then the internet relay as the failsafe, and LoRa for short
 * one-to-one texts if the relay cannot be reached. `AUTO` sends over the
 * internet first and falls back to LoRa only for short one-to-one texts when a
 * paired radio is connected and the relay is unreachable. `PREFER_LORA` uses a
 * connected LoRa radio first for short one-to-one texts, with the internet as
 * fallback. `INTERNET_ONLY` never uses nearby carrying or LoRa. Group chats,
 * welcomes and commits stay internet-only. Top Secret is always Tor-only and
 * never falls back to nearby radio or LoRa. HF is a beta placeholder and is
 * not selectable.
 */
enum class SecureRoutePolicy(val prefValue: String, val label: String, val description: String) {
    P2P_FIRST(
        "p2p_first",
        "Nearby first",
        "Tries phone-to-phone delivery over Bluetooth first. If it cannot deliver, the internet relay takes over, then LoRa for short one-to-one texts. Top Secret stays Tor-only."
    ),
    PREFER_LORA(
        "prefer_lora",
        "LoRa first",
        "Short one-to-one texts use the connected LoRa radio first (broadcast), with the internet as fallback; group chats stay internet-only."
    ),
    INTERNET_ONLY(
        "internet_only",
        "Internet only",
        "Always use the internet relay; nearby carrying and LoRa are never used for encrypted text."
    ),
    AUTO(
        "auto",
        "Internet first",
        "Internet first (Wi-Fi or mobile data). If the relay is unreachable, short one-to-one texts fall back to a connected LoRa radio (broadcast); group chats never use LoRa."
    );

    fun next(): SecureRoutePolicy {
        val all = values()
        return all[(ordinal + 1) % all.size]
    }

    companion object {
        fun fromPref(value: String?): SecureRoutePolicy =
            values().firstOrNull { it.prefValue == value } ?: P2P_FIRST
    }
}

/** Shared preferences for the secure-text bearer route policy. */
object SecureRouteStore {
    const val PREFS_NAME = "ss_route_prefs"
    const val KEY_POLICY = "secure_text_route_policy"

    fun get(context: Context): SecureRoutePolicy =
        SecureRoutePolicy.fromPref(
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_POLICY, SecureRoutePolicy.P2P_FIRST.prefValue)
        )

    fun set(context: Context, policy: SecureRoutePolicy) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit { putString(KEY_POLICY, policy.prefValue) }
    }
}
