package moe.pentyum.evernight.agent.astro;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

final class Digests {
    private Digests(){}
    static byte[] hash(String s){
        try{return MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));}
        catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    static String opaque(long seed,String id){
        return HexFormat.of().formatHex(hash(seed+"/"+id),0,10);
    }
}
