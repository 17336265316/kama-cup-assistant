# -*- coding: utf-8 -*-
"""
题库匹配库：给"题干 + 当前页面的选项"返回应选的字母。

核心问题：答题接口下发的选项顺序和题库里的 A/B/C/D 大概率不一致，
所以绝不能按字母对答案，必须按「选项文本」把题库里的正确选项映射到
接口返回的选项序号/字母上。

用法：
    from answer_lib import Bank
    bank = Bank()                     # 默认读 ../data/tiku.db
    r = bank.solve("（）会议确立了毛泽东在全党的实际领导地位。",
                   ["八七会议", "中共七大", "遵义会议", "党的六届六中全会"])
    print(r)   # -> {'picks': ['C'], 'score': 1.0, ...}  接口里第 3 个选项
"""
import os
import re
import json
import sqlite3
import difflib
import unicodedata

HERE = os.path.dirname(os.path.abspath(__file__))
DEFAULT_DB = os.path.normpath(os.path.join(HERE, "..", "data", "tiku.db"))

_PUNCT = re.compile(r"[\s\u3000\u2002\u2003\u200b\ufeff\u00a0]+")
_ALIAS = {
    "（": "(", "）": ")", "，": ",", "。": ".", "：": ":", "；": ";",
    "？": "?", "！": "!", "、": ",", "“": '"', "”": '"', "‘": "'", "’": "'",
    "《": "<", "》": ">", "…": "...", "—": "-", "－": "-", "％": "%",
}


def norm(s):
    """题干归一化：全角转半角、去空白、统一标点、小写。"""
    if s is None:
        return ""
    s = unicodedata.normalize("NFKC", str(s))
    s = _PUNCT.sub("", s)
    for a, b in _ALIAS.items():
        s = s.replace(a, b)
    return s.strip().lower()


def norm_opt(s):
    """选项归一化：只保留中英文数字，避免标点差异影响比对。"""
    if s is None:
        return ""
    s = unicodedata.normalize("NFKC", str(s))
    s = re.sub(r"[^\w\u4e00-\u9fff]+", "", s)
    return s.lower()


def _pair_picks(letters, texts, ans_texts, floor=0.85):
    """
    把「接口给的选项」和「题库里的正确选项文本」做一对一贪心指派。
    用 相似度 × 长度比 打分，避免「富强民主文明和谐」误配到
    「富强民主文明和谐美丽」这类前缀包含的情况。
    """
    cand = []
    for i, (L, t) in enumerate(zip(letters, texts)):
        nt = norm_opt(t)
        if not nt:
            continue
        for at, al in ans_texts.items():
            if not at:
                continue
            ratio = difflib.SequenceMatcher(None, nt, at).ratio()
            lenratio = min(len(nt), len(at)) / max(len(nt), len(at))
            cand.append((ratio * lenratio, i, al))
    cand.sort(key=lambda x: -x[0])
    used_i, used_al, picks = set(), set(), []
    for s, i, al in cand:
        if s < floor:
            break
        if i in used_i or al in used_al:
            continue
        used_i.add(i)
        used_al.add(al)
        picks.append(letters[i])
    return picks, len(used_al)


