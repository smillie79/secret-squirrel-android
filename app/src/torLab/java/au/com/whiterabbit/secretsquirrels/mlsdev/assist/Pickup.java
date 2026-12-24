package au.com.whiterabbit.secretsquirrels.mlsdev.assist;
import java.util.*;
public final class Pickup {
    public enum Step { SAFETY, WHO, POINT, REVIEW, READY, CANCELLED, OFFER_HELP }
    public Step step=Step.SAFETY;
    private final List<String> contacts;
    public String to="";
    public Assist.Fix fix;
    public Pickup(List<String> names){
        contacts=new ArrayList<>(names);
        Set<String> unique=new HashSet<>();
        for(String s:contacts) Assist.require(!s.trim().isEmpty() && unique.add(s.toLowerCase(Locale.ROOT)));
        Assist.require(!contacts.isEmpty());
    }
    public String question(){
        switch(step){
            case SAFETY:return "Is this just a lift, or do you need emergency help? Say lift or emergency.";
            case WHO:return "Who should pick you up? Choose a saved contact.";
            case POINT:return "Check your location. Say use this point or refresh.";
            case REVIEW:return "Send a pickup request to "+to+" with this location? Say send pickup or cancel.";
            default:return step.name();
        }
    }
    public String[] choices(){
        switch(step){
            case SAFETY:return new String[]{"Lift","Emergency"};
            case WHO:return contacts.toArray(new String[0]);
            case POINT:return new String[]{"Use this point","Refresh"};
            case REVIEW:return new String[]{"Send pickup","Change"};
            default:return new String[0];
        }
    }
    public static boolean fresh(Assist.Fix f,long now){return f!=null && f.seconds<=now && now-f.seconds<=120;}
    public boolean answer(String words,Assist.Fix current,long now){
        if(words==null || step.ordinal()>=Step.READY.ordinal())return false;
        String s=words.trim().toLowerCase(Locale.ROOT).replaceAll("[.!?]+$","");
        if(s.equals("cancel")||s.equals("no")){step=Step.CANCELLED;return true;}
        if(s.equals("emergency")){step=Step.OFFER_HELP;return true;}
        switch(step){
            case SAFETY: if(!s.matches("lift|need a lift|i need a lift|pickup|pick me up"))return false;
                step=Step.WHO;return true;
            case WHO: for(String c:contacts)if(c.equalsIgnoreCase(s)){to=c;step=Step.POINT;return true;}return false;
            case POINT: if(!s.equals("use this point")||!fresh(current,now))return false;
                fix=current;step=Step.REVIEW;return true;
            case REVIEW:
                if(s.equals("change")){to="";fix=null;step=Step.WHO;return true;}
                if(!s.equals("send pickup"))return false;
                if(!fresh(fix,now)){fix=null;step=Step.POINT;return false;}
                step=Step.READY;return true;
            default:return false;
        }
    }
    public static String map(Assist.Fix f){
        return String.format(Locale.ROOT,"https://www.google.com/maps/search/?api=1&query=%.7f%%2C%.7f",f.lat,f.lon);
    }
}
