package cn.kmc.pro;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.security.MessageDigest;
import java.util.UUID;

/**
 * theory.tidenews.com.cn 客户端。
 * 签名：X-SIGNATURE = sha256( X-REQUEST-ID && X-TIMESTAMP && SALT )
 */
public class Net {

    public static final String BASE = "https://theory.tidenews.com.cn/api";
    private static final String SALT = "YH?362&4>9k";
    private static final String UA =
            "Mozilla/5.0 (Linux; Android 14; wv) AppleWebKit/537.36 (KHTML, like Gecko) "
          + "Version/4.0 Chrome/120.0 Mobile Safari/537.36; zjolapp; 8.9.0";
    private static final String REFERER =
            "https://theory.tidenews.com.cn/karl-marx-cup-preliminary/"
          + "?tm_future=3&nav_crystal=0&ref_aid=3619792";

    private static String xsid = "";
    private static String tsid = "";

    public static void setSession(String s) { xsid = s == null ? "" : s; }
    public static String session() { return xsid; }
    public static void setTSession(String s) { tsid = s == null ? "" : s; }
    public static String tsession() { return tsid; }

    private static String sha256(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(s.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    /** 统一请求入口 */
    public static JSONObject call(String path, String method, String jsonBody) {
        HttpURLConnection c = null;
        try {
            String rid = UUID.randomUUID().toString();
            String ts = String.valueOf(System.currentTimeMillis());
            URL u = new URL(BASE + path);
            c = (HttpURLConnection) u.openConnection();
            c.setRequestMethod(method);
            c.setConnectTimeout(15000);
            c.setReadTimeout(25000);
            c.setDoInput(true);
            c.setRequestProperty("User-Agent", UA);
            c.setRequestProperty("Accept", "application/json, text/plain, */*");
            c.setRequestProperty("X-Requested-With", "cn.com.zjol");
            c.setRequestProperty("X-REQUEST-ID", rid);
            c.setRequestProperty("X-TIMESTAMP", ts);
            c.setRequestProperty("X-SIGNATURE", sha256(rid + "&&" + ts + "&&" + SALT));
            c.setRequestProperty("X-SESSION-ID", xsid);
            if (!tsid.isEmpty()) c.setRequestProperty("T-SESSION-ID", tsid);
            c.setRequestProperty("Origin", "https://theory.tidenews.com.cn");
            c.setRequestProperty("Referer", REFERER);

            if (jsonBody != null) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                OutputStream os = c.getOutputStream();
                os.write(jsonBody.getBytes("UTF-8"));
                os.flush();
                os.close();
            }

            int code = c.getResponseCode();
            InputStream is = (code >= 200 && code < 400) ? c.getInputStream() : c.getErrorStream();
            String txt = read(is);
            try {
                return new JSONObject(txt);
            } catch (Exception e) {
                JSONObject o = new JSONObject();
                o.put("code", -1);
                o.put("message", txt.length() > 200 ? txt.substring(0, 200) : txt);
                return o;
            }
        } catch (Exception e) {
            JSONObject o = new JSONObject();
            try {
                o.put("code", -1);
                o.put("message", e.getClass().getSimpleName() + " " + e.getMessage());
            } catch (Exception ignore) { }
            return o;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static String read(InputStream is) {
        if (is == null) return "";
        try {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0) bo.write(buf, 0, n);
            is.close();
            return new String(bo.toByteArray(), "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s == null ? "" : s, "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    // ---------------- 业务接口 ----------------

    /** 用潮新闻 accountId 换 theory 会话，返回 data 或 null */
    public static JSONObject login(String accountId) {
        return login(accountId, "");
    }

    public static JSONObject login(String accountId, String tsessionId) {
        setTSession(tsessionId);
        JSONObject body = new JSONObject();
        try {
            body.put("id", accountId);
            JSONObject r = call("/account/loginZjxw", "POST", body.toString());
            if (r.optInt("code") == 0) {
                JSONObject d = r.optJSONObject("data");
                if (d != null) {
                    xsid = d.optString("id", "");
                    return d;
                }
            }
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    public static JSONObject corpList() {
        return call("/corp/list", "GET", null);
    }

    /** 提交参赛信息 */
    public static JSONObject fillInfo(String corpId, String corpName,
                                      String college, String trueName, String studentId) {
        try {
            JSONObject b = new JSONObject();
            b.put("corp_id", corpId);
            b.put("crop_name", corpName);
            b.put("college", college);
            b.put("true_name", trueName);
            b.put("student_id", studentId);
            return call("/account/corp/chose", "POST", b.toString());
        } catch (Exception e) {
            return null;
        }
    }

    public static JSONObject begin() {
        return call("/question/begin", "POST", null);
    }

    public static JSONObject submit(Object questionId, String result) {
        return call("/question/result?questionId=" + enc(String.valueOf(questionId))
                + "&result=" + enc(result), "GET", null);
    }

    public static JSONObject next(int type) {
        return call("/question/next?type=" + type, "GET", null);
    }

    public static JSONObject end(int type) {
        return call("/question/end?type=" + type, "POST", null);
    }
}