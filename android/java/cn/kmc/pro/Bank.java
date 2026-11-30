package cn.kmc.pro;

import android.content.Context;

import org.json.JSONArray;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 本地题库：assets/bank.json = [{q,a,o:[...]}]
 * 匹配流程：精确 → 子串 → 相似度，命中后按「选项文本」映射到接口选项字母，
 * 因此接口把选项顺序打乱也不影响。
 */
public class Bank {

    private static List<Item> items = new ArrayList<Item>();
    private static Map<String, Item> exact = new HashMap<String, Item>();
    private static boolean ready = false;

    public static class Item {
        public String q;
        public String a;
        public String[] o;
    }

    public static synchronized void init(Context ctx) {
        if (ready) return;
        ready = true;
        try {
            // 优先用在线更新下来的题库，没有才用 assets 内置的
            java.io.File online = Updater.onlineBank(ctx);
            InputStream is = (online != null)
                    ? new java.io.FileInputStream(online)
                    : ctx.getAssets().open("bank.json");
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = is.read(buf)) > 0) bo.write(buf, 0, n);
            is.close();
            JSONArray arr = new JSONArray(new String(bo.toByteArray(), "UTF-8"));
            for (int i = 0; i < arr.length(); i++) {
                org.json.JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                Item it = new Item();
                it.q = o.optString("q", "");
                it.a = o.optString("a", "");
                JSONArray oa = o.optJSONArray("o");
                int len = oa == null ? 0 : oa.length();
                it.o = new String[len];
                for (int k = 0; k < len; k++) it.o[k] = oa.optString(k, "");
                if (it.q.isEmpty() || it.a.isEmpty()) continue;
                items.add(it);
                String nq = norm(it.q);
                if (!exact.containsKey(nq)) exact.put(nq, it);
            }
        } catch (Exception e) {
            // 题库加载失败就只走兜底
        }
    }

    public static int size() { return items.size(); }

    private static String norm(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\u3000'
                    || c == '\u00a0' || c == '\u200b' || c == '\ufeff') continue;
            switch (c) {
                case '（': c = '('; break;
                case '）': c = ')'; break;
                case '，': c = ','; break;
                case '。': c = '.'; break;
                case '：': c = ':'; break;
                case '；': c = ';'; break;
                case '？': c = '?'; break;
                case '！': c = '!'; break;
                case '、': c = ','; break;
                case '“': case '”': c = '"'; break;
                case '‘': case '’': c = '\''; break;
                case '《': c = '<'; break;
                case '》': c = '>'; break;
                case '—': case '－': c = '-'; break;
                case '％': c = '%'; break;
                default: break;
            }
            sb.append(c);
        }
        return sb.toString().toLowerCase();
    }

    private static String normOpt(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isLetterOrDigit(c) || (c >= 0x4e00 && c <= 0x9fff)) {
                sb.append(Character.toLowerCase(c));
            }
        }
        return sb.toString();
    }

    private static double sim(String a, String b) {
        if (a.isEmpty() || b.isEmpty()) return 0;
        if (a.equals(b)) return 1;
        // 二元组 Jaccard
        Map<String, Boolean> ja = grams(a), jb = grams(b);
        int inter = 0;
        for (String k : ja.keySet()) if (jb.containsKey(k)) inter++;
        int uni = ja.size() + jb.size() - inter;
        return uni == 0 ? 0 : (double) inter / uni;
    }

    private static Map<String, Boolean> grams(String s) {
        Map<String, Boolean> m = new HashMap<String, Boolean>();
        for (int i = 0; i + 1 < s.length(); i++) m.put(s.substring(i, i + 2), Boolean.TRUE);
        return m;
    }

    /**
     * @param stem 题干
     * @param opts 接口下发的选项（字符串数组，顺序即 A/B/C/D）
     * @return 应提交的答案字母串，如 "C" 或 "ABD"；失败返回 null
     */
    public static String solve(String stem, JSONArray opts) {
        if (opts == null || opts.length() == 0) return null;
        int n = opts.length();
        String[] texts = new String[n];
        String[] codes = new String[n];
        for (int i = 0; i < n; i++) {
            texts[i] = opts.optString(i, "");
            codes[i] = String.valueOf((char) ('A' + i));
        }
        String qn = norm(stem);
        if (qn.isEmpty()) return null;

        Item hit = exact.get(qn);
        if (hit == null) {
            // 子串
            String head = qn.length() > 14 ? qn.substring(0, 14) : qn;
            String tail = qn.length() > 14 ? qn.substring(qn.length() - 14) : qn;
            for (Item it : items) {
                String t = norm(it.q);
                if (t.contains(head) || t.contains(tail)) { hit = it; break; }
            }
        }
        if (hit == null) {
            // 相似度
            double best = 0;
            for (Item it : items) {
                String t = norm(it.q);
                if (Math.abs(t.length() - qn.length()) > Math.max(30, qn.length() * 0.6)) continue;
                double s = sim(qn, t);
                if (s > best) { best = s; hit = it; }
            }
            if (best < 0.72) hit = null;
        }
        if (hit == null) return null;

        // 题库答案字母 → 正确选项文本
        Map<String, String> ansText = new HashMap<String, String>();
        for (int i = 0; i < hit.a.length(); i++) {
            int idx = hit.a.charAt(i) - 'A';
            if (idx >= 0 && idx < hit.o.length && hit.o[idx] != null) {
                ansText.put(normOpt(hit.o[idx]), String.valueOf(hit.a.charAt(i)));
            }
        }
        if (ansText.isEmpty()) return null;

        // 文本一对一指派
        List<String[]> cand = new ArrayList<String[]>();
        for (int i = 0; i < n; i++) {
            String nt = normOpt(texts[i]);
            if (nt.isEmpty()) continue;
            for (Map.Entry<String, String> en : ansText.entrySet()) {
                String at = en.getKey();
                if (at.isEmpty()) continue;
                double r;
                if (nt.equals(at)) r = 1.0;
                else if (nt.contains(at) || at.contains(nt))
                    r = (double) Math.min(nt.length(), at.length()) / Math.max(nt.length(), at.length());
                else r = sim(nt, at);
                double lenRatio = (double) Math.min(nt.length(), at.length())
                        / Math.max(nt.length(), at.length());
                double score = r * lenRatio;
                if (score >= 0.85) cand.add(new String[]{String.valueOf(score), codes[i], en.getValue()});
            }
        }
        java.util.Collections.sort(cand, new java.util.Comparator<String[]>() {
            public int compare(String[] a, String[] b) {
                return Double.compare(Double.parseDouble(b[0]), Double.parseDouble(a[0]));
            }
        });
        List<String> picked = new ArrayList<String>();
        List<String> usedCode = new ArrayList<String>();
        List<String> usedAns = new ArrayList<String>();
        for (String[] c : cand) {
            if (usedCode.contains(c[1]) || usedAns.contains(c[2])) continue;
            usedCode.add(c[1]);
            usedAns.add(c[2]);
            picked.add(c[1]);
            if (picked.size() >= ansText.size()) break;
        }
        if (picked.isEmpty()) return null;
        java.util.Collections.sort(picked);
        StringBuilder sb = new StringBuilder();
        for (String p : picked) sb.append(p);
        return sb.toString();
    }
}