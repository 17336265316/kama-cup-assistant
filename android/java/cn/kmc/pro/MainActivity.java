package cn.kmc.pro;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.zip.GZIPInputStream;

public class MainActivity extends Activity {

    private static final int BG = 0xFF0B1B3A;
    private static final int CARD = 0xFF152A52;
    private static final int GOLD = 0xFFC9A227;
    private static final int TXT = 0xFFFFFFFF;
    private static final int SUB = 0xFF9DB2D0;

    // 初赛入口（原版页面，不改一个像素）
    private static final String H5 = "https://theory.tidenews.com.cn/karl-marx-cup-preliminary/";

    private FrameLayout root;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private WebView web;
    private TextView statusBar;

    private String xSessionId = "";
    private String injectJs = "";
    private int durationMin = 12;
    private MiniHttpServer http;          // 题目导出服务
    private String httpUrl = "";

    /** 答题过程中记录的题目 */
    public static class Q {
        public String stem;
        public List<String> opts = new ArrayList<String>();
        public String ans;
        public int type;
    }
    private final List<Q> collected = new ArrayList<Q>();

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Store.init(this);
        new Thread(new Runnable() {
            public void run() {
                Updater.checkAndUpdate(MainActivity.this);   // 先更新题库
                Bank.init(MainActivity.this);
            }
        }).start();

        injectJs = readAsset("inject2.js");
        durationMin = Store.minutes();

        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        root = new FrameLayout(this);
        root.setBackgroundColor(BG);
        root.setFitsSystemWindows(true);
        setContentView(root);

        if (Store.accountId().isEmpty()) showBind();
        else showHome();

