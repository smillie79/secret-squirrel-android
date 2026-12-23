package au.com.whiterabbit.secretsquirrels.mlsdev;

import static au.com.whiterabbit.secretsquirrels.mlsdev.PrivacyState.View.*;

import java.io.IOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.security.cert.CertificateException;
import javax.net.ssl.SSLPeerUnverifiedException;

/** Host regression test for PrivacyState; compiled/run by test_ci_tools.py. */
public class PrivacyStateTest {
    static void expect(PrivacyState state, PrivacyState.View view, long now) {
        PrivacyState.View actual = state.current(now);
        if (actual != view) throw new AssertionError("expected " + view + ", got " + actual);
    }

    static void expectDirect(PrivacyState state, boolean direct) {
        if (state.directSelected() != direct)
            throw new AssertionError("expected direct warning " + direct);
    }

    static long start(PrivacyState state) {
        return state.begin(state.generation());
    }

    public static void main(String[] args) {
        PrivacyState p = new PrivacyState();
        expect(p, OFFLINE, 0);
        long id = start(p);
        expect(p, CHECKING, 0);
        p.finish(id, "TOR", null, 1);
        expect(p, TOR, 15000);
        expect(p, UNCONFIRMED, 15001);
        p.finish(start(p), "DIRECT", null, 16000);
        expect(p, DIRECT, 16001);

        // Stale scopes and stale replies are ignored after reset.
        long oldGeneration = p.generation();
        id = start(p);
        p.reset();
        expect(p, OFFLINE, 17000);
        p.finish(id, "TOR", null, 17000);
        expect(p, OFFLINE, 17000);
        p.finish(p.begin(oldGeneration), "DIRECT", null, 17001);
        expect(p, OFFLINE, 17001);

        // Overlapping requests: only the current request id completes.
        long first = start(p);
        long second = start(p);
        p.finish(first, "TOR", null, 18000);
        expect(p, CHECKING, 18001);
        p.finish(second, "DIRECT", null, 18001);
        expect(p, DIRECT, 18001);

        // Connect/timeout failures map to Offline; generic failure to Unconfirmed.
        p.finish(start(p), "TOR", new ConnectException("offline"), 19000);
        expect(p, OFFLINE, 19000);
        p.finish(start(p), "TOR", new NoRouteToHostException("no route"), 19001);
        expect(p, OFFLINE, 19001);
        p.finish(start(p), "TOR", new SocketTimeoutException("timeout"), 19002);
        expect(p, OFFLINE, 19002);
        p.finish(start(p), "TOR", new IOException("unconfirmed"), 19003);
        expect(p, UNCONFIRMED, 19003);

        // Typed TLS failures map to Security (red).
        p.finish(start(p), "TOR",
            new IOException("outer", new SSLPeerUnverifiedException("bad pin")), 20000);
        expect(p, SECURITY, 20000);
        // Security remains sticky across later errors until a verified success or reset.
        p.finish(start(p), "TOR", new SocketTimeoutException(), 21000);
        expect(p, SECURITY, 21000);
        p.finish(start(p), "TOR", new IOException("still failing"), 21001);
        expect(p, SECURITY, 21001);
        p.finish(start(p), "TOR", null, 22000);
        expect(p, TOR, 22000);

        p.finish(start(p), "TOR",
            new IOException("outer", new IOException("middle", new CertificateException("bad cert"))),
            23000);
        expect(p, SECURITY, 23000);
        p.reset();
        expect(p, OFFLINE, 23000);

        // Unknown route successes are unconfirmed, not green or amber.
        p.finish(start(p), "OTHER", null, 24000);
        expect(p, UNCONFIRMED, 24000);

        // The direct warning outlives the 15 s expiry, failures and credential edits.
        p.selectRoute(true);
        expectDirect(p, true);
        expect(p, OFFLINE, 25000);
        p.finish(start(p), "DIRECT", null, 25000);
        expect(p, DIRECT, 25001);
        expect(p, UNCONFIRMED, 40000);
        expectDirect(p, true);
        p.finish(start(p), "DIRECT", new SocketTimeoutException(), 41000);
        expect(p, OFFLINE, 41000);
        expectDirect(p, true);
        p.reset();
        expectDirect(p, true);
        // Selecting Tor clears it, and a late direct reply cannot bring it back.
        id = start(p);
        p.selectRoute(false);
        p.finish(id, "DIRECT", null, 42000);
        expect(p, OFFLINE, 42000);
        expectDirect(p, false);

        System.out.println(
            "PASS privacy state route display, expiry, stale scopes/replies, failure classification");
    }
}
