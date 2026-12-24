package au.com.whiterabbit.secretsquirrels.mlsdev.assist;
import java.util.*;
/** One incident, one independent local row per pre-approved individual session.
 * Does not hold plaintext, collect keys or contact peers. Single controller thread.
 */
public final class Fanout {
    public enum State { QUEUED, WAIT_ROUTE, WAIT_CAPACITY, PENDING_ACK, DELIVERED, RESPONDING, UNAVAILABLE, REVOKED, EXPIRED }
    private final Map<String,State> rows=new LinkedHashMap<>();
    private final long id, until;
    public Fanout(Assist.Alert a,List<String> sessions,long deadline){
        Assist.require(deadline>a.created && !sessions.isEmpty() && sessions.size()<=8);
        id=a.incident;until=deadline;
        for(String s:sessions)Assist.require(s!=null && !s.trim().isEmpty() && rows.put(s,State.QUEUED)==null);
        Assist.require(a.kind!=Assist.Kind.PICKUP || rows.size()==1);
    }
    private boolean pending(String s,long now){
        State x=rows.get(s);
        if(x!=State.QUEUED && x!=State.WAIT_ROUTE && x!=State.WAIT_CAPACITY && x!=State.PENDING_ACK)return false;
        if(now>=until){rows.put(s,State.EXPIRED);return false;}return true;
    }
    public void revoke(String s){if(rows.containsKey(s))rows.put(s,State.REVOKED);}
    public void localResult(String s,long now,boolean routeApproved,Assist.Fit fit,boolean accepted){
        if(!pending(s,now))return;
        if(rows.get(s)==State.PENDING_ACK)return;
        rows.put(s,!routeApproved?State.WAIT_ROUTE:fit!=Assist.Fit.FITS?State.WAIT_CAPACITY:
            accepted?State.PENDING_ACK:State.QUEUED);
    }
    /** Invoke only after MLS and original per-recipient message-ID verification by the host. */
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
