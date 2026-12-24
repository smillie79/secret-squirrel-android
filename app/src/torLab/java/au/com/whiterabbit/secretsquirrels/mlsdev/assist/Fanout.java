package au.com.whiterabbit.secretsquirrels.mlsdev.assist;
import java.util.*;
/** One incident, one independent local row per pre-approved individual session.
 * Does not hold plaintext, collect keys or contact peers. Single controller thread.
 *
 * <p>Delivery state and authorisation state are independent. Revocation blocks future
 * transmission but never overwrites historical delivery or responding outcomes.</p>
 */
public final class Fanout {
    public enum State { QUEUED, WAIT_ROUTE, WAIT_CAPACITY, PENDING_ACK, DELIVERED, RESPONDING, UNAVAILABLE, EXPIRED }
    public enum Auth { ACTIVE, REVOKED }
    private final Map<String,State> rows=new LinkedHashMap<>();
    private final Map<String,Auth> auth=new LinkedHashMap<>();
    private final long id, until;
    public Fanout(Assist.Alert a,List<String> sessions,long deadline){
        Assist.require(deadline>a.created && !sessions.isEmpty() && sessions.size()<=8);
        id=a.incident;until=deadline;
        for(String s:sessions){
            Assist.require(s!=null && !s.trim().isEmpty() && rows.put(s,State.QUEUED)==null);
            auth.put(s,Auth.ACTIVE);
        }
        Assist.require(a.kind!=Assist.Kind.PICKUP || rows.size()==1);
    }
    private static boolean isPending(State x){
        return x==State.QUEUED || x==State.WAIT_ROUTE || x==State.WAIT_CAPACITY || x==State.PENDING_ACK;
    }
    private boolean pending(String s,long now){
        State x=rows.get(s);
        if(!isPending(x))return false;
        // Revocation blocks future transmission and preserves the observed delivery state.
        if(auth.get(s)==Auth.REVOKED)return false;
        if(now>=until){rows.put(s,State.EXPIRED);return false;}
        return true;
    }
    /** Revokes future transmission for one session without changing delivery history. */
    public void revoke(String s){if(auth.containsKey(s))auth.put(s,Auth.REVOKED);}
    /** Current authorisation property for a session (null if unknown). */
    public Auth authorisation(String s){return auth.get(s);}
    /** Snapshot of the independent authorisation property; does not mutate delivery rows. */
    public Map<String,Auth> authSnapshot(){return new LinkedHashMap<>(auth);}
    public void localResult(String s,long now,boolean routeApproved,Assist.Fit fit,boolean accepted){
        if(!pending(s,now))return;
        if(auth.get(s)==Auth.REVOKED)return;
        if(rows.get(s)==State.PENDING_ACK)return;
        rows.put(s,!routeApproved?State.WAIT_ROUTE:fit!=Assist.Fit.FITS?State.WAIT_CAPACITY:
            accepted?State.PENDING_ACK:State.QUEUED);
    }
    /** Invoke only after MLS and original per-recipient message-ID verification by the host.
     * A late authenticated outcome for an earlier handoff may still reconcile after
     * revocation; revocation prevents future local transmission, not historical receipt. */
    public boolean verified(String session,long incident,long now,State result){
        if(id!=incident || now>=until || !rows.containsKey(session))return false;
        State prev=rows.get(session);
        if(prev!=State.PENDING_ACK && prev!=State.DELIVERED)return false;
        if(result!=State.DELIVERED && result!=State.RESPONDING && result!=State.UNAVAILABLE)return false;
        if(prev==result)return false;
        rows.put(session,result);return true;
    }
    public Map<String,State> snapshot(long now){
        for(String s:rows.keySet())pending(s,now);
        return new LinkedHashMap<>(rows);
    }
}
