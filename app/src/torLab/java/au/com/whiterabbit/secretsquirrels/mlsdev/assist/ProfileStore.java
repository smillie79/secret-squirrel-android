package au.com.whiterabbit.secretsquirrels.mlsdev.assist;
import android.content.Context;
import android.util.AtomicFile;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;
import java.security.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.json.JSONObject;

final class ProfileStore {
    private static final String ALIAS="ss.assist.lab.v1";
    private final AtomicFile file;
    ProfileStore(Context c){file=new AtomicFile(new File(c.getNoBackupFilesDir(),"assist-lab.bin"));}
    private SecretKey key(boolean create)throws Exception{
        KeyStore ks=KeyStore.getInstance("AndroidKeyStore");ks.load(null);
        if(ks.containsAlias(ALIAS))return (SecretKey)ks.getKey(ALIAS,null);
        if(!create)throw new IOException();
        KeyGenerator k=KeyGenerator.getInstance("AES","AndroidKeyStore");
        k.init(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return k.generateKey();
    }
    JSONObject read()throws Exception{
        byte[] b;
        try{b=file.readFully();}catch(FileNotFoundException e){return new JSONObject();}
        if(b.length<28 || b.length>16384)throw new IOException();
        Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE,key(false),new GCMParameterSpec(128,Arrays.copyOf(b,12)));
        return new JSONObject(new String(c.doFinal(b,12,b.length-12),StandardCharsets.UTF_8));
    }
    void save(JSONObject p)throws Exception{
        Cipher c=Cipher.getInstance("AES/GCM/NoPadding");c.init(Cipher.ENCRYPT_MODE,key(true));
        byte[] b=c.doFinal(p.toString().getBytes(StandardCharsets.UTF_8));
        if(c.getIV().length!=12||b.length>16372)throw new IOException();
        FileOutputStream s=file.startWrite();
        try{s.write(c.getIV());s.write(b);file.finishWrite(s);}
        catch(IOException e){file.failWrite(s);throw e;}
    }
    void clear()throws Exception{
        file.delete();KeyStore ks=KeyStore.getInstance("AndroidKeyStore");ks.load(null);
        if(ks.containsAlias(ALIAS))ks.deleteEntry(ALIAS);
    }
}
