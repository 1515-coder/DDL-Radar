package cn.ddlradar.mobile;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.*;
import javax.crypto.spec.*;

final class PasswordBox {
    private static final SecureRandom RANDOM = new SecureRandom();

    static String salt() {
        byte[] salt = new byte[16];
        RANDOM.nextBytes(salt);
        return Base64.getEncoder().encodeToString(salt);
    }

    static SecretKey derive(char[] password, String salt) throws Exception {
        PBEKeySpec spec = new PBEKeySpec(password, Base64.getDecoder().decode(salt), 600000, 256);
        try {
            byte[] raw = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
            try { return new SecretKeySpec(raw, "AES"); }
            finally { java.util.Arrays.fill(raw, (byte)0); }
        } finally { spec.clearPassword(); }
    }

    static String seal(SecretKey key, String name, String value) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key);
        cipher.updateAAD(name.getBytes(StandardCharsets.UTF_8));
        return Base64.getEncoder().encodeToString(cipher.getIV()) + "." +
                Base64.getEncoder().encodeToString(cipher.doFinal(value.getBytes(StandardCharsets.UTF_8)));
    }

    static String open(SecretKey key, String name, String value) throws Exception {
        int sep = value.indexOf('.');
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128,
                Base64.getDecoder().decode(value.substring(0,sep))));
        cipher.updateAAD(name.getBytes(StandardCharsets.UTF_8));
        return new String(cipher.doFinal(Base64.getDecoder().decode(value.substring(sep+1))),StandardCharsets.UTF_8);
    }
}
