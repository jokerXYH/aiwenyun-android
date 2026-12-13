package top.jokerx.aiwen;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

final class LoginVault {
    private static final String ALIAS = "teacher-login-v1";
    private final SharedPreferences prefs;

    static final class Login {
        final String name, digest;
        final Classroom session;
        Login(String name, String digest, Classroom session) {
            this.name = name;
            this.digest = digest;
            this.session = session;
        }
    }

    LoginVault(Context context) {
        prefs = context.getSharedPreferences("teacher-login",Context.MODE_PRIVATE);
    }

    private SecretKey key(boolean create) throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        SecretKey key = (SecretKey)store.getKey(ALIAS,null);
        if (key != null || !create) return key;
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(ALIAS,
            KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).build());
        return generator.generateKey();
    }

    boolean remembered() { return prefs.contains("encrypted"); }
    boolean automatic() { return remembered() && prefs.getBoolean("automatic",false); }
    void pause() { prefs.edit().putBoolean("automatic",false).apply(); }
    void clear() { prefs.edit().clear().apply(); }

    boolean save(Login login, boolean remember, boolean automatic) {
        if (!remember) {
            clear();
            return true;
        }
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE,key(true));
            byte[] raw = new JSONObject().put("name",login.name).put("digest",login.digest)
                .put("session",automatic ? login.session.snapshot() : null)
                .toString().getBytes(StandardCharsets.UTF_8);
            byte[] encrypted = cipher.doFinal(raw);
            prefs.edit().putString("encrypted",Base64.encodeToString(encrypted,Base64.NO_WRAP))
                .putString("iv",Base64.encodeToString(cipher.getIV(),Base64.NO_WRAP))
                .putBoolean("automatic",automatic).apply();
            return true;
        } catch (Exception e) {
            clear();
            return false;
        }
    }

    Login load() {
        if (!remembered()) return null;
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            byte[] iv = Base64.decode(prefs.getString("iv",""),Base64.NO_WRAP);
            cipher.init(Cipher.DECRYPT_MODE,key(false),new GCMParameterSpec(128,iv));
            byte[] raw = cipher.doFinal(Base64.decode(prefs.getString("encrypted",""),Base64.NO_WRAP));
            JSONObject data = new JSONObject(new String(raw,StandardCharsets.UTF_8));
            return new Login(data.getString("name"),data.getString("digest"),
                automatic() ? Classroom.restore(data.optJSONObject("session")) : null);
        } catch (Exception e) {
            clear();
            return null;
        }
    }
}
