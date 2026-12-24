package au.com.whiterabbit.secretsquirrels.mlsdev.assist;

import java.text.SimpleDateFormat;
import java.util.*;
import java.nio.charset.StandardCharsets;

/** Deliberately takes no private alert, note, callback, recipient or chat.
 * UTF-8 ASCII content for dry runs only. Transport headers and TTL are external. */
public final class PublicTest {
    private PublicTest(){}
    public static String preview(Assist.Kind kind,Assist.Fix point,long now,int usableBytes){
        Assist.require(kind!=null && kind!=Assist.Kind.PICKUP && usableBytes>0);
        String text=kind==Assist.Kind.MEDICAL?"SOS MED":kind==Assist.Kind.SOS?"SOS":"SOS "+kind.name();
        if(point!=null){
            Assist.require(Pickup.fresh(point,now));
            SimpleDateFormat time=new SimpleDateFormat("yyyyMMdd-HHmm'Z'",Locale.ROOT);
            time.setTimeZone(TimeZone.getTimeZone("UTC"));
            text+=String.format(Locale.ROOT," %.5f,%.5f ",point.lat,point.lon)+time.format(new Date(point.seconds*1000));
        }
        if(text.getBytes(StandardCharsets.US_ASCII).length>usableBytes)throw new IllegalArgumentException("No fit. Do not truncate.");
        return text;
    }
}
