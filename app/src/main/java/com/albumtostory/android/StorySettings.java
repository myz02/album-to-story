package com.albumtostory.android;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

final class StorySettings {
    private static final String ALIAS = "album-story-vault";
    static SharedPreferences get(Context context) {
        return context.getSharedPreferences("story-settings", Context.MODE_PRIVATE);
    }
    static void connect(Context context, String address, String token) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key());
        byte[] encrypted = cipher.doFinal(token.getBytes(StandardCharsets.UTF_8));
        byte[] iv = cipher.getIV();
        if (iv.length != 12) throw new SecurityException("无法保存素材库连接。");
        byte[] value = Arrays.copyOf(iv, iv.length + encrypted.length);
        System.arraycopy(encrypted, 0, value, iv.length, encrypted.length);
        SharedPreferences settings = get(context);
        String oldAddress = settings.getString("address", "");
        SharedPreferences.Editor editor = settings.edit().putString("address", address)
            .putString("connection", Base64.encodeToString(value, Base64.NO_WRAP));
        if (!oldAddress.equals(address)) editor.putBoolean("autoCloud", false).putBoolean("autoVision", false);
        editor.apply();
    }
    static StoryApi api(Context context) {
        SharedPreferences settings = get(context);
        try {
            byte[] value = Base64.decode(settings.getString("connection", ""), Base64.NO_WRAP);
            if (value.length <= 12) return null;
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, Arrays.copyOf(value, 12)));
            byte[] token = cipher.doFinal(Arrays.copyOfRange(value, 12, value.length));
            return new StoryApi(settings.getString("address", ""), new String(token, StandardCharsets.UTF_8));
        } catch (Exception error) { return null; }
    }
    private static synchronized SecretKey key() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        SecretKey existing = (SecretKey) store.getKey(ALIAS, null);
        if (existing != null) return existing;
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(ALIAS,
            KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return generator.generateKey();
    }
}
