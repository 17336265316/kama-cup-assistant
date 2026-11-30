package cn.kmc.pro;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;
import java.io.UnsupportedEncodingException;
import java.security.MessageDigest;

/**
 * 本地配置存储：账号、参赛信息、速度偏好。
 * 所有值 AES/ECB/PKCS5 加密后存，密钥由包名+设备指纹派生，换机/换包就解不开。
 */
public class Store {

    private static final String SP = "kmc_store";
    private static SharedPreferences sp;
    private static String KEY;

    // ---------- 默认值 ----------
    public static final String DEFAULT_CORP_ID = "37";
    public static final String DEFAULT_CORP_NAME = "浙江药科职业大学";

    public static void init(Context ctx) {
        if (sp != null) return;
        sp = ctx.getApplicationContext().getSharedPreferences(SP, Context.MODE_PRIVATE);
        KEY = derive(ctx);
    }

    private static String derive(Context ctx) {
        try {
            String raw = "cn.kmc.pro|" + ctx.getPackageName() + "|"
                    + android.provider.Settings.Secure.getString(
                        ctx.getContentResolver(), android.provider.Settings.Secure.ANDROID_ID)
                    + "|kmc#2026";
            byte[] d = MessageDigest.getInstance("SHA-256").digest(raw.getBytes("UTF-8"));
            byte[] k = new byte[16];
            System.arraycopy(d, 0, k, 0, 16);
            return new String(Base64.encode(k, Base64.NO_WRAP));
        } catch (Exception e) {
            return "a21jI2ttYyMyMDI2";
        }
    }

    private static SecretKeySpec key() throws Exception {
        byte[] k = Base64.decode(KEY, Base64.NO_WRAP);
        return new SecretKeySpec(k, "AES");
    }

    private static String enc(String plain) {
        if (plain == null || plain.isEmpty()) return "";
        try {
            Cipher c = Cipher.getInstance("AES/ECB/PKCS5Padding");
            c.init(Cipher.ENCRYPT_MODE, key());
            return Base64.encodeToString(c.doFinal(plain.getBytes("UTF-8")), Base64.NO_WRAP);
        } catch (Exception e) {
            return "";
        }
    }

    private static String dec(String cipher) {
        if (cipher == null || cipher.isEmpty()) return "";
        try {
            Cipher c = Cipher.getInstance("AES/ECB/PKCS5Padding");
            c.init(Cipher.DECRYPT_MODE, key());
            return new String(c.doFinal(Base64.decode(cipher, Base64.NO_WRAP)), "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    public static String get(String k, String def) {
        if (sp == null) return def;
        String v = dec(sp.getString(k, ""));
        return v.isEmpty() ? def : v;
    }

    public static void set(String k, String v) {
        if (sp == null) return;
        sp.edit().putString(k, enc(v == null ? "" : v)).apply();
    }

    public static boolean has(String k) {
        return !get(k, "").isEmpty();
    }

    // ---------- 便捷访问 ----------
    public static String accountId()      { return get("account_id", ""); }
    public static String nickName()       { return get("nick_name", ""); }
    public static String corpId()         { return get("corp_id", DEFAULT_CORP_ID); }
    public static String corpName()       { return get("corp_name", DEFAULT_CORP_NAME); }
    public static String college()        { return get("college", ""); }
    public static String trueName()       { return get("true_name", ""); }
    public static String studentId()      { return get("student_id", ""); }
    public static int minutes()           { return Integer.parseInt(get("minutes", "12")); }

    public static void setAccountId(String v) { set("account_id", v); }
    public static void setNickName(String v)  { set("nick_name", v); }
    public static void setCorpId(String v)    { set("corp_id", v); }
    public static void setCorpName(String v)  { set("corp_name", v); }
    public static void setCollege(String v)   { set("college", v); }
    public static void setTrueName(String v)  { set("true_name", v); }
    public static void setStudentId(String v) { set("student_id", v); }
    public static void setMinutes(int v)      { set("minutes", String.valueOf(v)); }

    /** 参赛信息是否齐全 */
    public static boolean profileReady() {
        return !college().isEmpty() && !trueName().isEmpty() && !studentId().isEmpty();
    }

    public static void clearAll() {
        if (sp != null) sp.edit().clear().apply();
    }
}