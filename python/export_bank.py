# -*- coding: utf-8 -*-
"""从 tiku.db 导出 APK 用的精简题库 bank.json（顺便 gzip 一份）。"""
import json, sqlite3, os, gzip, io

DB = r"D:\deep seek\kama-cup\data\tiku.db"
OUT_DIR = r"D:\deep seek\kama-cup\apk\app\src\main\assets"
os.makedirs(OUT_DIR, exist_ok=True)

con = sqlite3.connect(DB)
con.row_factory = sqlite3.Row
rows = []
for r in con.execute("SELECT q, ans, a, b, c, d FROM q"):
    opts = [r["a"] or "", r["b"] or "", r["c"] or "", r["d"] or ""]
    while opts and not opts[-1]:
        opts.pop()
    if len(opts) < 2 or not r["ans"]:
        continue
    rows.append({"q": r["q"], "a": r["ans"], "o": opts})
con.close()

payload = json.dumps(rows, ensure_ascii=False, separators=(",", ":"))
p = os.path.join(OUT_DIR, "bank.json")
open(p, "w", encoding="utf-8").write(payload)
print("bank.json  %d 题  %.2f MB" % (len(rows), len(payload.encode()) / 1048576))

# gzip 版（APK 内更小）
gz = os.path.join(OUT_DIR, "bank.json.gz")
with gzip.open(gz, "wb", compresslevel=9) as f:
    f.write(payload.encode("utf-8"))
print("bank.json.gz  %.2f MB" % (os.path.getsize(gz) / 1048576))