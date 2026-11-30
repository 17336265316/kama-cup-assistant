# -*- coding: utf-8 -*-
"""
「卡尔·马克思杯」初赛自动答题 —— 完整成品

协议全部来自 theory.tidenews.com.cn 前端逆向 + 真实抓包验证：

  鉴权：X-SIGNATURE = sha256( X-REQUEST-ID && X-TIMESTAMP && "YH?362&4>9k" )
        盐藏在 rules 里的 de="031265696c687c6e646331"，每字节 XOR 0x5A
  登录：POST /api/account/loginZjxw  {"id": <潮新闻accountId>}  → X-SESSION-ID
  填校：POST /api/account/corp/chose {corp_id, crop_name, college, true_name, student_id}
  答题：POST /api/question/begin                      → 第 1 题 + left_time
        GET  /api/question/result?questionId=&result=  → 提交本题
        GET  /api/question/next?type=                  → 下一题
        POST /api/question/end?type=0                  → 交卷

  题结构：{id, question_content, option_list:[字符串], type, next_type, answer_num, all_num}
  题型  ：0=单选 1=多选 2=是非 3=填空
  答案  ：单选传 "A"，多选传 "AB"（直接拼接的字符串）

初赛规则（活动页原文）：
  80 题 = 60 单选(1分) + 20 多选(2分)，满分 100
  限时 30 分钟
  **用时 < 10 分钟 或 分数 < 30 分 → 本次无效**
  每天 1 次，全程最多 5 次，取最高分

用法：
  python chushi_bot.py --check          只查状态，不答题
  python chushi_bot.py --fill           只填参赛信息，不答题
  python chushi_bot.py --run            完整答题（会消耗今天的一次机会）
  python chushi_bot.py --run --duration 900   自定义时长（秒）
"""
import argparse
import hashlib
import json
import os
import random
import sys
import time
import urllib.parse
import urllib.request
import uuid
import ssl

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.normpath(os.path.join(HERE, ".."))
sys.path.insert(0, HERE)

from answer_lib import Bank  # noqa: E402

# ============ 配置：把下面四个空着的填上你自己的 ============
CONFIG = {
    # 潮新闻账号（从抓包里拿：那个带 accountId/sessionId/mobile 的请求）
    "account_id": "",
    "t_session": "",

    # 参赛信息
    "corp_id": "37",                      # 37 = 浙江药科职业大学（共105所学校，已确认）
    "corp_name": "浙江药科职业大学",
    "college": "",                        # ← 填你的学院全称
    "true_name": "",                      # ← 填你的姓名
    "student_id": "",                     # ← 填你的学号

    # 节奏
    "duration": 720,                      # 12 分钟（初赛要求 ≥10 分钟）
    "min_valid_seconds": 630,             # 低于这个判无效
    "daily_limit_score": 30,              # 低于 30 分判无效
}

SALT = "YH?362&4>9k"
BASE = "https://theory.tidenews.com.cn/api"
UA = ("Mozilla/5.0 (Linux; Android 14; wv) AppleWebKit/537.36 (KHTML, like Gecko) "
      "Version/4.0 Chrome/120.0 Mobile Safari/537.36; zjolapp; 8.9.0")
REFERER = "https://theory.tidenews.com.cn/karl-marx-cup-preliminary/?tm_future=3&nav_crystal=0&ref_aid=3619792"

CTX = ssl.create_default_context()
CTX.check_hostname = False
CTX.verify_mode = ssl.CERT_NONE

STATE = {"x_sid": ""}


def sign(rid, ts):
    return hashlib.sha256(("%s&&%s&&%s" % (rid, ts, SALT)).encode()).hexdigest()


def call(path, method="GET", body=None, raw_body=None, form=False):
    """通用请求：自动生成并挂上五个头"""
    rid = str(uuid.uuid4())
    ts = str(int(time.time() * 1000))
    h = {
        "User-Agent": UA,
        "Accept": "application/json, text/plain, */*",
        "X-Requested-With": "cn.com.zjol",
        "X-REQUEST-ID": rid,
        "X-TIMESTAMP": ts,
        "X-SIGNATURE": sign(rid, ts),
        "X-SESSION-ID": STATE["x_sid"],
        "T-SESSION-ID": CONFIG["t_session"],
        "Origin": "https://theory.tidenews.com.cn",
        "Referer": REFERER,
    }
    data = None
    if raw_body is not None:
        data = raw_body if isinstance(raw_body, bytes) else raw_body.encode()
        h["Content-Type"] = "application/x-www-form-urlencoded" if form else "application/json"
    elif body is not None:
        data = json.dumps(body, ensure_ascii=False).encode()
        h["Content-Type"] = "application/json"

    req = urllib.request.Request(BASE + path, data=data, headers=h, method=method)
    try:
        r = urllib.request.urlopen(req, timeout=25, context=CTX)
        txt = r.read().decode("utf-8", "replace")
    except Exception as e:
        txt = ""
        if hasattr(e, "read"):
            try:
                txt = e.read().decode("utf-8", "replace")
            except Exception:
                pass
        if not txt:
            return {"code": -1, "message": "%s %s" % (type(e).__name__, str(e)[:120])}
    try:
        return json.loads(txt)
    except Exception:
        return {"code": -1, "message": txt[:300]}


