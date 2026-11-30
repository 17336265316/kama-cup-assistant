package cn.kmc.pro;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;

/**
 * 题库在线更新。
 *
 * 题库仓库是私有的，所以不能用 raw.githubusercontent.com（那个域名不认 token），
 * 改走 GitHub Contents API + Accept: application/vnd.github.raw，
 * 支持 Authorization 且能下大文件。
 */
public class Updater {

    private static final String API =
            "https://api.github.com/repos/17336265316/kama-cup-bank/contents/data/";
    private static final String TOKEN = Uploader.token();

    public static final String LOCAL_BANK = "bank_online.json";
    public static final String LOCAL_META = "bank_online.meta";

    /** 后台检查更新，失败静默 */
    public static void checkAndUpdate(final Context ctx) {
        new Thread(new Runnable() {
            public void run() {
                try {
                    String metaStr = getRaw("meta.json");
                    if (metaStr == null) return;
                    JSONObject meta = new JSONObject(metaStr);
                    String remoteSha = meta.optString("sha256", "");
                    int remoteCount = meta.optInt("count", 0);
                    if (remoteSha.isEmpty() || remoteCount < 100) return;

                    String localSha = readLocalMeta(ctx);
                    if (remoteSha.equals(localSha)) return;

                    String bank = getRaw("bank.json");
                    if (bank == null || bank.length() < 1000) return;

                    if (!remoteSha.equals(sha256(bank))) return;   // 完整性校验

                    File f = new File(ctx.getFilesDir(), LOCAL_BANK);
                    File tmp = new File(ctx.getFilesDir(), LOCAL_BANK + ".tmp");
                    FileOutputStream fo = new FileOutputStream(tmp);
                    fo.write(bank.getBytes("UTF-8"));
                    fo.flush();
                    fo.close();
                    if (f.exists()) f.delete();
                    tmp.renameTo(f);

                    File mf = new File(ctx.getFilesDir(), LOCAL_META);
                    FileOutputStream mo = new FileOutputStream(mf);
                    mo.write(remoteSha.getBytes("UTF-8"));
                    mo.flush();
                    mo.close();
                } catch (Throwable ignore) {
                }
            }
        }).start();
    }

    public static File onlineBank(Context ctx) {
        File f = new File(ctx.getFilesDir(), LOCAL_BANK);
        return (f.exists() && f.length() > 1000) ? f : null;
    }

    public static int onlineCount(Context ctx) {
        try {
            File f = onlineBank(ctx);
            if (f == null) return 0;
            return new JSONArray(readAll(f)).length();
        } catch (Throwable t) {
            return 0;
        }
    }

    private static String readLocalMeta(Context ctx) {
        try {
            File f = new File(ctx.getFilesDir(), LOCAL_META);
            if (!f.exists()) return "";
            return readAll(f).trim();
        } catch (Throwable t) {
            return "";
        }
    }

    private static String readAll(File f) throws Exception {
        InputStream is = new java.io.FileInputStream(f);
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = is.read(buf)) > 0) bo.write(buf, 0, n);
        is.close();
        return new String(bo.toByteArray(), "UTF-8");
    }

    /** 用 Contents API 拉原始内容（支持私有仓库 + 大文件） */
    private static String getRaw(String name) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(API + name + "?ref=main").openConnection();
            c.setConnectTimeout(12000);
            c.setReadTimeout(45000);
            c.setRequestProperty("Accept", "application/vnd.github.raw");
            c.setRequestProperty("Authorization", "Bearer " + TOKEN);
            c.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
            c.setRequestProperty("User-Agent", "kmc-assistant");
            c.setRequestProperty("Cache-Control", "no-cache");
            int code = c.getResponseCode();
            if (code != 200) return null;
            InputStream is = c.getInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = is.read(buf)) > 0) bo.write(buf, 0, n);
            is.close();
            return new String(bo.toByteArray(), "UTF-8");
        } catch (Throwable t) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static String sha256(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(s.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }
}