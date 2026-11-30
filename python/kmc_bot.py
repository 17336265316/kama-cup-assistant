# -*- coding: utf-8 -*-
"""
「卡尔·马克思杯」自动答题 —— 成品

活动规则（front-end rules-DFMoLKPX.js，实测）：
    questionTypes  : 2 单选 + 2 多选 + 1 判断  = 共 5 题
    questionScore  : 每题 20 分，满分 100
    lotteryThreshold: 60 分可抽奖
    quizDurationSeconds: 600    ← 答题时限 10 分钟（这是上限）
    dailyBaseAttempts : 1       ← 每天基础 1 次

接口（实测）：
    GET  {base}/tmmobile/api/karlMarxAnswer/init
    POST {base}/tmmobile/api/karlMarxAnswer/join            {activityId:136}
    POST {base}/tmmobile/tmFront/quizActivity/toAnswer      {quizActivityId,quizSessionId,questionId,answerArr,endStatus}
    GET  {base}/tmmobile/api/karlMarxAnswer/complete

鉴权：三个请求头 accountId / sessionId / mobile，无签名。

用法：
    python kmc_bot.py --from-har 抓包.har --check     # 只看剩余次数（不消耗）
    python kmc_bot.py --from-har 抓包.har --run       # 真答
    python kmc_bot.py --from-har 抓包.har --run --duration 598
"""
import argparse
import json
import os
import random
import sys
import time

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.normpath(os.path.join(HERE, ".."))
sys.path.insert(0, HERE)

from answer_lib import Bank  # noqa: E402

CONFIG = {
    "base": "https://qy.tidenews.com.cn",
    "prefix": "/tmmobile/api/karlMarxAnswer",
    "submit": "/tmmobile/tmFront/quizActivity/toAnswer",
    "quiz_activity_id": 136,   # 体验赛=136；初赛的数字要抓包确认，用 --activity 覆盖

    # 速度预设（秒）。初赛规则：用时 <10 分钟 = 成绩无效，所以下限死卡 630
    "speeds": {
        "fast":   (60, 0),      # 体验赛用，不用管 10 分钟限制
        "normal": (720, 630),   # 初赛推荐：12 分钟，稳稳超过 10 分钟底线
        "slow":   (1200, 630),  # 初赛保守：20 分钟
    },
    "default_speed": "normal",
    "safety": 3,               # 距服务端时限至少留几秒
}

# 初赛硬规则（来自活动页截图）：用时不足 10 分钟或分数低于 30 分 → 成绩无效
MIN_VALID_SECONDS = 630        # 10分30秒，比 "10分钟" 多留 30 秒余量
MIN_VALID_SCORE = 30

AUTH = {"accountId": "", "sessionId": "", "mobile": "", "ua": ""}

UA_DEFAULT = ("Mozilla/5.0 (Linux; Android 14; wv) AppleWebKit/537.36 (KHTML, like Gecko) "
              "Version/4.0 Chrome/120.0 Mobile Safari/537.36; zjolapp; 8.9.0")


# ---------------- 工具 ----------------
def to_ms(v):
    if v in (None, "", 0):
        return 0
    try:
        n = float(v)
        if n > 0:
            return n * 1000 if n < 1e12 else n
    except (TypeError, ValueError):
        pass
    s = str(v).replace("/", "-").replace("T", " ").split(".")[0]
    for fmt in ("%Y-%m-%d %H:%M:%S", "%Y-%m-%d %H:%M", "%Y-%m-%d"):
        try:
            return time.mktime(time.strptime(s, fmt)) * 1000
        except ValueError:
            continue
    return 0


def load_from_har(path):
    har = json.load(open(path, encoding="utf-8", errors="replace"))
    entries = har["log"]["entries"]
    best = None
    for e in entries:
        hs = {h["name"].lower(): h["value"] for h in e["request"]["headers"]}
        if hs.get("accountid") and hs.get("sessionid") and hs.get("mobile"):
            if "karlMarxAnswer" in e["request"]["url"]:
                best = hs
                break
            best = best or hs
    if not best:
        sys.exit("HAR 里没找到 accountId / sessionId / mobile，换一个抓包文件")
    AUTH["accountId"] = best["accountid"]
    AUTH["sessionId"] = best["sessionid"]
    AUTH["mobile"] = best["mobile"]
    AUTH["ua"] = best.get("user-agent", UA_DEFAULT)
    print("[HAR] accountId =", AUTH["accountId"])
    print("[HAR] sessionId =", AUTH["sessionId"])
    print("[HAR] mobile    =", AUTH["mobile"][:3] + "****" + AUTH["mobile"][-4:])


