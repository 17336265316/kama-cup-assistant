#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
从手机 App 拉取题目，合并进本地题库 tiku.db。

用法：
    python receive_questions.py --url http://192.168.1.5:8080
    python receive_questions.py --url 192.168.1.5:8080 --watch 10
    python receive_questions.py --url http://192.168.1.5:8080 --dry-run

规则：
    · 题干按 norm() 归一化（NFKC + 去空白 + 全角标点转半角 + 小写），与 App 端一致
    · qnorm 相同视为同一题：只更新答案和选项，不新增
    · 只覆盖非空字段，空值不会把已有内容冲掉

依赖：只用 Python 标准库（urllib / sqlite3 / json）。
"""

import argparse
import json
import os
import re
import sqlite3
import sys
import time
import unicodedata
import urllib.error
import urllib.parse
import urllib.request

# Windows 控制台默认可能是 GBK，中文/特殊字符会炸；统一改成 UTF-8
try:
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    sys.stderr.reconfigure(encoding="utf-8", errors="replace")
except Exception:
    pass

HERE = os.path.dirname(os.path.abspath(__file__))
DEFAULT_DB = os.path.join(os.path.dirname(HERE), "data", "tiku.db")

SCHEMA = """CREATE TABLE IF NOT EXISTS q(
  id INTEGER PRIMARY KEY, cat TEXT, q TEXT, qnorm TEXT, ans TEXT,
  a TEXT, b TEXT, c TEXT, d TEXT, src TEXT)"""

INDEX = "CREATE INDEX IF NOT EXISTS ix_qn ON q(qnorm)"

UA = "kmc-receive/1.0 (+python-stdlib)"


# ----------------------------------------------------------------------
# 归一化：和 App 端 MiniHttpServer.norm() 必须逐字符一致
# ----------------------------------------------------------------------
def norm(s):
    if s is None:
        return ""
    s = unicodedata.normalize("NFKC", str(s))
    s = re.sub(r"[\s\u3000\u2002\u2003\u200b\ufeff\u00a0]+", "", s)
    for a, b in {"（": "(", "）": ")", "，": ",", "。": ".", "：": ":", "；": ";", "？": "?", "！": "!",
                 "、": ",", "“": '"', "”": '"', "‘": "'", "’": "'", "《": "<", "》": ">",
                 "—": "-", "－": "-", "％": "%"}.items():
        s = s.replace(a, b)
    return s.strip().lower()


# ----------------------------------------------------------------------
# 网络
# ----------------------------------------------------------------------
def normalize_base(url):
    """把 '192.168.1.5:8080' / 'http://x/' 统一成 'http://x:port' 形式。"""
    u = (url or "").strip().strip('"').strip("'")
    if not u:
        raise ValueError("--url 不能为空")
    if not re.match(r"^https?://", u, re.I):
        u = "http://" + u
    u = u.rstrip("/")
    # 用户可能直接贴了 /api/questions
    for suffix in ("/api/questions", "/api/ping"):
        if u.lower().endswith(suffix):
            u = u[: -len(suffix)]
    return u


def fetch_json(base, path, timeout):
    full = base + path
    req = urllib.request.Request(full, headers={
        "User-Agent": UA,
        "Accept": "application/json",
        "Cache-Control": "no-store",
    })
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        raw = resp.read()
        charset = resp.headers.get_content_charset() or "utf-8"
    return json.loads(raw.decode(charset, errors="replace")), full


def explain_error(exc, base):
    host = urllib.parse.urlparse(base).hostname or "?"
    if isinstance(exc, urllib.error.HTTPError):
        return ["目标返回 HTTP %s %s" % (exc.code, exc.reason),
                "确认 App 里题库服务已经启动（页面上能看到题数）。"]
    if isinstance(exc, urllib.error.URLError):
        reason = getattr(exc, "reason", exc)
        tips = [
            "连不上 %s：%s" % (base, reason),
            "",
            "排查顺序：",
            "  1. 手机和电脑是否在同一个 WiFi（不要一个连 WiFi 一个连热点）",
            "  2. 手机上答题界面里显示的地址是不是就是 %s" % base,
            "  3. 电脑浏览器直接打开 %s/api/ping 能不能看到 JSON" % base,
            "  4. Windows 防火墙：首次运行 python 弹窗要选「允许」；",
            "     或手动放行：netsh advfirewall firewall add rule name=\"kmc-8080\" "
            "dir=in action=allow protocol=TCP localport=8080",
            "  5. 公司/学校 WiFi 常开「AP 隔离」，设备之间互相 ping 不通 —— "
            "换成手机热点给电脑连，或走《题目上传说明.md》里的内网穿透",
            "  6. Android 10+ 如果 App 没有 INTERNET 权限，服务会起不来（看 App 日志）",
        ]
        if host and host != "?":
            tips.append("  7. 先用 ping %s 确认连通性" % host)
        return tips
    if isinstance(exc, TimeoutError) or "timed out" in str(exc).lower():
        return ["请求 %s 超时，WiFi 信号弱或手机后台被系统冻结。"
                "把 App 切到前台再试，或用 --timeout 20 放宽。" % base]
    return ["请求失败：%r" % (exc,)]


# ----------------------------------------------------------------------
# 数据库
# ----------------------------------------------------------------------
def open_db(path, create):
    if not create and not os.path.exists(path):
        raise FileNotFoundError("题库不存在：%s（先跑一次 tiku_build.py，或加 --create-db）" % path)
    parent = os.path.dirname(os.path.abspath(path))
    if parent:
        os.makedirs(parent, exist_ok=True)
    conn = sqlite3.connect(path, timeout=30)
    conn.execute("PRAGMA journal_mode=WAL")
    conn.execute(SCHEMA)
    conn.execute(INDEX)
    conn.commit()
    return conn


def pick(item, *keys):
    """取第一个非空字段，转成去空白字符串。"""
    for k in keys:
        v = item.get(k)
        if v is None:
            continue
        v = str(v).replace("\x00", "").strip()
        if v:
            return v
    return ""


def item_options(item):
    """a/b/c/d 优先；没有就用 opts 数组补齐。"""
    opts = [pick(item, "a"), pick(item, "b"), pick(item, "c"), pick(item, "d")]
    raw = item.get("opts")
    if isinstance(raw, list):
        for i in range(min(4, len(raw))):
            if not opts[i] and raw[i] is not None:
                opts[i] = str(raw[i]).strip()
    return opts


def merge(conn, items, dry_run=False, verbose=False, default_src="app"):
    stat = {"added": 0, "updated": 0, "same": 0, "bad": 0, "in_payload_dup": 0}
    seen = set()
    cur = conn.cursor()
    next_id = (cur.execute("SELECT COALESCE(MAX(id), 0) FROM q").fetchone()[0] or 0) + 1
    samples = []

    for idx, it in enumerate(items):
        if not isinstance(it, dict):
            stat["bad"] += 1
            continue
        stem = pick(it, "q", "stem", "question")
        if not stem:
            stat["bad"] += 1
            continue
        qn = norm(stem)
        if not qn:
            stat["bad"] += 1
            continue
        if qn in seen:
            stat["in_payload_dup"] += 1
            continue
        seen.add(qn)

        ans = pick(it, "ans", "answer", "a_letter").upper()
        cat = pick(it, "cat", "category")
        src = pick(it, "src", "source") or default_src
        opts = item_options(it)

        row = cur.execute("SELECT id, cat, ans, a, b, c, d, src FROM q WHERE qnorm=? LIMIT 1",
                          (qn,)).fetchone()
        if row is None:
            stat["added"] += 1
            if verbose or len(samples) < 5:
                samples.append(("新增", stem, ans))
            if not dry_run:
                cur.execute(
                    "INSERT INTO q(id,cat,q,qnorm,ans,a,b,c,d,src) VALUES(?,?,?,?,?,?,?,?,?,?)",
                    (next_id, cat, stem, qn, ans, opts[0], opts[1], opts[2], opts[3], src))
                next_id += 1
            continue

        rid, rcat, rans, ra, rb, rc, rd, rsrc = row
        new = {
            "cat": rcat if rcat else cat,
            "ans": ans if ans else rans,
            "a": opts[0] if opts[0] else ra,
            "b": opts[1] if opts[1] else rb,
            "c": opts[2] if opts[2] else rc,
            "d": opts[3] if opts[3] else rd,
            "src": rsrc if rsrc else src,
        }
        changed = (new["cat"] != rcat or new["ans"] != rans or new["a"] != ra
                   or new["b"] != rb or new["c"] != rc or new["d"] != rd or new["src"] != rsrc)
        if not changed:
            stat["same"] += 1
            continue
        stat["updated"] += 1
        if verbose:
            samples.append(("更新 id=%d" % rid, stem, "%s -> %s" % (rans or "-", new["ans"] or "-")))
        if not dry_run:
            cur.execute("UPDATE q SET cat=?,ans=?,a=?,b=?,c=?,d=?,src=? WHERE id=?",
                        (new["cat"], new["ans"], new["a"], new["b"], new["c"], new["d"],
                         new["src"], rid))
    if not dry_run:
        conn.commit()
    return stat, samples


def db_count(conn):
    try:
        return conn.execute("SELECT COUNT(*) FROM q").fetchone()[0]
    except Exception:
        return 0


# ----------------------------------------------------------------------
# 主流程
# ----------------------------------------------------------------------
def run_once(args):
    base = normalize_base(args.url)
    try:
        body, full = fetch_json(base, "/api/questions", args.timeout)
    except Exception as exc:
        for line in explain_error(exc, base):
            print(line, file=sys.stderr)
        return 2

    if not isinstance(body, dict):
        print("返回格式不对（不是 JSON 对象）：%s" % str(body)[:200], file=sys.stderr)
        return 3
    items = body.get("items")
    if not isinstance(items, list):
        print("返回里没有 items 数组：%s" % str(body)[:200], file=sys.stderr)
        return 3

    declared = body.get("count")
    if isinstance(declared, int) and declared != len(items):
        print("注意：服务端说 %d 条，实际给了 %d 条" % (declared, len(items)))

    if args.save_raw:
        with open(args.save_raw, "w", encoding="utf-8") as f:
            json.dump(body, f, ensure_ascii=False, indent=2)
        print("原始 JSON 已存到 %s" % args.save_raw)

    conn = open_db(args.db, args.create_db)
    before = db_count(conn)
    stat, samples = merge(conn, items, dry_run=args.dry_run, verbose=args.verbose)
    after = db_count(conn) if not args.dry_run else before

    print()
    print("=" * 58)
    print("  来源    : %s" % full)
    print("  拉取    : %d 条" % len(items))
    print("  新增    : %d" % stat["added"])
    print("  更新    : %d" % stat["updated"])
    print("  已存在  : %d 条无变化" % stat["same"])
    if stat["in_payload_dup"]:
        print("  包内重复: %d 条（同一次响应里题干重复，已跳过）" % stat["in_payload_dup"])
    if stat["bad"]:
        print("  无效    : %d 条（缺题干）" % stat["bad"])
    print("  题库总量: %d -> %d" % (before, after))
    print("  数据库  : %s%s" % (args.db, "（dry-run，未写入）" if args.dry_run else ""))
    print("=" * 58)

    if samples:
        print("\n样例：")
        for tag, q, ans in samples:
            q1 = q if len(q) <= 42 else q[:42] + "…"
            print("  [%s] %s  →  %s" % (tag, q1, ans or "-"))
    return 0


def main(argv=None):
    ap = argparse.ArgumentParser(
        description="从手机 App 拉取题目并合并进 tiku.db",
        formatter_class=argparse.RawDescriptionHelpFormatter,
        epilog="示例：\n"
               "  python receive_questions.py --url http://192.168.1.5:8080\n"
               "  python receive_questions.py --url 192.168.1.5:8080 --watch 10\n")
    ap.add_argument("--url", required=True,
                    help="手机端地址，如 http://192.168.1.5:8080（可省略 http://）")
    ap.add_argument("--db", default=DEFAULT_DB, help="题库路径，默认 %s" % DEFAULT_DB)
    ap.add_argument("--timeout", type=float, default=15.0, help="单次请求超时秒数，默认 15")
    ap.add_argument("--dry-run", action="store_true", help="只统计不写库")
    ap.add_argument("--watch", type=float, default=0,
                    help="每隔 N 秒自动再拉一次（答题过程中持续同步），0 表示只跑一次")
    ap.add_argument("--verbose", "-v", action="store_true", help="逐条打印新增/更新")
    ap.add_argument("--save-raw", default="", help="把原始 JSON 另存一份")
    ap.add_argument("--create-db", action="store_true", help="库不存在时自动新建")
    args = ap.parse_args(argv)

    if not args.watch or args.watch <= 0:
        return run_once(args)

    print("持续同步模式：每 %.0f 秒拉一次，Ctrl+C 退出。" % args.watch)
    try:
        while True:
            run_once(args)
            time.sleep(max(1.0, args.watch))
    except KeyboardInterrupt:
        print("\n已停止。")
        return 0


if __name__ == "__main__":
    sys.exit(main())