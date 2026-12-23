package au.com.whiterabbit.secretsquirrels.mlsdev;

import javax.net.ssl.SSLPeerUnverifiedException;
import java.security.cert.CertificateException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;

/** Foreground display only. No credentials, addresses, message IDs or network access. */
public final class PrivacyState {
    public static final long FRESH_MS = 15000L;

    public enum View { OFFLINE, CHECKING, TOR, DIRECT, SECURITY, UNCONFIRMED }

    private long generation, request, completed;
    private View view = View.OFFLINE;
    private boolean directSelected;

    public synchronized long generation() { return generation; }

    public synchronized void reset() {
        generation++;
        request++;
        view = View.OFFLINE;
    }

    /** Call for every route selection. Starts a new generation, like reset(). */
    public synchronized void selectRoute(boolean direct) {
        directSelected = direct;
        reset();
    }

    /**
     * True for as long as direct is selected, whatever the last request did. An idle
     * connection can outlive FRESH_MS and a failed attempt can still expose the IP, so
     * this warning never expires; only selecting Tor clears it.
     */
    public synchronized boolean directSelected() { return directSelected; }

    public synchronized long begin(long scope) {
        if (scope != generation) return -1;
        if (view != View.SECURITY) view = View.CHECKING;
        return ++request;
    }

    public synchronized void finish(long id, String route, Throwable error, long now) {
        if (id < 0 || id != request) return;
        request++;
        if (error == null) {
            view = "TOR".equals(route) ? View.TOR
                : "DIRECT".equals(route) ? View.DIRECT
                : View.UNCONFIRMED;
        } else {
            View next = View.UNCONFIRMED;
            Throwable cause = error;
            for (int i = 0; i < 12 && cause != null; i++, cause = cause.getCause()) {
                if (cause instanceof SSLPeerUnverifiedException
                        || cause instanceof CertificateException) {
                    next = View.SECURITY;
                    break;
                }
                if (cause instanceof ConnectException
                        || cause instanceof NoRouteToHostException
                        || cause instanceof SocketTimeoutException) {
                    next = View.OFFLINE;
                }
            }
            if (view != View.SECURITY) view = next;
        }
        completed = now;
    }

    public synchronized View current(long now) {
        if ((view == View.TOR || view == View.DIRECT)
                && (now < completed || now - completed >= FRESH_MS)) {
            view = View.UNCONFIRMED;
        }
        return view;
    }
}