def make_session():
    try:
        import requests
    except ImportError:
        sys.exit("缺少 requests：\n    python -m pip install --user requests")
    s = requests.Session()
    s.headers.update({
        "accountId": AUTH["accountId"],
        "sessionId": AUTH["sessionId"],
        "mobile": AUTH["mobile"],
        "Origin": "https://h5.tidenews.com.cn",
        "Referer": "https://h5.tidenews.com.cn/",
        "X-Requested-With": "cn.com.zjol",
        "Accept": "application/json, text/plain, */*",
        "Content-Type": "application/json;charset=UTF-8",
        "User-Agent": AUTH["ua"] or UA_DEFAULT,
    })
    return s


def _identity():
    """三个身份字段：不止放 header，body 里也必须带一份（实测如此）"""
    return {
        "accountId": AUTH["accountId"],
        "sessionId": AUTH["sessionId"],
        "mobile": AUTH["mobile"],
    }


def call(sess, method, path, body=None, absolute=False):
    url = CONFIG["base"] + (path if absolute else CONFIG["prefix"] + path)
    kw = {"timeout": 25, "verify": False}
    if body is not None:
        kw["data"] = json.dumps(body, ensure_ascii=False).encode()
    r = sess.request(method, url, **kw)
    try:
        return r.status_code, r.json()
    except Exception:
        return r.status_code, r.text[:600]


def parse_paper(resp):
    d = (resp or {}).get("data") or {}
    root = d.get("joinRespList") or d
    meta = {
        "sessionId": d.get("quizSessionId") or d.get("recordId") or d.get("sessionId") or "",
        "recordId": d.get("recordId") or "",
        "startTime": d.get("startTime"),
        "endTime": d.get("endTime"),
        "durationSeconds": d.get("durationSeconds"),
    }
    out = []

    def push(arr, def_type):
        for raw in (arr or []):
            t = raw.get("type")
            # 实测：0=单选 1=多选 2=判断；注意 0 是 falsy，不能写成 `t or def_type`
            if t in (1, "1"):
                typ = "multiple"
            elif t in (2, "2"):
                typ = "judge"
            elif t in (0, "0"):
                typ = "single"
            else:
                typ = def_type
            opts = []
            for i, o in enumerate(raw.get("optionList") or raw.get("options") or []):
                if isinstance(o, dict):
                    opts.append({
                        "code": str(o.get("optionCode") or o.get("code") or chr(65 + i)),
                        "text": str(o.get("optionContent") or o.get("content") or o.get("text") or ""),
                    })
                else:
                    opts.append({"code": chr(65 + i), "text": str(o)})
            out.append({
                "id": raw.get("id", raw.get("questionId")),
                "type": typ,
                "stem": raw.get("content") or raw.get("title") or "",
                "options": opts,
            })

    push(root.get("questionList1"), "single")
    push(root.get("questionList2"), "multiple")
    push(root.get("questionList3"), "judge")
    return out, meta


def solve_one(q, bank):
    codes = [o["code"] for o in q["options"]]
    texts = [o["text"] for o in q["options"]]
    if not codes:
        return {"ok": False, "picks": [], "score": 0}
    if q["type"] == "judge" and len(texts) == 2:
        r = bank.solve(q["stem"], texts, letter_map=codes)
        if r.get("ok") and r.get("picks"):
            return r
        guess = codes[0]
        for o in q["options"]:
            if o["text"].strip() in ("正确", "对", "是", "√", "A", "true"):
                guess = o["code"]
                break
        return {"ok": False, "picks": [guess], "score": 0.0, "reason": "判断题兜底"}
    return bank.solve(q["stem"], texts, letter_map=codes)


