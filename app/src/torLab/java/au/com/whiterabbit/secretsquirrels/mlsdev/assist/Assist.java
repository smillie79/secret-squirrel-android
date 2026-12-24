package au.com.whiterabbit.secretsquirrels.mlsdev.assist;

import java.io.*;
import java.util.*;
import java.security.SecureRandom;

/** Host-testable private distress payload and foreground prompt logic. No I/O. */
public final class Assist {
    private Assist() {}
    static void require(boolean b) { if(!b) throw new IllegalArgumentException("Invalid alert field"); }
    public enum Kind { SOS, MEDICAL, FALL, FIRE, STRANDED, PICKUP }
    public enum Stage { IDLE, CHECK, TYPE, COUNT, REVIEW, CONFIRMED, UNCONFIRMED, CANCELLED, TIMED_OUT }
    public static final int MOBILITY=1, SPEECH=2, HEARING=4;
    public static final class Flow {
        private Stage state=Stage.IDLE;
        private boolean auto;
        private long deadline;
        private Kind kind;
        private int count;
        public Stage state(){return state;}
        public Kind kind(){return kind;}
        public int people(){return count;}
        public boolean active(){return state==Stage.CHECK || state==Stage.TYPE || state==Stage.COUNT || state==Stage.REVIEW;}
        public boolean ready(){return state==Stage.CONFIRMED || state==Stage.UNCONFIRMED;}
        public long remaining(long now){return Math.max(0,deadline-now);}
        public void begin(boolean possibleFall, boolean fallOptIn, boolean manualTimeout,
                          boolean fallTimeout, boolean hasContact,long now) {
            require(state==Stage.IDLE && hasContact && (!possibleFall || fallOptIn));
            auto=possibleFall?fallTimeout:manualTimeout;
            kind=possibleFall?Kind.FALL:Kind.SOS;
            move(Stage.CHECK,now);
        }
        private void move(Stage s,long now){state=s; deadline=now+60000;}
        public void cancel(){if(active()){auto=false;state=Stage.CANCELLED;}}
        public void tick(long now) {
            if(active() && now>=deadline) state=auto?Stage.UNCONFIRMED:Stage.TIMED_OUT;
        }
        public String question(){
            switch(state){
                case CHECK:return (kind==Kind.FALL?"Possible fall. ":"")+"Do you need help? Say yes or cancel.";
                case TYPE:return "Say medical, fall, fire, stranded or SOS.";
                case COUNT:return "How many people need help? Say one to nine or unknown.";
                case REVIEW:return kind+" alert. People "+(count==0?"unknown":count)+". Say send alert, change or cancel.";
                default:return state.toString();
            }
        }
        public String timerLabel(){return auto?"Unconfirmed test alert in ":"Test closes in ";}
        public boolean answer(String input,long now){
            if(!active() || input==null)return false;
            String s=input.trim().toLowerCase(Locale.ROOT).replaceAll("[.!?]+$","");
            if(s.equals("cancel")||s.equals("i am safe")||s.equals("i'm safe")||s.equals("no")){
                cancel(); return true;
            }
            tick(now);
            if(!active())return false;
            switch(state){
                case CHECK:
                    if(!s.equals("yes")&&!s.equals("help"))return false;
                    // Timeout consent applies only to the initial no-response check.
                    auto=false; move(Stage.TYPE,now);return true;
                case TYPE:
                    for(Kind k:Kind.values()) if(k!=Kind.PICKUP && k.name().equalsIgnoreCase(s)){
                        kind=k;move(Stage.COUNT,now);return true;
                    }
                    return false;
                case COUNT:
                    String[] words={"unknown","one","two","three","four","five","six","seven","eight","nine"};
                    for(int i=0;i<words.length;i++)if(s.equals(words[i])||s.equals(""+i)){
                        count=i;move(Stage.REVIEW,now);return true;
                    }
                    return false;
                case REVIEW:
                    if(s.equals("change")){count=0; move(Stage.TYPE,now);return true;}
                    if(s.equals("send alert")){state=Stage.CONFIRMED;return true;}
                    return false;
                default:return false;
            }
        }
        public void sendButton(long now){tick(now);if(active())state=Stage.CONFIRMED;}
    }

