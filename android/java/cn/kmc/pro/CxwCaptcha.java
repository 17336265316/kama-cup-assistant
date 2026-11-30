package cn.kmc.pro;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Base64;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;

import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;

/**
 * 自动过滑块 + 发短信验证码。
 *
 * 反编译 com.zjrb.passport.captcha 得到的完整算法：
 *   pointJson = Base64( AES-ECB-PKCS7( "{\"x\":X.0,\"y\":5.0}", secretKey ) )
 *   captcha_verification = Base64( AES-ECB-PKCS7( token + "---" + 明文JSON, secretKey ) )
 *
 * 注意三个坑：
 *   1. x/y 必须是 double，Gson 序列化带 .0
 *   2. 拼 captcha_verification 用三个减号分隔
 *   3. 拼的是明文 JSON，不是加密后的 pointJson
 */
public class CxwCaptcha {

    private static final String PASSPORT = "https://passport.8531.cn";
    private static final String UA =
            "ANDROID; 17; 44; 8.9.0; 1.0; 00000000-6633-6bc8-0000-00005b44bf71; 25102RKBEC";
    public static final String CLIENT_ID = "44";

    public static class Result {
        public boolean ok;
        public String message = "";
        public int x = 0;
    }

    /** 一张待解的验证码 */
    public static class Challenge {
        public android.graphics.Bitmap bg;
        public android.graphics.Bitmap jig;
        public String secret = "";
        public String token = "";
        public String error = "";
        public boolean ok() { return bg != null && jig != null && !secret.isEmpty(); }
    }

    /** 只拉图，不自动解 */
    public static Challenge load() {
        Challenge c = new Challenge();
        try {
            String g = post(PASSPORT + "/web/security/" + CLIENT_ID + "/captcha/get",
                    "{\"captchaType\":\"blockPuzzle\"}", true);
            JSONObject j = new JSONObject(g);
            JSONObject rd = j.optJSONObject("repData");
            if (rd == null) { c.error = "拿不到图"; return c; }
            c.bg = decode(rd.optString("originalImageBase64", ""));
            c.jig = decode(rd.optString("jigsawImageBase64", ""));
            c.secret = rd.optString("secretKey", "");
            c.token = rd.optString("token", "");
            if (!c.ok()) c.error = "数据不全";
        } catch (Exception e) {
            c.error = e.getClass().getSimpleName();
        }
        return c;
    }

    /** 用用户拖拽的 x 提交，成功返回 captcha_verification */
    public static Result submit(Challenge ch, int x) {
        Result res = new Result();
        res.x = x;
        try {
            String plainJson = "{\"x\":" + x + ".0,\"y\":5.0}";
            String pj = aesEcbB64(plainJson, ch.secret);
            String chk = post(PASSPORT + "/web/security/" + CLIENT_ID + "/captcha/check",
                    "{\"pointJson\":\"" + pj + "\",\"captchaType\":\"blockPuzzle\",\"token\":\""
                            + ch.token + "\"}", true);
            JSONObject cj = new JSONObject(chk);
            JSONObject crd = cj.optJSONObject("repData");
            if (crd != null && crd.optBoolean("result")) {
                res.ok = true;
                res.message = aesEcbB64(ch.token + "---" + plainJson, ch.secret);
                return res;
            }
            res.message = "位置不对（x=" + x + "）" + cj.optString("repMsg", "");
            return res;
        } catch (Exception e) {
            res.message = e.getClass().getSimpleName();
            return res;
        }
    }

    /** 拉图 → 找缺口 → check → 返回 captcha_verification */
    public static Result solve() {
        Result res = new Result();
        try {
            String g = post(PASSPORT + "/web/security/" + CLIENT_ID + "/captcha/get",
                    "{\"captchaType\":\"blockPuzzle\"}", true);
            JSONObject j = new JSONObject(g);
            JSONObject rd = j.optJSONObject("repData");
            if (rd == null) {
                res.message = "拿不到验证码图";
                return res;
            }
            String bgB64 = rd.optString("originalImageBase64", "");
            String jgB64 = rd.optString("jigsawImageBase64", "");
            final String secret = rd.optString("secretKey", "");
            final String token = rd.optString("token", "");
            if (bgB64.isEmpty() || jgB64.isEmpty() || secret.isEmpty()) {
                res.message = "验证码数据不全";
                return res;
            }

            Bitmap bg = decode(bgB64);
            Bitmap jg = decode(jgB64);
            if (bg == null || jg == null) {
                res.message = "图片解码失败";
                return res;
            }

            int gapX = findGap(bg, jg);
            res.x = gapX;

            // 试几个偏移，服务端对位置有容差
            int[] offsets = {0, -2, 2, -4, 4, -6, 6, -8, 8};
            for (int off : offsets) {
                int x = Math.max(0, gapX + off);
                String plainJson = "{\"x\":" + x + ".0,\"y\":5.0}";
                String pj = aesEcbB64(plainJson, secret);
                String chk = post(PASSPORT + "/web/security/" + CLIENT_ID + "/captcha/check",
                        "{\"pointJson\":\"" + pj + "\",\"captchaType\":\"blockPuzzle\",\"token\":\""
                                + token + "\"}", true);
                JSONObject cj = new JSONObject(chk);
                JSONObject crd = cj.optJSONObject("repData");
                if (crd != null && crd.optBoolean("result")) {
                    // ★ 用明文 JSON，不是加密值
                    String cvPlain = token + "---" + plainJson;
                    res.ok = true;
                    res.message = aesEcbB64(cvPlain, secret);
                    res.x = x;
                    return res;
                }
                String rep = cj.optString("repCode", "");
                if ("6110".equals(rep)) break;   // token 失效
                Thread.sleep(300);
            }
            res.message = "滑块没对上（缺口 x=" + gapX + "）";
            return res;
        } catch (Exception e) {
            res.message = e.getClass().getSimpleName() + " " + e.getMessage();
            return res;
        }
    }

