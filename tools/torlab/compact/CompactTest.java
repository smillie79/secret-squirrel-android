package au.com.whiterabbit.secretsquirrels.mlsdev.offline;

import java.io.*;
import java.util.*;
import static au.com.whiterabbit.secretsquirrels.mlsdev.offline.CompactTrial.*;
import static au.com.whiterabbit.secretsquirrels.mlsdev.offline.CompactTrial.Verdict.*;
import au.com.whiterabbit.secretsquirrels.mlsdev.offline.OfflineConnectivity.Packet;

public class CompactTest {
    static int checks;
    static void check(boolean ok) {
        if (!ok) throw new AssertionError("check " + (checks+1));
        checks++;
    }
    static Packet packet(int n) {
        byte[] data = new byte[n];
        new Random(n).nextBytes(data);
        return new Packet(new UUID(0,1),new UUID(0,2),500,data);
    }
    public static void main(String[] args) throws Exception {
        check(HEADER == 41 && CAP == OfflineConnectivity.MAX_BYTES);
        Packet p=packet(190);
        check(assess(null,1,233)==INVALID);
        check(assess(p,-1,233)==INVALID);
        check(assess(p,500,233)==EXPIRED);
        check(assess(p,1,0)==UNKNOWN_LIMIT);
        check(assess(p,1,-1)==UNKNOWN_LIMIT);
        check(assess(p,1,230)==TOO_LARGE);
        check(assess(p,1,231)==FITS_MODEL);
        check(assess(packet(192),1,233)==FITS_MODEL);
        check(assess(packet(193),1,233)==TOO_LARGE);
        check(assess(new Packet(p.id,p.destination,86402,p.payload()),1,233)==INVALID);
        check(assess(packet(4096),1,4096)==TOO_LARGE);
        check(assess(packet(4096),1,4137)==FITS_MODEL);
        for(int n:new int[]{0,4097}) {
            try {packet(n); throw new AssertionError("bad length accepted");}
            catch(IllegalArgumentException ok){checks++;}
        }
        for(int n=1;n<=4096;n++) {
            Packet a=packet(n);
            byte[] bytes=fixture(a);
            check(bytes.length==41+n);
            check(Arrays.equals(a.payload(),Arrays.copyOfRange(bytes,41,bytes.length)));
            check(assess(a,1,40+n)==TOO_LARGE);
            check(assess(a,1,41+n)==FITS_MODEL);
        }
        System.out.println("plaintext,mls_binary,base64,model_bytes,usable_200,usable_230,usable_233,usable_4096");
        try(BufferedReader in=new BufferedReader(new FileReader(args[0]))) {
            check("plaintext,mls_binary,base64".equals(in.readLine()));
            String line;
            int rows=0;
            while((line=in.readLine())!=null) {
                String[] v=line.split(",");
                check(v.length==3);
                int n=Integer.parseInt(v[1]);
                check(n>0 && n<=1000000 && Integer.parseInt(v[2])==4*((n+2)/3));
                System.out.print(line+","+(HEADER+n));
                for(int limit:new int[]{200,230,233,4096})
                    System.out.print(","+(n>CAP?"OVER_CAP":assess(packet(n),1,limit).name()));
                System.out.println();
                rows++;
            }
            check(rows>0);
        }
        System.err.println("PASS: "+checks+" checks including all 4096 synthetic envelope lengths");
    }
}
