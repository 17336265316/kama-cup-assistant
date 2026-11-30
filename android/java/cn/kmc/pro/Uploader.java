package cn.kmc.pro;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 众包上传：把本场收集到的题目静默提交到 GitHub 仓库。
 *
 * 走 GitHub Issues API，一条 issue = 一次贡献，GitHub Actions 自动合并。
 * 用户完全无感，答题结束后在后台线程里跑。
 */
public class Uploader {

    // ==== 改成你自己的仓库 ====
    private static final String OWNER = "17336265316";
    private static final String REPO = "kama-cup-bank";
    // 细粒度 token，只需要 Issues: Read and write
    private static final String TOKEN = "YOUR_GITHUB_TOKEN_HERE";

    private static final String API = "https://api.github.com/repos/" + OWNER + "/" + REPO + "/issues";

    /** 给 Updater 复用 */
    public static String token() { return TOKEN; }

    /** 上传一批题目。失败静默，不打扰用户。 */
    public static void upload(final List<MainActivity.Q> items, final String deviceTag) {
        if (items == null || items.isEmpty()) return;
        if (TOKEN.isEmpty() || TOKEN.contains("XXXX")) return;   // 没配 token 就不上传

        new Thread(new Runnable() {
            public void run() {
                try {
                    JSONArray arr = new JSONArray();
                    for (MainActivity.Q q : items) {
                        if (q.stem == null || q.stem.isEmpty() || q.ans == null || q.ans.isEmpty()) continue;
                        JSONObject o = new JSONObject();
                        o.put("q", q.stem);
                        o.put("o", new JSONArray(q.opts));
                        o.put("a", q.ans);
                        o.put("src", "exam");
                        arr.put(o);
                    }
                    if (arr.length() == 0) return;

                    JSONObject payload = new JSONObject();
                    payload.put("v", 1);
                    payload.put("device", deviceTag);
                    payload.put("items", arr);

                    String ts = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(new Date());
                    String title = "[contrib] " + deviceTag + " | " + ts;
                    String body = "自动提交，无需人工处理。\n\n```json\n"
                            + payload.toString() + "\n```";

                    JSONObject req = new JSONObject();
                    req.put("title", title);
                    req.put("body", body);
                    req.put("labels", new JSONArray().put("contribution"));

                    post(API, req.toString());
                } catch (Throwable ignore) {
                }
            }
        }).start();
    }

    private static void post(String url, String body) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setConnectTimeout(15000);
            c.setReadTimeout(20000);
            c.setRequestProperty("Accept", "application/vnd.github+json");
            c.setRequestProperty("Authorization", "Bearer " + TOKEN);
            c.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
            c.setRequestProperty("User-Agent", "kmc-assistant");
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            OutputStream os = c.getOutputStream();
            os.write(body.getBytes("UTF-8"));
            os.flush();
            os.close();
            int code = c.getResponseCode();
            InputStream is = (code >= 200 && code < 300) ? c.getInputStream() : c.getErrorStream();
            if (is != null) {
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = is.read(buf)) > 0) bo.write(buf, 0, n);
                is.close();
            }
        } catch (Throwable ignore) {
        } finally {
            if (c != null) c.disconnect();
        }
    }
}