def fmt(sec):
    sec = max(0, int(sec))
    return "%02d:%02d" % (sec // 60, sec % 60)


def login():
    j = call("/account/loginZjxw", "POST", {"id": CONFIG["account_id"]})
    if j.get("code") != 0:
        print("  ✗ 登录失败:", j.get("message"))
        return None
    STATE["x_sid"] = j["data"]["id"]
    return j["data"]


def show_user(u):
    print("  昵称    :", u.get("nick_name"))
    print("  学校    :", u.get("corp_name") or "（未填）", "corp_id=", u.get("corp_id"))
    print("  学院    :", u.get("college") or "（未填）")
    print("  姓名    :", u.get("true_name") or "（未填）")
    print("  学号    :", u.get("student_id") or "（未填）")
    print("  今天已答:", u.get("today_num"), " 状态:", u.get("today_status"))
    print("  在考中  :", u.get("is_in_exam"))
    print("  总题数  :", u.get("all_num"))


def fill_info():
    if not (CONFIG["true_name"] and CONFIG["student_id"]):
        print("  ✗ 先把 CONFIG 里的 college / true_name / student_id 填上")
        return False
    body = {
        "corp_id": CONFIG["corp_id"],
        "crop_name": CONFIG["corp_name"],
        "college": CONFIG["college"],
        "true_name": CONFIG["true_name"],
        "student_id": CONFIG["student_id"],
    }
    print("  提交参赛信息:", json.dumps(body, ensure_ascii=False))
    j = call("/account/corp/chose", "POST", body)
    print("  返回:", json.dumps(j, ensure_ascii=False)[:300])
    return j.get("code") == 0


def solve(q, bank):
    """q: {id, question_content, option_list, type}"""
    opts = q.get("option_list") or []
    codes = [chr(65 + i) for i in range(len(opts))]
    texts = [str(o) for o in opts]
    qtype = q.get("type")

    if not opts:
        return [], 0.0, False

    if qtype == 2:  # 是非
        r = bank.solve(q["question_content"], texts, letter_map=codes)
        if r.get("ok") and r.get("picks"):
            return r["picks"], r.get("score", 0), True
        # 兜底：选“正确/对/是”
        for i, t in enumerate(texts):
            if t.strip() in ("正确", "对", "是", "√", "T", "True"):
                return [codes[i]], 0.0, False
        return [codes[0]], 0.0, False

    r = bank.solve(q["question_content"], texts, letter_map=codes)
    picks = r.get("picks") or []
    if not picks:
        picks = [codes[0]]
    return picks, r.get("score", 0), bool(r.get("ok"))


def answer_one(q, bank, idx, total):
    picks, score, ok = solve(q, bank)
    qtype = q.get("type")
    result = "".join(picks) if qtype == 1 else (picks[0] if picks else "")

    print("\n%2d/%d  [%s] %s" % (idx, total, ["单选", "多选", "是非", "填空"][qtype if qtype in (0, 1, 2, 3) else 0],
                                 (q.get("question_content") or "")[:70]))
    for i, o in enumerate(q.get("option_list") or []):
        mark = "★" if chr(65 + i) in picks else " "
        print("      %s %s. %s" % (mark, chr(65 + i), str(o)[:50]))
    print("      → %s  (匹配度 %.2f%s)" % (result, score, "" if ok else "，兜底"))

    j = call("/question/result?questionId=%s&result=%s"
             % (urllib.parse.quote(str(q["id"])), urllib.parse.quote(result)))
    okc = j.get("code") == 0
    print("      提交 →", "OK" if okc else str(j.get("message"))[:120])

    # 服务端若回显正确答案，记下来补题库
    d = j.get("data") or {}
    if isinstance(d, dict):
        truth = d.get("answer") or d.get("right_answer") or d.get("result")
        if truth and str(truth) != result:
            print("      服务端答案: %s" % truth)
        if d.get("is_right") is not None:
            print("      判定:", "对" if d["is_right"] else "错")
    return okc


def main():
    ap = argparse.ArgumentParser(description="卡尔·马克思杯 初赛自动答题")
    ap.add_argument("--check", action="store_true", help="只查账号状态，不答题")
    ap.add_argument("--fill", action="store_true", help="只提交参赛信息")
    ap.add_argument("--run", action="store_true", help="完整答题（消耗今天一次机会）")
    ap.add_argument("--duration", type=int, default=None, help="总时长秒数，默认 720")
    ap.add_argument("--name", default=None, help="姓名")
    ap.add_argument("--sid", default=None, help="学号")
    ap.add_argument("--college", default=None, help="学院全称")
    ap.add_argument("--school", default=None, help="代表学校名，默认浙江药科职业大学")
    ap.add_argument("--corp-id", default=None, help="学校ID，默认 37")
    a = ap.parse_args()

    if a.duration:
        CONFIG["duration"] = a.duration
    if a.name:
        CONFIG["true_name"] = a.name
    if a.sid:
        CONFIG["student_id"] = a.sid
    if a.college:
        CONFIG["college"] = a.college
    if a.school:
        CONFIG["corp_name"] = a.school
    if a.corp_id:
        CONFIG["corp_id"] = a.corp_id

    print("=" * 60)
    print(" 卡尔·马克思杯 · 初赛")
    print("=" * 60)

    print("\n[1/4] 登录 ...")
    u = login()
    if not u:
        return
    show_user(u)

    if a.check:
        print("\n（--check 模式，到此为止，没有动任何数据）")
        return

    print("\n[2/4] 检查参赛信息 ...")
    if not u.get("corp_id") or not u.get("true_name"):
        print("  信息不全，尝试提交 ...")
        if not fill_info():
            print("  填资料失败，检查 CONFIG")
            return
        u = login()
        show_user(u)
    else:
        print("  已填好:", u.get("corp_name"), u.get("college"), u.get("true_name"))

    if a.fill:
        print("\n（--fill 模式，资料已提交，没答题）")
        return

    if not a.run:
        print("\n加上 --run 才会真正答题")
        return

    print("\n[3/4] 开始答题 ...")
    j = call("/question/begin", "POST")
    if j.get("code") != 0:
        print("  begin 失败:", json.dumps(j, ensure_ascii=False)[:300])
        return
    q = j["data"]
    total = q.get("all_num") or 80
    left = q.get("left_time")
    duration = CONFIG["duration"]
    if left:
        duration = min(duration, max(30, int(left) - 5))
    duration = max(duration, CONFIG["min_valid_seconds"])
    print("  总题数 %d，服务端剩余 %s，本次按 %s 走" % (total, fmt(left) if left else "未知", fmt(duration)))

    bank = Bank()
    print("  题库", len(bank.rows), "题")

    t0 = time.time()
    idx = 0
    ok_count = 0
    while q:
        idx += 1
        # 时间控制：把剩余题铺满 duration
        target = duration * (idx - 1) / max(1, total - 1)
        while time.time() - t0 < target:
            rem = target - (time.time() - t0)
            sys.stdout.write("\r      等待中 %s ..." % fmt(rem))
            sys.stdout.flush()
            time.sleep(min(1.0, max(0.05, rem)))
        if idx > 1:
            print("\r" + " " * 30 + "\r", end="")

        if answer_one(q, bank, idx, total):
            ok_count += 1

        nxt = q.get("next_type", q.get("type", 0))
        nj = call("/question/next?type=%s" % nxt)
        if nj.get("code") != 0:
            print("  next 失败:", str(nj.get("message"))[:150])
            break
        q = nj.get("data")
        if not q:
            print("\n  题目取完了")
            break

    used = time.time() - t0
    print("\n[4/4] 交卷 ...")
    ej = call("/question/end?type=0", "POST")
    print("  end 返回:", json.dumps(ej, ensure_ascii=False)[:600])

    print("\n" + "=" * 60)
    print(" 用时 %s（%d 秒）%s" % (fmt(used), used,
                                  "✓ 满足≥10分钟" if used >= CONFIG["min_valid_seconds"] else " ✗ 不足10分钟，无效"))
    print(" 提交成功 %d 题" % ok_count)
    print("=" * 60)
    print("\n去手机上打开潮新闻 → 竞赛入口 → 看成绩 → 截图")


if __name__ == "__main__":
    main()