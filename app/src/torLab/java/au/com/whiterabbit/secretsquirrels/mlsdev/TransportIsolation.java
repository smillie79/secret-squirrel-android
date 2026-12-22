package au.com.whiterabbit.secretsquirrels.mlsdev;

/**
 * Route-level transport isolation policy.
 *
 * Tor and direct WSS use separate transport credentials, epochs and request
 * headers, and Wire creates a fresh OkHttp client/connection pool for every
 * request (no shared cookies, cache or persistent network identifiers).
 * Messaging identity (MLS state, fingerprints and safety numbers) is kept
 * independently in MlsDevMessaging/identity epoch and is not derived from any
 * transport credential or epoch.
 *
 * Limitation: separate credentials/epochs alone do not guarantee unlinkability.
 * If both routes expose the same MLS mailbox, verified identity, ciphertexts or
 * recognisable traffic patterns, an observer or relay can still correlate them.
 */
public final class TransportIsolation {
    public static final String ROUTE_HEADER = "X-Lab-Route";

    private TransportIsolation() {}

    public static String routeHeader(Route.Mode mode) {
        if (mode == null) throw new IllegalArgumentException("Missing route mode");
        return mode.name();
    }

    public static void requireSeparateEpochs(long torEpoch, long directEpoch) {
        if (torEpoch <= 0 || directEpoch <= 0) {
            throw new IllegalArgumentException("Transport epochs must be positive");
        }
        if (torEpoch == directEpoch) {
            throw new IllegalArgumentException("Transport epochs must be separate");
        }
    }

    public static long epochFor(Route.Mode mode, long torEpoch, long directEpoch) {
        requireSeparateEpochs(torEpoch, directEpoch);
        if (mode == null) throw new IllegalArgumentException("Missing route mode");
        return mode == Route.Mode.TOR ? torEpoch : directEpoch;
    }

    public static void requireSeparateCredentials(String torCredential, String directCredential) {
        if (torCredential == null || torCredential.isEmpty()
                || directCredential == null || directCredential.isEmpty()) {
            throw new IllegalArgumentException("Missing transport credential");
        }
        if (torCredential.equals(directCredential)) {
            throw new IllegalArgumentException("Tor and direct credentials must be separate");
        }
    }
}