    /** 发短信 */
    public static JSONObject sendCode(String phone, String captchaVerification) {
        try {
            String body = "captcha_verification=" + URLEncoder.encode(captchaVerification, "UTF-8")
                    + "&client_id=" + CLIENT_ID
                    + "&phone_number=" + URLEncoder.encode(phone, "UTF-8");
            String r = postRaw(PASSPORT + "/web/security/send_security_code_newcaptcha", body);
            return new JSONObject(r);
        } catch (Exception e) {
            JSONObject o = new JSONObject();
            try { o.put("code", -1); o.put("message", e.getClass().getSimpleName()); } catch (Exception ignore) { }
            return o;
        }
    }

    // ---------------- 图像处理 ----------------

    private static Bitmap decode(String b64) {
        try {
            byte[] raw = Base64.decode(b64, Base64.DEFAULT);
            return BitmapFactory.decodeByteArray(raw, 0, raw.length);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 归一化互相关找缺口。
     * 背景 310×155，滑块 47×155，逐列扫描。
     */
    private static int findGap(Bitmap bg, Bitmap jig) {
        int bw = bg.getWidth(), bh = bg.getHeight();
        int jw = jig.getWidth(), jh = jig.getHeight();
        if (jw >= bw) return 0;

        // 转灰度数组
        int[] bgG = new int[bw * bh];
        bg.getPixels(bgG, 0, bw, 0, 0, bw, bh);
        int[] jgG = new int[jw * jh];
        jig.getPixels(jgG, 0, jw, 0, 0, jw, jh);

        // 取滑块中间区域（避开透明边缘）
        int y0 = jh / 6, y1 = jh - jh / 6;
        int x0 = 6, x1 = jw - 6;
        int n = 0;
        double sumJ = 0, sumJ2 = 0;
        int[] jgV = new int[(x1 - x0) * (y1 - y0)];
        int k = 0;
        for (int y = y0; y < y1; y++) {
            for (int x = x0; x < x1; x++) {
                int c = jgG[y * jw + x];
                int g = ((c >> 16 & 0xff) * 77 + (c >> 8 & 0xff) * 151 + (c & 0xff) * 28) >> 8;
                jgV[k++] = g;
                sumJ += g;
                sumJ2 += (double) g * g;
                n++;
            }
        }
        if (n < 50) return 0;

        double meanJ = sumJ / n;
        double varJ = sumJ2 - sumJ * meanJ;

        int bestX = 0;
        double bestScore = -2;

        for (int ox = 0; ox <= bw - jw; ox++) {
            double sumB = 0, sumB2 = 0, sumBJ = 0;
            k = 0;
            for (int y = y0; y < y1; y++) {
                for (int x = x0; x < x1; x++) {
                    int c = bgG[(y) * bw + (ox + x)];
                    int g = ((c >> 16 & 0xff) * 77 + (c >> 8 & 0xff) * 151 + (c & 0xff) * 28) >> 8;
                    sumB += g;
                    sumB2 += (double) g * g;
                    sumBJ += (double) g * jgV[k++];
                }
            }
            double meanB = sumB / n;
            double varB = sumB2 - sumB * meanB;
            double cov = sumBJ - sumB * meanJ;
            double denom = Math.sqrt(Math.max(1e-9, varB) * Math.max(1e-9, varJ));
            double ncc = cov / denom;
            if (ncc > bestScore) {
                bestScore = ncc;
                bestX = ox;
            }
        }
        return bestX;
    }

    // ---------------- 网络 ----------------

    private static byte[] postBytes(String url, String body, boolean json, String ua) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setConnectTimeout(15000);
        c.setReadTimeout(25000);
        c.setRequestProperty("User-Agent", ua);
        c.setRequestProperty("Accept", "application/json, text/plain, */*");
        c.setRequestProperty("Content-Type", json
                ? "application/json; charset=utf-8"
                : "application/x-www-form-urlencoded;charset=UTF-8");
        OutputStream os = c.getOutputStream();
        os.write(body.getBytes("UTF-8"));
        os.flush();
        os.close();
        int code = c.getResponseCode();
        InputStream is = (code >= 200 && code < 400) ? c.getInputStream() : c.getErrorStream();
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        if (is != null) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0) bo.write(buf, 0, n);
            is.close();
        }
        c.disconnect();
        return bo.toByteArray();
    }

    private static String post(String url, String body, boolean json) throws Exception {
        return new String(postBytes(url, body, json, UA), "UTF-8");
    }

    private static String postRaw(String url, String body) throws Exception {
        return new String(postBytes(url, body, false, UA), "UTF-8");
    }

    // ---------------- AES ----------------

    private static String aesEcbB64(String plain, String key) throws Exception {
        SecretKeySpec ks = new SecretKeySpec(key.getBytes("UTF-8"), "AES");
        Cipher c = Cipher.getInstance("AES/ECB/PKCS5Padding");
        c.init(Cipher.ENCRYPT_MODE, ks);
        return Base64.encodeToString(c.doFinal(plain.getBytes("UTF-8")), Base64.NO_WRAP);
    }
}