    /** Synthetic candidate detector. Units m/s^2 including gravity and monotonic milliseconds.
     * Phone drops can trigger. No clinical validation. Never calls a sender. */
    public static final class Motion {
        private boolean enabled;
        private long last=-1,low=-1,impact=-1,still=-1,cooldown;
        public void enable(boolean b){enabled=b; last=low=impact=still=-1;cooldown=0;}
        public boolean sample(long t,double magnitude){
            if(!enabled || t<cooldown)return false;
            if(t<0 || !Double.isFinite(magnitude)||magnitude<0 || (last>=0 && (t<=last || t-last>250))){
                last=low=impact=still=-1;return false;
            }
            last=t;
            if(impact<0){
                if(magnitude<4 && low<0)low=t;
                if(low>=0 && t-low>1100)low=-1;
                if(low>=0 && t-low>=80 && magnitude>=24){impact=t; low=-1;}
                return false;
            }
            if(t-impact>12000){impact=still=-1;return false;}
            if(Math.abs(magnitude-9.81)>1.1){still=-1;return false;}
            if(still<0)still=t;
            if(t-still<5000)return false;
            impact=still=-1;cooldown=t+120000;return true;
        }
    }

    static final SecureRandom RANDOM=new SecureRandom();
    public static final class Fix {
        public final double lat,lon;
        public final int metres;
        public final long seconds;
        public Fix(double lat,double lon,int metres,long seconds){
            require(Math.abs(lat)<=90 && Math.abs(lon)<=180 && metres>0 && metres<=65535 && seconds>0 && seconds<=0xffffffffL);
            this.lat=lat;this.lon=lon;this.metres=metres;this.seconds=seconds;
        }
    }
    public static final class Alert {
        public final Kind kind;
        public final int people,needs;
        public final boolean confirmed;
        public final long incident,created;
        public final Fix fix;
        public final String callback;
        public Alert(Kind k,int n,int flags,boolean ok,long id,long utc,Fix f,String phone){
            require(k!=null && n>=0 && n<=9 && flags>=0 && flags<=7 && utc>0 && utc<=0xffffffffL);
            require(f==null || (f.seconds<=utc && utc-f.seconds<=120));
            require(phone!=null && (phone.isEmpty() || phone.matches("[+][1-9][0-9]{6,14}")));
            require(k!=Kind.PICKUP || (ok && f!=null && flags==0 && phone.isEmpty() && n==0));
            kind=k;people=n;needs=flags;confirmed=ok;incident=id;created=utc;fix=f;callback=phone;
        }
        public byte[] encode() throws IOException {
            ByteArrayOutputStream buf=new ByteArrayOutputStream();
            DataOutputStream out=new DataOutputStream(buf);
            out.writeByte(1);out.writeByte(kind.ordinal()|(confirmed?8:0)|(fix!=null?16:0)|(callback.isEmpty()?0:32));
            out.writeByte(people);out.writeByte(needs);out.writeLong(incident);out.writeInt((int)created);
            if(fix!=null){
                out.writeInt((int)Math.round(fix.lat*1e7));out.writeInt((int)Math.round(fix.lon*1e7));
                out.writeShort(fix.metres);out.writeInt((int)fix.seconds);
            }
            if(!callback.isEmpty()){
                String digits=callback.substring(1)+"FFFFFFFFFFFFFFFF";
                for(int i=0;i<16;i+=2)out.writeByte(Integer.parseInt(digits.substring(i,i+2),16));
            }
            return buf.toByteArray();
        }
    }
    /** Decode only after authenticated MLS validation and application type dispatch. */
    public static Alert decode(byte[] bytes)throws IOException{
        require(bytes.length>=16 && bytes.length<=38);
        DataInputStream in=new DataInputStream(new ByteArrayInputStream(bytes));
        require(in.readUnsignedByte()==1);
        int b=in.readUnsignedByte(),n=in.readUnsignedByte(),flags=in.readUnsignedByte();
        require(b<64 && (b&7)<Kind.values().length);
        long id=in.readLong(),time=Integer.toUnsignedLong(in.readInt());
        Fix f=(b&16)==0?null:new Fix(in.readInt()/1e7,in.readInt()/1e7,in.readUnsignedShort(),Integer.toUnsignedLong(in.readInt()));
        String cb="";
        if((b&32)!=0){
            StringBuilder digits=new StringBuilder("+");
            boolean end=false;
            for(int i=0;i<8;i++){
                int pair=in.readUnsignedByte();
                for(int v:new int[]{pair>>4,pair&15}){
                    if(v==15)end=true;
                    else {require(!end && v<10);digits.append(v);}
                }
            }
            require(end && digits.length()>1);cb=digits.toString();
        }
        require(in.available()==0);
        return new Alert(Kind.values()[b&7],n,flags,(b&8)!=0,id,time,f,cb);
    }
    public enum Fit { UNKNOWN, OVER_CAP, WAIT, FITS }
    /** Use actual serialised lengths in the controller. This never grants consent. */
    public static Fit fit(int sealedWithAad,int extra,int capacity){
        if(sealedWithAad<=0 || extra<0 || capacity<=0)return Fit.UNKNOWN;
        if(sealedWithAad>4096)return Fit.OVER_CAP;
        return (long)sealedWithAad+extra<=capacity?Fit.FITS:Fit.WAIT;
    }
}
