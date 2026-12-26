package au.com.whiterabbit.secretsquirrels.lora

import android.content.Context
import androidx.core.content.edit

/**
 * How secure text picks a bearer when more than one is available.
 *
 * `AUTO` sends over the internet first and falls back to LoRa when a paired
 * radio is connected and the relay is unreachable. `PREFER_LORA` uses a
 * connected LoRa radio first for short one-to-one texts. `INTERNET_ONLY` never
 * uses LoRa. HF is a beta placeholder and is not selectable in 0.4.2.
 */
enum class SecureRoutePolicy(val prefValue: String, val label: String, val description: String) {
    AUTO(
        "auto",
        "Auto",
        "Internet first (Wi-Fi or mobile data), then LoRa when a paired radio is connected and the internet is unreachable."
    ),
    PREFER_LORA(
        "prefer_lora",
        "Prefer LoRa",
        "Short one-to-one texts use the connected LoRa radio first, with the internet as fallback."
    ),
    INTERNET_ONLY(
        "internet_only",
        "Internet only",
        "Always use the internet relay; LoRa is not used for encrypted text."
    );

    fun next(): SecureRoutePolicy {
        val all = values()
        return all[(ordinal + 1) % all.size]
    }

    companion object {
        fun fromPref(value: String?): SecureRoutePolicy =
            values().firstOrNull { it.prefValue == value } ?: AUTO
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
                .getString(KEY_POLICY, SecureRoutePolicy.AUTO.prefValue)
        )

    fun set(context: Context, policy: SecureRoutePolicy) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit { putString(KEY_POLICY, policy.prefValue) }
    }
}
