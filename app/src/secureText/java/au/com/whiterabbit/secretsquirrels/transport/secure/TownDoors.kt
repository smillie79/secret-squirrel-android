package au.com.whiterabbit.secretsquirrels.transport.secure

import au.com.whiterabbit.secretsquirrels.identity.IdentityKeyStore
import au.com.whiterabbit.secretsquirrels.town.Town
import au.com.whiterabbit.secretsquirrels.town.Towns
import au.com.whiterabbit.secretsquirrels.transport.DirectoryClient
import au.com.whiterabbit.secretsquirrels.transport.RelayRoute
import au.com.whiterabbit.secretsquirrels.transport.Way
import java.io.IOException
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.HttpsURLConnection

/** Ways to reach the boxes in [Towns], kept so each remembers its own state. */
internal object TownDoors {
    private val clients = ConcurrentHashMap<Town, InternetRelayClient>()

    fun open(): List<TownDoor> {
        val towns = Towns.usable()
        clients.keys.retainAll(towns.toSet())
        return towns.map { TownDoor(it.id, client(it)) }
    }

    private fun client(town: Town): InternetRelayClient = clients.getOrPut(town) {
        InternetRelayClient(listOf("https://${town.address}/v1"), CONNECT_MS, READ_MS, TownLink(town))
    }

    /** Waits until something arrives at the box. Null if it could not be reached. */
    fun wait(town: Town, handle: String, mark: Long): Long? =
        if (town !in Towns.usable()) null else try {
            client(town).wait(handle, mark)
        } catch (_: IOException) {
            null
        }

    private const val CONNECT_MS = 2_000
    private const val READ_MS = 10_000
}

internal class TownLink(private val town: Town) : RelayLink {
    override fun connect(url: URL): Way = Way(Towns.open(town, url), RelayRoute.TOWN)
    override fun timeout(ms: Int): Int = ms
    override fun done(connection: HttpsURLConnection) = connection.disconnect()

    /**
     * The box's own key goes into everything signed for it. Otherwise whoever runs the box
     * could pass a request on to the main relay and be answered as this person.
     */
    override val signedFor: String = "ss-town-v1\n${town.key}\n"

    /** How far the box's clock is from this phone's. Routers lose the time in a blackout. */
    @Volatile
    private var ahead = 0L

    override fun now(): Long = System.currentTimeMillis() / 1000L + ahead

    override fun putRight(handle: String, refusal: RelayHttpException): Boolean {
        if (refusal.status == 401) return introduce(handle)
        if (!refusal.error.startsWith("clock ")) return false
        val theirs = refusal.error.removePrefix("clock ").toLongOrNull() ?: return false
        ahead = theirs - System.currentTimeMillis() / 1000L
        return true
    }

    /**
     * The box has not met this phone. It is told the # name and public key and nothing else:
     * no display name, phone number or email address.
     */
    private fun introduce(handle: String): Boolean {
        val publicKey = IdentityKeyStore.publicKeyBase64() ?: return false
        val fingerprint = IdentityKeyStore.publicFingerprint()?.trim()?.lowercase() ?: return false
        val profile = DirectoryClient.ProfileRequest(
            handle = handle,
            displayName = "",
            fingerprint = fingerprint,
            publicKey = publicKey,
            discoverName = false,
            discoverPhone = false,
            discoverEmail = false,
            phone = "",
            email = "",
            avatar = ""
        )
        val signature = IdentityKeyStore.signSha256((signedFor + profile.canonical()).toByteArray()) ?: return false
        val card = IdentityKeyStore.signSha256(profile.publicCardCanonical().toByteArray()) ?: return false
        return Towns.post(town, "/v1/profile", profile.toJson(signature, card).toString().toByteArray()) in 200..299
    }
}
