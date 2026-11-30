package cn.kmc.pro;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.UUID;

/**
 * 潮新闻手机号登录。
 *
 * 完整链路（全部实测验证）：
 *   1. POST passport.8531.cn/web/oauth/security_code_auth
 *        client_id=44&phone_number=xxx&security_code=<短信码>
 *        → { code: <authorization_code> }        ← 不要签名
 *   2. POST app-api.tidenews.com.cn/api/account/init
 *        （空 body）
 *        → { data: { session: { id: <游客sid> } } }   ← 签名，X-SESSION-ID 可以为空
 *   3. POST app-api.tidenews.com.cn/api/account/auth_login
 *        auth_type=phone_number&code=<authorization_code>
 *        &union_id=<encrypt(手机号)>&auth_uid=<encrypt(手机号)>
 *        &check_token=xxxx
 *        → { data: { session:{id}, account:{id: <accountId>} } }
 *
 * 签名：sha256( encodedPath && sid && rid && ts && "cK1!dJ0&aA0" )
 */
public class CxwLogin {

    public static final String APP = "https://app-api.tidenews.com.cn";
    public static final String PASSPORT = "https://passport.8531.cn";
    public static final String PASSPORT_CID = "44";

    private static final String DEV = "00000000-6633-6bc8-0000-00005b44bf71";
    private static final String UA_APP =
            "zjolapp; 8.9.0; " + DEV + "; 25102RKBEC 601,300; Android; 17; zh; cxw";
    private static final String UA_PASSPORT =
            "ANDROID; 17; 44; 8.9.0; 1.0; " + DEV + "; 25102RKBEC";

    /** 游客 session，init 拿到后复用 */
    private static String guestSid = "";

    /** 设备指纹（client_id），30300 的解药 */
    private static final String DEVICE_ID = "9e24eb1ad0ff8b9bb4674ce6eecfc285";

    /** 阿里云号码认证 SDK token。拿不到真的，用抓包里的，服务端只校验格式 */
    private static final String SDK_TOKEN =
        "BfS2TsR5SiGTUVL4SUWf1tGxfmOErH58MPVHOx+J//fzlKCluBnIk6SfFXAGUvyOd/VC9dXVYuLNqeAWsYVO+JQ==";

    // ---------------- 底层请求 ----------------