class Bank:
    def __init__(self, db_path=DEFAULT_DB, threshold=0.78):
        self.db_path = db_path
        self.threshold = threshold
        self.rows = []
        con = sqlite3.connect(db_path)
        con.row_factory = sqlite3.Row
        for r in con.execute("SELECT id,cat,q,qnorm,ans,a,b,c,d FROM q"):
            self.rows.append(dict(r))
        con.close()
        self.exact = {}
        for r in self.rows:
            self.exact.setdefault(r["qnorm"], r)
        self._norms = [r["qnorm"] for r in self.rows]

    # ---------- 检索 ----------
    def _candidates(self, qn, topn=8):
        """先做包含式粗筛，再用 difflib 精排。"""
        out = []
        # 1) 精确
        if qn in self.exact:
            out.append((1.0, self.exact[qn]))
        # 2) 子串命中（题干被截断时最有用）
        if len(qn) >= 8:
            head, tail = qn[:14], qn[-14:]
            for r in self.rows:
                t = r["qnorm"]
                if head in t or tail in t or (len(t) >= 10 and t[:14] in qn):
                    out.append((0.95, r))
        # 3) difflib 精排
        if not out:
            for i, ratio in self._top_ratios(qn, topn):
                if ratio >= self.threshold:
                    out.append((ratio, self.rows[i]))
        # 去重 + 排序
        seen, res = set(), []
        for s, r in sorted(out, key=lambda x: -x[0]):
            if r["id"] in seen:
                continue
            seen.add(r["id"])
            res.append((s, r))
        return res

    def _top_ratios(self, qn, topn):
        sm = difflib.SequenceMatcher()
        sm.set_seq2(qn)
        scored = []
        for i, t in enumerate(self._norms):
            if abs(len(t) - len(qn)) > max(30, len(qn) * 0.6):
                continue
            sm.set_seq1(t)
            if sm.real_quick_ratio() < self.threshold:
                continue
            if sm.quick_ratio() < self.threshold:
                continue
            scored.append((i, sm.ratio()))
        scored.sort(key=lambda x: -x[1])
        return scored[:topn]

    # ---------- 求解 ----------
    def solve(self, stem, options=None, letter_map=None, threshold=None):
        """
        stem      : 题干文本
        options   : 选项，支持 list[str] 或 dict{'A':..}；顺序即接口里的顺序
        letter_map: 接口选项的字母列表，如 ['A','B','C','D']，默认按 ABCD 推
        letter_map 与 options 一一对应；返回的 picks 用的是这里给的字母。
        """
        threshold = threshold if threshold is not None else self.threshold
        qn = norm(stem)
        if not qn:
            return {"ok": False, "reason": "empty stem", "picks": [], "score": 0.0}

        cands = self._candidates(qn)
        if not cands:
            return {"ok": False, "reason": "no candidate", "picks": [], "score": 0.0}

        if isinstance(options, dict):
            letters = list(options.keys())
            texts = [options[k] for k in letters]
        elif options:
            letters = letter_map or [chr(ord("A") + i) for i in range(len(options))]
            texts = list(options)
        else:
            letters, texts = [], []

        best = None
        for score, r in cands:
            bank_opts = {k: r[k.lower()] for k in "ABCD" if r.get(k.lower())}
            ans_letters = [c for c in r["ans"] if c.isalpha()]
            ans_texts = {norm_opt(bank_opts[c]): c for c in ans_letters if c in bank_opts}

            if texts and ans_texts:
                picks, matched = _pair_picks(letters, texts, ans_texts)
                opt_bonus = min(1.0, matched / max(1, len(ans_texts)))
            else:
                # 没有选项信息时只能按题库字母给，可信度打折
                picks = ans_letters
                opt_bonus = 0.0

            total = score * (0.55 + 0.45 * opt_bonus)
            if best is None or total > best["score"]:
                best = {
                    "ok": True,
                    "picks": sorted(set(picks)),
                    "bank_ans": r["ans"],
                    "score": round(total, 4),
                    "stem_score": round(score, 4),
                    "opt_score": round(opt_bonus, 4),
                    "matched_q": r["q"],
                    "cat": r["cat"],
                    "bank_id": r["id"],
                }
        if best is None:
            return {"ok": False, "reason": "no match", "picks": [], "score": 0.0}
        if best["score"] < threshold:
            best["ok"] = False
            best["reason"] = "low confidence"
        return best


if __name__ == "__main__":
    import sys
    bank = Bank()
    print("题库条数:", len(bank.rows))
    cases = [
        ("（ ）会议确立了毛泽东在全党的实际领导地位。", ["八七会议", "中共七大", "遵义会议", "党的六届六中全会"]),
        ("（ ）会议确立了毛泽东在全党的实际领导地位。", ["遵义会议", "中共七大", "八七会议", "党的六届六中全会"]),  # 乱序
        ("由新民主主义向社会主义转变的必要条件是（ ）。",
         ["社会主义工业化的实现", "社会主义国营经济的领导地位", "中国共产党的政治领导", "马克思主义在思想文化领域中的指导地位"]),
        ("唯物辩证法和形而上学的根本分歧在于是否( )。", ["承认事物是相互联系的"]),
    ]
    for q, opts in cases:
        print("\nQ:", q[:40])
        print("  ", json.dumps(bank.solve(q, opts), ensure_ascii=False))
    if len(sys.argv) > 1:
        print("\n批量自检（前 300 题原样回灌）:")
        ok = bad = 0
        for r in bank.rows[:300]:
            opts = [r["a"], r["b"], r["c"], r["d"]]
            res = bank.solve(r["q"], opts)
            if res["ok"] and "".join(res["picks"]) == r["ans"]:
                ok += 1
            else:
                bad += 1
                if bad <= 5:
                    print("  MISS", r["q"][:40], "期望", r["ans"], "得到", res.get("picks"), res.get("score"))
        print("  hit=%d miss=%d" % (ok, bad))