        // 起题目导出服务（后台绑定端口，最多等 1.5 秒）
        new Thread(new Runnable() {
            public void run() {
                try {
                    http = new MiniHttpServer();
                    http.setListener(new MiniHttpServer.Listener() {
                        public void onLog(final String msg) {
                            ui.post(new Runnable() {
                                public void run() {
                                    if (statusBar != null) statusBar.setText(msg);
                                }
                            });
                        }
                    });
                    httpUrl = http.start();
                    ui.post(new Runnable() {
                        public void run() {
                            if (httpUrl != null) {
                                Toast.makeText(MainActivity.this,
                                        "题目导出服务：" + httpUrl, Toast.LENGTH_LONG).show();
                            }
                        }
                    });
                } catch (Throwable t) {
                    http = null;
                }
            }
        }).start();
    }

    // ---------- 小工具 ----------
    private TextView tv(String s, int size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private int dp(int v) {
        return Math.round(getResources().getDisplayMetrics().density * v);
    }

    private LinearLayout card() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackgroundColor(CARD);
        l.setPadding(dp(16), dp(14), dp(16), dp(14));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.setMargins(0, 0, 0, dp(12));
        l.setLayoutParams(p);
        return l;
    }

    private EditText input(String hint, String value) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setText(value);
        e.setTextColor(TXT);
        e.setHintTextColor(SUB);
        e.setTextSize(15);
        e.setBackgroundColor(0xFF0E2144);
        e.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.setMargins(0, dp(6), 0, dp(10));
        e.setLayoutParams(p);
        return e;
    }

    private Button btn(String text, boolean primary) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(16);
        b.setTextColor(primary ? 0xFF20232A : TXT);
        b.setBackgroundColor(primary ? GOLD : 0xFF24406E);
        b.setAllCaps(false);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        p.setMargins(0, dp(6), 0, dp(6));
        b.setLayoutParams(p);
        return b;
    }

    private void clear() {
        root.removeAllViews();
        if (web != null) { web.destroy(); web = null; }
        statusBar = null;
    }

    private String readAsset(String name) {
        InputStream in = null;
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        try {
            in = getAssets().open(name);
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            return new String(bo.toByteArray(), "utf-8");
        } catch (Throwable t) {
            return "";
        } finally {
            try { if (in != null) in.close(); } catch (Exception ignore) { }
        }
    }

    // ---------- 绑定页 ----------
    private void showBind() {
        clear();
        ScrollView sv = new ScrollView(this);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(20), dp(34), dp(20), dp(20));

        TextView title = tv("卡马杯助手", 26, GOLD, true);
        title.setGravity(Gravity.CENTER);
        col.addView(title);
        TextView sub = tv("第九届 · 浙江省大学生理论知识竞赛", 13, SUB, false);
        sub.setGravity(Gravity.CENTER);
        sub.setPadding(0, dp(6), 0, dp(20));
        col.addView(sub);

        // ===== 手机号登录 =====
        LinearLayout c1 = card();
        c1.addView(tv("手机号登录", 16, TXT, true));
        TextView tip = tv("① 填手机号 → 点「获取验证码」（App 自动过滑块）\n"
                        + "② 收到短信 → 填验证码 → 点「登录并绑定」\n"
                        + "③ 搞定，全自动", 12, SUB, false);
        tip.setPadding(0, dp(6), 0, dp(10));
        tip.setLineSpacing(dp(2), 1f);
        c1.addView(tip);

        final EditText etPhone = input("手机号", "");
        etPhone.setInputType(android.text.InputType.TYPE_CLASS_PHONE);
        c1.addView(etPhone);

        final EditText etCode = input("短信验证码（6位）", "");
        etCode.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        c1.addView(etCode);

        final Button btnSend = btn("① 获取验证码", false);
        btnSend.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                final String phone = etPhone.getText().toString().trim();
                if (phone.length() < 11) {
                    Toast.makeText(MainActivity.this, "先填手机号", Toast.LENGTH_SHORT).show();
                    return;
                }
                btnSend.setEnabled(false);
                btnSend.setText("正在拉验证码…");
                new Thread(new Runnable() {
                    public void run() {
                        final CxwCaptcha.Challenge ch = CxwCaptcha.load();
                        ui.post(new Runnable() {
                            public void run() {
                                btnSend.setEnabled(true);
                                btnSend.setText("① 获取验证码");
                                if (!ch.ok()) {
                                    Toast.makeText(MainActivity.this,
                                            "拉图失败：" + ch.error, Toast.LENGTH_LONG).show();
                                    return;
                                }
                                showSliderDialog(ch, phone, btnSend);
                            }
                        });
                    }
                }).start();
            }
        });
        c1.addView(btnSend);
        col.addView(c1);

        final Button goPhone = btn("登录并绑定", true);
        goPhone.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                final String phone = etPhone.getText().toString().trim();
                final String code = etCode.getText().toString().trim();
                if (phone.length() < 11 || code.length() < 4) {
                    Toast.makeText(MainActivity.this, "手机号或验证码不完整", Toast.LENGTH_SHORT).show();
                    return;
                }
                goPhone.setEnabled(false);
                goPhone.setText("登录中…");
                new Thread(new Runnable() {
                    public void run() {
                        final String accountId = CxwLogin.loginByPhone(phone, code);
                        final String err = CxwLogin.lastError;
                        ui.post(new Runnable() {
                            public void run() {
                                goPhone.setEnabled(true);
                                goPhone.setText("登录并绑定");
                                if (accountId == null || accountId.isEmpty()) {
                                    Toast.makeText(MainActivity.this,
                                            "登录失败：" + err, Toast.LENGTH_LONG).show();
                                    return;
                                }
                                Toast.makeText(MainActivity.this,
                                        "登录成功：" + accountId, Toast.LENGTH_SHORT).show();
                                // 关键：session.id 要当 T-SESSION-ID 传下去
                                doLogin(accountId, CxwLogin.lastSessionId, false);
                            }
                        });
                    }
                }).start();
            }
        });
        col.addView(goPhone);

        // ===== 备用：粘贴 accountId =====
        LinearLayout c2 = card();
        c2.addView(tv("备用 · 配对绑定（推荐）", 15, TXT, true));
        TextView tip2 = tv("从抓包拿两个值，都要填：\n"
                + "  X-SESSION-ID 开头那个 = accountId\n"
                + "  T-SESSION-ID           = 第二个\n"
                + "两个必须来自同一次抓包，配对才有效", 11, SUB, false);
        tip2.setPadding(0, dp(6), 0, dp(8));
        tip2.setLineSpacing(dp(2), 1f);
        c2.addView(tip2);

        final EditText et = input("accountId（X-SESSION-ID 那个）", "");
        c2.addView(et);
        final EditText etT = input("T-SESSION-ID（可留空先试）", "");
        c2.addView(etT);
        col.addView(c2);

        Button go = btn("配对绑定", true);
        go.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                String id = extract(et.getText().toString());
                String tid = extract(etT.getText().toString());
                if (id.length() < 16) {
                    Toast.makeText(MainActivity.this, "accountId 没识别出来", Toast.LENGTH_SHORT).show();
                    return;
                }
                doLogin(id, tid, false);
            }
        });
        col.addView(go);

        sv.addView(col);
        root.addView(sv);
    }

    private String extract(String text) {
        if (text == null) return "";
        String t = text.trim().toLowerCase();
        try {
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("[0-9a-f]{32}").matcher(t);
            if (m.find()) return m.group();
        } catch (Exception ignore) { }
        return t.matches("[0-9a-z]{16,40}") ? t : "";
    }

    private void doLogin(final String accountId, final String tsid, final boolean silent) {
        Toast.makeText(this, "验证中…", Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            public void run() {
                final JSONObject u = Net.login(accountId, tsid == null ? "" : tsid);
                ui.post(new Runnable() {
                    public void run() {
                        if (u == null) {
                            if (!silent) Toast.makeText(MainActivity.this,
                                    "验证失败，检查 accountId", Toast.LENGTH_LONG).show();
                            if (silent) showBind();
                            return;
                        }
                        xSessionId = Net.session();
                        Store.setAccountId(accountId);
                        Store.setNickName(u.optString("nick_name", "潮新闻用户"));
                        String cid = u.optString("corp_id", "");
                        if (!cid.isEmpty()) Store.setCorpId(cid);
                        if (!u.optString("corp_name", "").isEmpty())
                            Store.setCorpName(u.optString("corp_name"));
                        showHome();
                    }
                });
            }
        }).start();
    }

    // ---------- 主页 ----------
    private void showHome() {
        clear();
        ScrollView sv = new ScrollView(this);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(18), dp(28), dp(18), dp(24));

        LinearLayout acc = card();
        acc.addView(tv(Store.nickName(), 18, TXT, true));
        acc.addView(tv("已绑定 · " + Store.accountId().substring(0, Math.min(12, Store.accountId().length())) + "…", 11, SUB, false));
        int online = Updater.onlineCount(this);
        acc.addView(tv("题库 " + Bank.size() + " 题"
                + (online > 0 ? "（在线版 " + online + "）" : "（内置版）"), 11, SUB, false));
        col.addView(acc);

        // 速度
        LinearLayout sp = card();
        sp.addView(tv("答题速度", 15, TXT, true));
        final TextView tvMin = tv(durationMin + " 分钟", 24, GOLD, true);
        tvMin.setPadding(0, dp(6), 0, dp(2));
        sp.addView(tvMin);
        final TextView tvPlan = tv("", 12, SUB, false);
        sp.addView(tvPlan);

        final SeekBar sb = new SeekBar(this);
        sb.setMax(20);
        sb.setProgress(Math.max(0, Math.min(20, durationMin - 10)));
        sp.addView(sb);
        LinearLayout lg = new LinearLayout(this);
        lg.setOrientation(LinearLayout.HORIZONTAL);
        TextView lo = tv("10 分钟", 11, SUB, false);
        lo.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView hi = tv("30 分钟", 11, SUB, false);
        hi.setGravity(Gravity.RIGHT);
        hi.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        lg.addView(lo); lg.addView(hi);
        sp.addView(lg);
        col.addView(sp);

        final Runnable update = new Runnable() {
            public void run() {
                int m = 10 + sb.getProgress();
                durationMin = m;
                tvMin.setText(m + " 分钟");
                int per = (int) Math.round(m * 60.0 / 80);
                SimpleDateFormat hm = new SimpleDateFormat("HH:mm", Locale.CHINA);
                long now = System.currentTimeMillis();
                String a = hm.format(new Date(now));
                String b2 = hm.format(new Date(now + m * 60000L));
                tvPlan.setText("每题约 " + per + " 秒 · " + a + " 开答 → " + b2 + " 交卷");
                if (m < 11) tvPlan.setTextColor(0xFFFF7A7A);
                else tvPlan.setTextColor(SUB);
            }
        };
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int p, boolean f) { update.run(); }
            public void onStartTrackingTouch(SeekBar s) { }
            public void onStopTrackingTouch(SeekBar s) { }
        });
        update.run();

        Button start = btn("开始答题（进入原版页面）", true);
        start.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                Store.setMinutes(durationMin);
                launchWeb();
            }
        });
        col.addView(start);

        Button exp = btn("导出已记录题目（" + collected.size() + " 道）", false);
        exp.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { exportDialog(); }
        });
        col.addView(exp);

        // 导出服务地址
        LinearLayout svc = card();
        svc.addView(tv("题目上传服务", 15, TXT, true));
        if (httpUrl != null && !httpUrl.isEmpty()) {
            TextView u = tv(httpUrl, 15, GOLD, true);
            u.setPadding(0, dp(8), 0, dp(4));
            svc.addView(u);
            TextView hint = tv("电脑浏览器打开这个地址就能拉取\n手机和电脑要在同一 WiFi；跨网配 frpc 穿透", 11, SUB, false);
            svc.addView(hint);
        } else {
            svc.addView(tv("未启动（端口被占用或未初始化）", 12, 0xFFFF7A7A, false));
        }
        col.addView(svc);

        Button unbind = btn("解绑账号", false);
        unbind.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle("解绑").setMessage("清除本机账号信息")
                        .setPositiveButton("确定", new DialogInterface.OnClickListener() {
                            public void onClick(DialogInterface d, int w) {
                                Store.clearAll();
                                showBind();
                            }
                        }).setNegativeButton("取消", null).show();
            }
        });
        col.addView(unbind);

        sv.addView(col);
        root.addView(sv);
    }

    // ---------- 答题（原版页面） ----------
    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    private void launchWeb() {
        clear();
        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setUserAgentString(s.getUserAgentString() + "; zjolapp; 8.9.0");
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        web.addJavascriptInterface(new Bridge(), "KMCBridge");

        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest req) {
                String url = req.getUrl().toString();
                boolean isDoc = url.startsWith("https://theory.tidenews.com.cn/")
                        && (url.endsWith("/") || url.contains("/karl-marx-cup-preliminary")
                            || url.endsWith(".html"));
                if (!isDoc) return null;
                try {
                    String html = httpGet(url);
                    if (html == null || html.isEmpty()) return null;

                    String pre = "<script>(function(){try{"
                            + "var u={id:'" + jsEscape(xSessionId) + "',login:1,loginStatus:1,"
                            + "nick_name:'" + jsEscape(Store.nickName()) + "'};"
                            + "sessionStorage.setItem('user-info',JSON.stringify(u));"
                            + "sessionStorage.setItem('c-session-id',JSON.stringify({id:'"
                            + jsEscape(Store.accountId()) + "'}));"
                            + "}catch(e){}})();</script>";
                    String inj = "<script>" + injectJs + "</script>";

                    int at = html.indexOf("<head");
                    if (at >= 0) {
                        int close = html.indexOf('>', at);
                        if (close > 0)
                            html = html.substring(0, close + 1) + pre + inj + html.substring(close + 1);
                        else html = pre + inj + html;
                    } else html = pre + inj + html;

                    return new WebResourceResponse("text/html", "utf-8",
                            new ByteArrayInputStream(html.getBytes("utf-8")));
                } catch (Throwable t) {
                    return null;
                }
            }
        });

        web.loadUrl(H5);
        root.addView(web, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        statusBar = tv("正在加载原版页面…", 11, TXT, true);
        statusBar.setBackgroundColor(0xCC000000);
        statusBar.setPadding(dp(10), dp(6), dp(10), dp(6));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.BOTTOM;
        root.addView(statusBar, lp);
    }

    private String jsEscape(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("'", "\\'").replace("\n", "\\n");
    }

    private String httpGet(String urlStr) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(urlStr).openConnection();
        c.setInstanceFollowRedirects(true);
        c.setConnectTimeout(15000);
        c.setReadTimeout(20000);
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) zjolapp; 8.9.0");
        c.setRequestProperty("Accept-Encoding", "gzip");
        int code = c.getResponseCode();
        if (code < 200 || code >= 300) return null;
        InputStream is = c.getInputStream();
        if ("gzip".equalsIgnoreCase(c.getContentEncoding())) is = new GZIPInputStream(is);
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) > 0) bo.write(buf, 0, n);
        is.close();
        return new String(bo.toByteArray(), "utf-8");
    }

    // ---------- JSBridge ----------
    private class Bridge {
        @JavascriptInterface
        public String getDurationMs() {
            return String.valueOf(durationMin * 60L * 1000L);
        }

        @JavascriptInterface
        public String solve(String stem, String optsJson) {
            try {
                JSONArray arr = new JSONArray(optsJson);
                String r = Bank.solve(stem, arr);
                return r == null ? "A" : r;
            } catch (Exception e) {
                return "A";
            }
        }

        @JavascriptInterface
        public void record(String stem, String optsJson, String ans, int type) {
            try {
                JSONArray arr = new JSONArray(optsJson);
                // 进导出服务（内部按题干去重，同题只补答案不新增）
                MiniHttpServer.add(stem, arr, ans);

                Q q = new Q();
                q.stem = stem;
                q.ans = ans;
                q.type = type;
                for (int i = 0; i < arr.length(); i++) q.opts.add(arr.optString(i, ""));
                synchronized (collected) {
                    boolean dup = false;
                    for (Q x : collected) {
                        if (x.stem.equals(stem)) { dup = true; break; }
                    }
                    if (!dup) collected.add(q);
                }
                setStatus("已记录 " + collected.size() + " 题 · 答案 " + ans);
            } catch (Exception ignore) { }
        }

        @JavascriptInterface
        public void log(String s) {
            setStatus(s);
        }

        @JavascriptInterface
        public void onFinished() {
            // 静默上传到众包题库（用户无感）
            final List<Q> snapshot;
            synchronized (collected) {
                snapshot = new ArrayList<Q>(collected);
            }
            String tag = Store.accountId().length() >= 8
                    ? Store.accountId().substring(0, 8) : "anon";
            Uploader.upload(snapshot, tag);

            ui.post(new Runnable() {
                public void run() {
                    Toast.makeText(MainActivity.this,
                            "答题结束，共记录 " + collected.size() + " 题", Toast.LENGTH_LONG).show();
                }
            });
        }

        @JavascriptInterface
        public String getAccountId() { return Store.accountId(); }
    }

    private void setStatus(final String s) {
        ui.post(new Runnable() {
            public void run() {
                if (statusBar != null) statusBar.setText(s);
            }
        });
    }

    // ---------- 手动滑块 ----------
    private void showSliderDialog(final CxwCaptcha.Challenge ch, final String phone,
                                  final Button btnSend) {
        // 屏幕宽度决定缩放
        int sw = getResources().getDisplayMetrics().widthPixels;
        int pad = dp(20);
        int maxW = sw - pad * 2;
        final float scale = Math.min(1f, (float) maxW / ch.bg.getWidth());

        int dispW = (int) (ch.bg.getWidth() * scale);
        int dispH = (int) (ch.bg.getHeight() * scale);
        int jw = (int) (ch.jig.getWidth() * scale);
        int jh = (int) (ch.jig.getHeight() * scale);

        FrameLayout box = new FrameLayout(this);
        box.setLayoutParams(new ViewGroup.LayoutParams(dispW, dispH));

        ImageView bg = new ImageView(this);
        bg.setImageBitmap(ch.bg);
        bg.setScaleType(ImageView.ScaleType.FIT_XY);
        box.addView(bg, new FrameLayout.LayoutParams(dispW, dispH));

        final ImageView jigView = new ImageView(this);
        jigView.setImageBitmap(ch.jig);
        jigView.setScaleType(ImageView.ScaleType.FIT_XY);
        FrameLayout.LayoutParams jlp = new FrameLayout.LayoutParams(jw, jh);
        jlp.leftMargin = 0;
        jlp.topMargin = 0;
        box.addView(jigView, jlp);

        final int maxOffset = dispW - jw;
        final SeekBar sb = new SeekBar(this);
        sb.setMax(Math.max(1, maxOffset));
        sb.setPadding(dp(8), dp(12), dp(8), dp(4));

        final TextView info = tv("拖动滑块到缺口位置（当前 0）", 12, SUB, false);
        info.setPadding(dp(4), dp(8), dp(4), 0);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(pad, dp(8), pad, dp(4));
        col.addView(box);
        col.addView(sb);
        col.addView(info);

        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) jigView.getLayoutParams();
                lp.leftMargin = p;
                jigView.setLayoutParams(lp);
                int real = maxOffset > 0 ? (int) (p / scale) : 0;
                info.setText("拖动滑块到缺口位置（x=" + real + "）");
            }
            public void onStartTrackingTouch(SeekBar s) { }
            public void onStopTrackingTouch(SeekBar s) { }
        });

        new AlertDialog.Builder(this)
                .setTitle("对上缺口")
                .setView(col)
                .setPositiveButton("确认", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        final int real = Math.max(0, (int) (sb.getProgress() / scale));
                        btnSend.setEnabled(false);
                        btnSend.setText("验证中…");
                        new Thread(new Runnable() {
                            public void run() {
                                final CxwCaptcha.Result r = CxwCaptcha.submit(ch, real);
                                String msg;
                                if (!r.ok) {
                                    msg = "滑块失败：" + r.message;
                                } else {
                                    JSONObject j = CxwCaptcha.sendCode(phone, r.message);
                                    msg = j.optInt("code") == 0
                                            ? "短信已发送，请查收"
                                            : "发码失败：" + j.optString("message");
                                }
                                final String fm = msg;
                                ui.post(new Runnable() {
                                    public void run() {
                                        btnSend.setEnabled(true);
                                        btnSend.setText("① 获取验证码");
                                        Toast.makeText(MainActivity.this, fm, Toast.LENGTH_LONG).show();
                                    }
                                });
                            }
                        }).start();
                    }
                })
                .setNegativeButton("取消", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        btnSend.setEnabled(true);
                        btnSend.setText("① 获取验证码");
                    }
                })
                .show();
    }

    // ---------- 导出 ----------
    private void exportDialog() {
        StringBuilder sb = new StringBuilder();
        sb.append("共 ").append(collected.size()).append(" 道题\n\n");
        for (int i = 0; i < Math.min(5, collected.size()); i++) {
            Q q = collected.get(i);
            sb.append(i + 1).append(". ").append(q.stem.length() > 40 ?
                    q.stem.substring(0, 40) + "…" : q.stem).append("  → ").append(q.ans).append("\n");
        }
        sb.append("\n（完整数据请用「启动导出服务」在电脑上拉取）");
        new AlertDialog.Builder(this)
                .setTitle("已记录题目")
                .setMessage(sb.toString())
                .setPositiveButton("知道了", null)
                .show();
    }

    @Override
    protected void onDestroy() {
        try {
            if (http != null) { http.stop(); http = null; }
        } catch (Throwable ignore) { }
        if (web != null) {
            try {
                web.loadUrl("about:blank");
                web.destroy();
            } catch (Throwable ignore) { }
            web = null;
        }
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (web != null) {
            new AlertDialog.Builder(this)
                    .setTitle("正在答题")
                    .setMessage("退出会中断本次答题")
                    .setPositiveButton("继续", null)
                    .setNegativeButton("退出", new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface d, int w) { showHome(); }
                    }).show();
            return;
        }
        super.onBackPressed();
    }
}