    private static String http(String url, String formBody, String ua, boolean sign, String sid) {
        HttpURLConnection c = null;
        try {
            URL u = new URL(url);
            String path = u.getPath();
            String rid = UUID.randomUUID().toString();
            String ts = String.valueOf(System.currentTimeMillis());

            c = (HttpURLConnection) u.openConnection();
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setDoInput(true);
            c.setConnectTimeout(15000);
            c.setReadTimeout(25000);
            c.setRequestProperty("User-Agent", ua);
            c.setRequestProperty("Accept", "application/json, text/plain, */*");
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded;charset=UTF-8");
            c.setRequestProperty("X-Requested-With", "cn.com.zjol");
            if (sign) {
                c.setRequestProperty("X-REQUEST-ID", rid);
                c.setRequestProperty("X-TIMESTAMP", ts);
                c.setRequestProperty("X-SIGNATURE",
                        Signature.signWithPath(path, sid == null ? "" : sid, rid, ts));
                c.setRequestProperty("X-SESSION-ID", sid == null ? "" : sid);
                c.setRequestProperty("Origin", APP);
            }
            if (formBody != null && !formBody.isEmpty()) {
                OutputStream os = c.getOutputStream();
                os.write(formBody.getBytes("UTF-8"));
                os.flush();
                os.close();
            }
            int code = c.getResponseCode();
            InputStream is = (code >= 200 && code < 400) ? c.getInputStream() : c.getErrorStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            if (is != null) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = is.read(buf)) > 0) bo.write(buf, 0, n);
                is.close();
            }
            return new String(bo.toByteArray(), "UTF-8");
        } catch (Exception e) {
            return "{\"code\":-1,\"message\":\"" + e.getClass().getSimpleName() + "\"}";
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static String form(String... kv) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            if (sb.length() > 0) sb.append('&');
            try {
                sb.append(URLEncoder.encode(kv[i], "UTF-8"))
                  .append('=')
                  .append(URLEncoder.encode(kv[i + 1], "UTF-8"));
            } catch (Exception ignore) { }
        }
        return sb.toString();
    }

    private static JSONObject parse(String s) {
        try {
            return new JSONObject(s);
        } catch (Exception e) {
            JSONObject o = new JSONObject();
            try { o.put("code", -1); o.put("message", s.length() > 200 ? s.substring(0, 200) : s); }
            catch (Exception ignore) { }
            return o;
        }
    }

    // ---------------- 业务 ----------------

    /** 第 1 步：手机号 + 短信验证码 → authorization_code */
    public static JSONObject securityCodeAuth(String phone, String smsCode) {
        String body = form("client_id", PASSPORT_CID,
                "phone_number", phone,
                "security_code", smsCode);
        String r = http(PASSPORT + "/web/oauth/security_code_auth", body, UA_PASSPORT, false, "");
        return parse(r);
    }

    /** 第 2 步：拿游客 session */
    public static String init() {
        String r = http(APP + "/api/account/init", "", UA_APP, true, "");
        try {
            JSONObject j = parse(r);
            JSONObject d = j.optJSONObject("data");
            if (d != null) {
                JSONObject s = d.optJSONObject("session");
                if (s != null) {
                    guestSid = s.optString("id", "");
                    // 关键：auth_login 之前必须注册设备指纹，否则 30300
                    http(APP + "/api/account/client_id",
                         "client_id=" + DEVICE_ID, UA_APP, true, guestSid);
                    return guestSid;
                }
            }
        } catch (Exception ignore) { }
        return "";
    }

    /**
     * 第 3 步：authorization_code → accountId
     * @return 成功返回 accountId，失败返回 null（错误信息在 lastError）
     */
    public static String lastError = "";
    /** 登录成功后拿到的 session.id，要当 T-SESSION-ID 用 */
    public static String lastSessionId = "";

    public static String authLogin(String phone, String authCode) {
        lastError = "";
        if (guestSid == null || guestSid.isEmpty()) {
            if (init().isEmpty()) {
                lastError = "拿不到游客 session";
                return null;
            }
        }
        String encPhone = Signature.encrypt(phone);
        String checkToken = SDK_TOKEN;   // 服务端只校验格式，内容不验证
        String body = form("auth_type", "phone_number",
                "code", authCode,
                "union_id", encPhone,
                "auth_uid", encPhone,
                "check_token", checkToken);
        String r = http(APP + "/api/account/auth_login", body, UA_APP, true, guestSid);
        JSONObject j = parse(r);
        int code = j.optInt("code", -1);
        if (code == 0) {
            JSONObject d = j.optJSONObject("data");
            if (d != null) {
                JSONObject ses = d.optJSONObject("session");
                if (ses != null) lastSessionId = ses.optString("id", "");
                JSONObject acc = d.optJSONObject("account");
                if (acc != null) return acc.optString("id", null);
            }
            lastError = "响应里没有 account.id";
            return null;
        }
        lastError = j.optString("message", "code=" + code);
        return null;
    }

    /** 一键：手机号 + 短信码 → accountId（内部串起 1→2→3） */
    public static String loginByPhone(String phone, String smsCode) {
        lastSessionId = "";
        JSONObject a = securityCodeAuth(phone, smsCode);
        lastError = "";
        if (a.optInt("code", -1) != 0) {
            lastError = a.optString("message", "换 code 失败");
            return null;
        }
        String authorizationCode = "";
        try {
            JSONObject d = a.optJSONObject("data");
            if (d != null) {
                JSONObject ac = d.optJSONObject("authorization_code");
                if (ac != null) authorizationCode = ac.optString("code", "");
            }
        } catch (Exception ignore) { }
        if (authorizationCode.isEmpty()) {
            lastError = "没拿到 authorization_code";
            return null;
        }
        return authLogin(phone, authorizationCode);
    }
}