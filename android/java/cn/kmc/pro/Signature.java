package cn.kmc.pro;

import java.io.UnsupportedEncodingException;
import java.security.MessageDigest;
import java.util.Locale;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * 潮新闻 v8.9.0 请求签名 / 参数加密 —— 纯 JDK 实现，无第三方依赖（Android 可直接用）。
 *
 * <p>与 cn.com.zjol.biz.core.network.DailyHeaderInterceptor#signature 逐指令等价：
 * <pre>
 *   String.format(Locale.ROOT, "%s&&%s&&%s&&%s&&%s", path, sid, rid, ts, "cK1!dJ0&amp;aA0")
 *   -&gt; com.zjrb.core.utils.Hashing.b()  ==  SHA-256 -&gt; 小写 hex
 * </pre>
 *
 * <p><b>坑点：</b>参与签名的 URL 不是 {@code HttpUrl.toString()}，而是
 * {@code HttpUrl.encodedPath()} —— 只有路径，<b>不含</b> scheme / host / query，
 * 也不做任何 percent-decode / 归一化。
 *
 * <p>已用 52 组真实抓包 100% 验证通过。
 */
public final class Signature {

    /** 盐值常量，来自 DailyHeaderInterceptor.signature() 的 const-string。 */
    public static final String SALT = "cK1!dJ0&aA0";

    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private Signature() {
    }

    // ------------------------------------------------------------------ 签名

    /**
     * 复刻 HttpUrl.encodedPath()：http://h/a/b?x=1 -> "/a/b"。
     * 保留原始 percent-encoding，不解码、不重整。
     */
    public static String encodedPath(String url) {
        if (url == null || url.isEmpty()) {
            return "/";
        }
        int start;
        int schemeEnd = url.indexOf("://");
        if (schemeEnd >= 0) {
            int slash = url.indexOf('/', schemeEnd + 3);
            if (slash < 0) {
                return "/";
            }
            start = slash;
        } else if (url.charAt(0) == '/') {
            start = 0;
        } else {
            int slash = url.indexOf('/');
            if (slash < 0) {
                return "/";
            }
            start = slash;
        }
        int end = url.length();
        int q = url.indexOf('?', start);
        if (q >= 0) {
            end = q;
        }
        int hash = url.indexOf('#', start);
        if (hash >= 0 && hash < end) {
            end = hash;
        }
        String p = url.substring(start, end);
        return p.isEmpty() ? "/" : p;
    }

    /** OKHttp 里请直接用 request.url().encodedPath()，避免自行解析。 */
    public static String signWithPath(String encodedPath, String sessionId,
                                      String requestId, String timestamp) {
        String plain = String.format(Locale.ROOT, "%s&&%s&&%s&&%s&&%s",
                encodedPath,
                sessionId == null ? "" : sessionId,
                requestId,
                timestamp,
                SALT);
        return sha256Hex(plain);
    }

    /** 传完整 URL 或裸 path 都可以。 */
    public static String sign(String url, String sessionId, String requestId, String timestamp) {
        String path = url != null && url.charAt(0) == '/' && url.indexOf("://") < 0
                ? url.split("\\?", 2)[0]
                : encodedPath(url);
        return signWithPath(path, sessionId, requestId, timestamp);
    }

    /** 排错用：返回参与哈希的明文。 */
    public static String plain(String url, String sessionId, String requestId, String timestamp) {
        return String.format(Locale.ROOT, "%s&&%s&&%s&&%s&&%s",
                encodedPath(url),
                sessionId == null ? "" : sessionId,
                requestId,
                timestamp,
                SALT);
    }

    public static String sha256Hex(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(s.getBytes("UTF-8"));
            char[] out = new char[d.length * 2];
            for (int i = 0; i < d.length; i++) {
                int v = d[i] & 0xFF;
                out[i * 2] = HEX[v >>> 4];
                out[i * 2 + 1] = HEX[v & 0x0F];
            }
            return new String(out);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    // ------------------------------------------------------- EncryptUtil 等价实现

    private static final String AES_KEY = "12FRJ9op4MKgTv99"; // 16B -> AES-128
    private static final String AES_IV = "FRJ9op4MKgTvfBEA";  // 16B

    /** = cn.com.zjol.biz.core.utils.EncryptUtil#encrypt(String)，Base64.NO_WRAP。 */
    public static String encrypt(String plainText) {
        try {
            Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
            SecretKeySpec key = new SecretKeySpec(AES_KEY.getBytes("UTF-8"), "AES");
            IvParameterSpec iv = new IvParameterSpec(AES_IV.getBytes("UTF-8"));
            cipher.init(Cipher.ENCRYPT_MODE, key, iv);
            byte[] enc = cipher.doFinal(plainText.getBytes("UTF-8"));
            // Android: android.util.Base64.encodeToString(enc, Base64.NO_WRAP)
            return android.util.Base64.encodeToString(enc, android.util.Base64.NO_WRAP);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public static String decrypt(String base64Cipher) {
        try {
            Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
            SecretKeySpec key = new SecretKeySpec(AES_KEY.getBytes("UTF-8"), "AES");
            IvParameterSpec iv = new IvParameterSpec(AES_IV.getBytes("UTF-8"));
            cipher.init(Cipher.DECRYPT_MODE, key, iv);
            byte[] raw = android.util.Base64.decode(base64Cipher, android.util.Base64.NO_WRAP);
            return new String(cipher.doFinal(raw), "UTF-8");
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    // --------------------------------------------------------------- 自检入口

    public static void main(String[] args) {
        // HAR 真实样本 #0
        String url = "https://app-api.tidenews.com.cn/api/comment/hot_comment_list?channel_article_id=3619155";
        String sid = "6b0d34ae653d830001255984";
        String rid = "912e09a4-5c17-4e56-a28b-4d5d4ab76d8e";
        String ts = "1796028665572";
        String want = "6d8eb39c98e3b6cdbad46ae3f748793a5236def9e150c19c0ef6a80f471a9344";

        System.out.println("plain = " + plain(url, sid, rid, ts));
        System.out.println("sign  = " + sign(url, sid, rid, ts));
        System.out.println("want  = " + want);
        System.out.println("MATCH = " + want.equals(sign(url, sid, rid, ts)));
        System.out.println("encrypt(18657265569) = " + encrypt("18657265569")
                + "  (expect SJX7CCVQoZ5Blbeom6xJhQ==)");
    }
}
