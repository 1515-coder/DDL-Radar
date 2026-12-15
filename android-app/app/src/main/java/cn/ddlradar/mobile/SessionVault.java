package cn.ddlradar.mobile;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Stores authentication snapshots with a non-exportable Android Keystore key. */
public final class SessionVault {
    private static final String KEY_ALIAS = "ddl_radar_mobile_session_v1";
    private static final String PREFS = "encrypted_sessions";
    private final SharedPreferences preferences;

    public SessionVault(Context context) {
        preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private final ThreadLocal<SecretKey> operation = new ThreadLocal<>();
    private String guard;
    private String[] sessions;

    void bind(String owner, String[] names) {
        guard = "lock_v1_" + owner;
        sessions = names.clone();
    }

    boolean locked() { return guard != null && preferences.contains(guard); }

    private boolean protectedEntry(String name) {
        return locked() && name.startsWith("session_");
    }

    Runnable scoped(SecretKey key, Runnable action) {
        return () -> {
            operation.set(key);
            try { action.run(); }
            finally { operation.remove(); }
        };
    }

    private SecretKey required() {
        SecretKey key = operation.get();
        if (key == null) throw new SecurityException();
        return key;
    }

    public synchronized void put(String name, String value) throws Exception {
        if (protectedEntry(name)) value = PasswordBox.seal(required(), name, value);
        String payload = sealDevice(key(), value);
        if (!preferences.edit().putString(name, payload).commit()) throw new IllegalStateException();
    }

    synchronized SecretKey unlock(char[] password) throws Exception {
        String[] parts = deviceRead(guard).split(":",2);
        SecretKey key = PasswordBox.derive(password, parts[0]);
        if (!"valid".equals(PasswordBox.open(key, guard, parts[1]))) throw new SecurityException();
        return key;
    }

    // Rewrap all platform records and the verifier together. Task history remains independently readable.
    synchronized SecretKey rotate(SecretKey previous, char[] password, boolean reset) throws Exception {
        String salt = PasswordBox.salt();
        SecretKey next = password == null ? null : PasswordBox.derive(password,salt);
        SharedPreferences.Editor edit = preferences.edit();
        for (String name : sessions) {
            if (reset) { edit.remove(name); continue; }
            String value = deviceRead(name);
            if (value == null) continue;
            if (locked()) value = PasswordBox.open(previous,name,value);
            if (next != null) value = PasswordBox.seal(next,name,value);
            edit.putString(name,sealDevice(key(),value));
        }
        if (next == null) edit.remove(guard);
        else edit.putString(guard, sealDevice(key(),salt + ":" + PasswordBox.seal(next,guard,"valid")));
        if (!edit.commit()) throw new IllegalStateException();
        return next;
    }

    private static String sealDevice(SecretKey key, String value) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key);
        return Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP) + "." +
                Base64.encodeToString(cipher.doFinal(value.getBytes(StandardCharsets.UTF_8)), Base64.NO_WRAP);
    }

    public boolean contains(String name) {
        return preferences.contains(name);
    }

    public void remove(String name) {
        preferences.edit().remove(name).apply();
    }

    public synchronized String get(String name) throws Exception {
        String value = deviceRead(name);
        return value != null && protectedEntry(name) ? PasswordBox.open(required(),name,value) : value;
    }

    private String deviceRead(String name) throws Exception {
        String payload = preferences.getString(name, null);
        if (payload == null) {
            return null;
        }
        String[] parts = payload.split("\\.", 2);
        if (parts.length != 2) {
            throw new IllegalStateException("认证数据格式异常");
        }
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(
                128, Base64.decode(parts[0], Base64.NO_WRAP)));
        return new String(cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)),
                StandardCharsets.UTF_8);
    }

    public void clear() {
        preferences.edit().clear().apply();
    }

    private static synchronized SecretKey key() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (store.containsAlias(KEY_ALIAS)) {
            return ((KeyStore.SecretKeyEntry) store.getEntry(KEY_ALIAS, null)).getSecretKey();
        }
        KeyGenerator generator = KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build());
        return generator.generateKey();
    }
}