def fmt(sec):
    sec = max(0, int(sec))
    return "%02d:%02d" % (sec // 60, sec % 60)


# ---------------- 主流程 ----------------
def main():
    ap = argparse.ArgumentParser(description="卡尔·马克思杯 自动答题")
    ap.add_argument("--from-har", required=True, help="抓包 HAR 路径")
    ap.add_argument("--check", action="store_true", help="只看剩余次数，不消耗")
    ap.add_argument("--run", action="store_true", help="真答")
    ap.add_argument("--speed", choices=["fast", "normal", "slow"], default=None,
                    help="节奏：fast=60秒(体验赛) / normal=12分钟(初赛推荐) / slow=20分钟")
    ap.add_argument("--duration", type=int, default=None,
                    help="直接指定总时长（秒），优先级最高")
    ap.add_argument("--activity", type=int, default=None,
                    help="quizActivityId，默认 136（体验赛）；初赛的数字抓包后填这里")
    ap.add_argument("--min-score", type=int, default=MIN_VALID_SCORE,
                    help="低于这个分就提示成绩无效，默认 30")
    a = ap.parse_args()

    if a.activity:
        CONFIG["quiz_activity_id"] = a.activity

    # ---- 时长：三档优先级 duration > speed > 默认 ----
    speed_name = a.speed or CONFIG["default_speed"]
    target, floor = CONFIG["speeds"][speed_name]
    if a.duration:
        target = a.duration
        floor = 0 if a.speed is None and a.duration < MIN_VALID_SECONDS else floor

    load_from_har(a.from_har)
    sess = make_session()
    bank = Bank()

    print("\n" + "=" * 56)
    st, init = call(sess, "GET", "/init")
    print("[init] HTTP", st)
    if not isinstance(init, dict):
        print(init)
        return
    d = init.get("data") or {}
    left = d.get("remainingAttempts")
    print("  剩余次数 :", left)
    print("  总次数   :", d.get("totalAttempts"))
    print("  历史得分 :", d.get("score"))
    print("  抽奖 ID  :", d.get("lotteryId"))
    print("=" * 56)

    if init.get("code") != 200:
        print("init 失败：", init.get("message"))
        return
    if left == 0:
        print("\n今天的次数用完了，明天再来。")
        return
    if a.check or not a.run:
        print("\n加 --run 开始答题（会用掉一次机会）")
        return

    print("\n[join] 发卷 ...")
    st, join = call(sess, "POST", "/join",
                    dict(_identity(), quizActivityId=CONFIG["quiz_activity_id"]))
    if not (isinstance(join, dict) and join.get("code") == 200):
        print("join 失败：", json.dumps(join, ensure_ascii=False)[:600])
        return
    qs, meta = parse_paper(join)
    print("[join] 拿到 %d 道题  session=%s" % (len(qs), meta["sessionId"]))
    if not qs:
        print("解析不到题目，原始响应：")
        print(json.dumps(join, ensure_ascii=False)[:1500])
        return

    # ---- 时长 ----
    limit = 0
    if meta.get("durationSeconds"):
        limit = int(meta["durationSeconds"])
    st_ms, et_ms = to_ms(meta.get("startTime")), to_ms(meta.get("endTime"))
    if not limit and st_ms and et_ms and et_ms > st_ms:
        limit = int((et_ms - st_ms) / 1000)

    duration = max(target, floor)
    if limit:
        duration = min(duration, limit - CONFIG["safety"])

    print("  服务端时限 : %s" % (fmt(limit) if limit else "未返回"))
    print("  节奏预设   : %s（目标 %s / 下限 %s）" % (speed_name, fmt(target), fmt(floor) if floor else "无"))
    tag = ""
    if duration >= MIN_VALID_SECONDS:
        tag = "  ≥10分钟 ✓ 成绩有效"
    elif floor:
        tag = "  !! 低于10分钟，初赛会判无效"
    print("  本次用时   : %s（%d 秒）%s" % (fmt(duration), duration, tag))
    if limit and limit - CONFIG["safety"] < MIN_VALID_SECONDS:
        print("  !! 警告：服务端时限只有 %s，比「10分钟有效线」还短" % fmt(limit))

    n = len(qs)
    # 每题的目标时刻（秒）：第 i 题在 duration * i/(n-1) 时提交
    targets = [duration * i / max(1, n - 1) for i in range(n)] if n > 1 else [0]

    print("\n" + "=" * 56)
    print("开始答题，中途别关窗口（Ctrl+C 可中止，但那样就白答了）")
    print("=" * 56 + "\n")

    t0 = time.time()
    results = []
    for i, q in enumerate(qs):
        # 等到目标时刻
        while True:
            elapsed = time.time() - t0
            if elapsed >= targets[i]:
                break
            left_s = targets[i] - elapsed
            sys.stdout.write("\r  第 %d/%d 题就绪，%s 后提交 ..." % (i + 1, n, fmt(left_s)))
            sys.stdout.flush()
            time.sleep(min(1.0, max(0.1, left_s)))

        r = solve_one(q, bank)
        picks = r.get("picks") or []
        if not picks:
            picks = [q["options"][0]["code"]]
        is_last = (i == n - 1)

        print("\n\n%2d. [%s] %s" % (i + 1, q["type"], q["stem"][:64]))
        for o in q["options"]:
            print("      %s %s. %s" % ("★" if o["code"] in picks else " ", o["code"], o["text"][:52]))
        print("      → %s  (匹配度 %.2f%s)" % (
            picks, r.get("score", 0), "" if r.get("ok") else "，兜底"))

        # 实测 body：三个身份字段 + quizActivityId + questionId + answerArr + endStatus
        body = dict(_identity(),
                    quizActivityId=CONFIG["quiz_activity_id"],
                    questionId=q["id"],
                    answerArr=picks,
                    endStatus=1 if is_last else 0)

        t_submit = time.time() - t0
        st, res = call(sess, "POST", CONFIG["submit"], body, absolute=True)
        ok = isinstance(res, dict) and res.get("code") == 200
        print("      提交 t=%.0fs → HTTP %s  %s" % (
            t_submit, st, "OK" if ok else str(res)[:200]))

        # 服务端会把正确答案回显在 answerArr 里（实测），拿它校准
        dd = (res or {}).get("data") or {}
        if isinstance(dd, dict):
            truth = dd.get("answerArr")
            if truth:
                same = (sorted(truth) == sorted(picks))
                print("      服务端答案 %s  %s" % (truth, "✓ 对了" if same else "✗ 错了"))
            if dd.get("result"):
                print("      累计答对:", dd["result"].get("rightNum"))
            if dd.get("quizRecordId"):
                meta["recordId"] = str(dd["quizRecordId"])
            # 交卷时服务端会把整卷答案吐出来
            if dd.get("answerList"):
                print("\n      ── 服务端交卷回传的整卷答案 ──")
                for it in dd["answerList"]:
                    print("        sort=%s  questionId=%s  answer=%s"
                          % (it.get("sort"), it.get("questionId"), it.get("answer")))
                results_answerlist = dd["answerList"]
                json.dump(results_answerlist,
                          open(os.path.join(ROOT, "capture", "answerlist_%s.json"
                                            % time.strftime("%Y%m%d_%H%M%S")), "w",
                               encoding="utf-8"), ensure_ascii=False, indent=1)

        results.append({"q": q, "picks": picks, "res": res, "ok": ok, "t": t_submit})

        if isinstance(res, dict) and res.get("code") not in (200, None):
            print("\n  ！！服务端拒绝，原因：", res.get("message"))
            print("  后面的题不再提交。")
            break

    used = time.time() - t0
    print("\n" + "=" * 56)
    print("答题结束，实际用时 %s" % fmt(used))
    print("=" * 56)

    print("\n[complete] 拉成绩 ...")
    st, comp = call(sess, "GET", "/complete")
    print(json.dumps(comp, ensure_ascii=False, indent=1)[:1500])

    # ---- 有效性校验 ----
    score = None
    if isinstance(comp, dict):
        d = comp.get("data")
        if isinstance(d, (int, float)):
            score = d
        elif isinstance(d, dict):
            score = d.get("score") or d.get("totalScore")
    print("\n" + "-" * 56)
    print("用时 : %s（%d 秒）%s" % (fmt(used), used, "✓" if used >= MIN_VALID_SECONDS else " ✗ 低于10分钟"))
    if score is not None:
        print("分数 : %s / 100  %s" % (score, "✓" if float(score) >= a.min_score else " ✗ 低于30分"))
    verdict = (used >= MIN_VALID_SECONDS) and (score is None or float(score) >= a.min_score)
    print("判定 :", "本次成绩有效，可以去截图了" if verdict else "本次可能被判无效")
    print("-" * 56)

    out = os.path.join(ROOT, "capture", "kmc_run_%s.json" % time.strftime("%Y%m%d_%H%M%S"))
    os.makedirs(os.path.dirname(out), exist_ok=True)
    json.dump({"meta": meta, "results": [
        {"stem": x["q"]["stem"], "type": x["q"]["type"], "picks": x["picks"],
         "t": x["t"], "ok": x["ok"]} for x in results]},
        open(out, "w", encoding="utf-8"), ensure_ascii=False, indent=1)
    print("\n记录已存:", out)
    print("\n现在去手机上打开潮新闻 → 进活动页 → 成绩就在那儿 → 截图")


if __name__ == "__main__":
    main()