# -*- coding: utf-8 -*-
"""纯手工编译 APK：aapt2 -> javac -> d8 -> 打包 -> zipalign -> apksigner

不需要 Gradle / AndroidX / 任何第三方库。

环境变量（有就用，没有就找同级 ./tools 目录）：
    JAVA_HOME            JDK 17 根目录
    ANDROID_HOME         Android SDK 根目录
    ANDROID_BUILD_TOOLS  build-tools 版本，默认 34.0.0

用法：
    python build_apk.py
    产物：./out/卡马杯助手.apk
"""
import glob
import os
import shutil
import subprocess
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
APP = HERE
OUT = os.path.join(HERE, "out")

# ---- 定位工具链 ----
SDK = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") \
      or os.path.join(HERE, "tools", "sdk")
JAVA_HOME = os.environ.get("JAVA_HOME") or os.path.join(HERE, "tools", "jdk")
BT_VER = os.environ.get("ANDROID_BUILD_TOOLS", "34.0.0")
BT = os.path.join(SDK, "build-tools", BT_VER)
AJAR = os.path.join(SDK, "platforms", "android-34", "android.jar")

EXT = ".exe" if os.name == "nt" else ""
JAVAC = os.path.join(JAVA_HOME, "bin", "javac" + EXT)
KEYTOOL = os.path.join(JAVA_HOME, "bin", "keytool" + EXT)
AAPT2 = os.path.join(BT, "aapt2" + EXT)
D8 = os.path.join(BT, "d8" + (".bat" if os.name == "nt" else ""))
ZIPALIGN = os.path.join(BT, "zipalign" + EXT)
APKSIGNER = os.path.join(BT, "apksigner" + (".bat" if os.name == "nt" else ""))

ENV = dict(os.environ, JAVA_HOME=JAVA_HOME,
           PATH=os.path.join(JAVA_HOME, "bin") + os.pathsep + os.environ.get("PATH", ""))

for name, path in [("javac", JAVAC), ("aapt2", AAPT2), ("d8", D8),
                   ("zipalign", ZIPALIGN), ("apksigner", APKSIGNER),
                   ("android.jar", AJAR)]:
    if not os.path.exists(path):
        sys.exit("找不到 %s：%s\n\n设置 JAVA_HOME / ANDROID_HOME 环境变量，"
                 "或者把 SDK 放到 %s" % (name, path, os.path.join(HERE, "tools")))


def run(cmd, cwd=None, timeout=600):
    print("  $", " ".join(cmd[:2]), "...")
    r = subprocess.run(cmd, cwd=cwd, env=ENV, capture_output=True,
                       text=True, encoding="utf-8", errors="replace", timeout=timeout)
    if r.returncode != 0:
        print("  !! 退出码", r.returncode)
        print((r.stdout or "")[-2000:])
        print((r.stderr or "")[-2000:])
        return False
    out = (r.stdout or "").strip()
    if out:
        print("  ", out[-500:].replace("\n", "\n   "))
    return True


shutil.rmtree(OUT, ignore_errors=True)
os.makedirs(OUT, exist_ok=True)

# ---------- 0. assets ----------
assets = os.path.join(APP, "assets")
os.makedirs(assets, exist_ok=True)
if not os.path.exists(os.path.join(assets, "bank.json")):
    # 找仓库里的题库
    for cand in [os.path.join(HERE, "..", "data", "bank.json"),
                 os.path.join(HERE, "..", "data", "tiku.db")]:
        if os.path.exists(cand) and cand.endswith("bank.json"):
            shutil.copy(cand, os.path.join(assets, "bank.json"))
            break
    else:
        sys.exit("assets/bank.json 不存在，请先运行 python ../python/export_bank.py")
print("[assets]", ", ".join(sorted(os.listdir(assets))))

# ---------- 1. 资源 ----------
print("\n[1/5] aapt2 compile")
flat = os.path.join(OUT, "res.flata")
if not run([AAPT2, "compile", "--dir", os.path.join(APP, "res"), "-o", flat]):
    sys.exit(1)

print("\n[2/5] aapt2 link")
unsigned = os.path.join(OUT, "unsigned.apk")
if not run([AAPT2, "link", "-o", unsigned,
            "-I", AJAR,
            "--manifest", os.path.join(APP, "AndroidManifest.xml"),
            "-A", assets,
            "--java", os.path.join(OUT, "gen"),
            flat]):
    sys.exit(1)

# ---------- 2. java ----------
print("\n[3/5] javac")
srcs = glob.glob(os.path.join(APP, "java", "**", "*.java"), recursive=True)
gens = glob.glob(os.path.join(OUT, "gen", "**", "*.java"), recursive=True)
print("  源文件:", len(srcs) + len(gens))
classes = os.path.join(OUT, "classes")
os.makedirs(classes, exist_ok=True)
if not run([JAVAC, "-source", "8", "-target", "8", "-encoding", "utf-8",
            "-bootclasspath", AJAR, "-classpath", AJAR,
            "-d", classes] + srcs + gens):
    sys.exit(1)

# ---------- 3. dex ----------
print("\n[4/5] d8")
obj = []
for root, _, files in os.walk(classes):
    for f in files:
        if f.endswith(".class"):
            obj.append(os.path.join(root, f))
print("  class 文件:", len(obj))
dexs = os.path.join(OUT, "dex")
os.makedirs(dexs, exist_ok=True)
if not run([D8, "--lib", AJAR, "--min-api", "21", "--output", dexs] + obj):
    sys.exit(1)

# ---------- 4. 打包 ----------
print("\n[5/5] 打包 + 签名")
packed = os.path.join(OUT, "packed.apk")
shutil.copy(unsigned, packed)
import zipfile
with zipfile.ZipFile(packed, "a", zipfile.ZIP_DEFLATED) as z:
    for f in os.listdir(dexs):
        if f.endswith(".dex"):
            z.write(os.path.join(dexs, f), f)
            print("   +", f, os.path.getsize(os.path.join(dexs, f)) // 1024, "KB")

aligned = os.path.join(OUT, "aligned.apk")
if not run([ZIPALIGN, "-f", "-p", "4", packed, aligned]):
    sys.exit(1)

ks = os.path.join(OUT, "debug.keystore")
if not os.path.exists(ks):
    run([KEYTOOL, "-genkeypair", "-keystore", ks, "-alias", "kmc",
         "-keyalg", "RSA", "-keysize", "2048", "-validity", "10950",
         "-storepass", "kmc123456", "-keypass", "kmc123456",
         "-dname", "CN=KMC, OU=Pro, O=KMC, L=Hangzhou, ST=ZJ, C=CN"])

apk = os.path.join(OUT, "卡马杯助手.apk")
if not run([APKSIGNER, "sign", "--ks", ks, "--ks-pass", "pass:kmc123456",
            "--key-pass", "pass:kmc123456", "--out", apk, aligned]):
    sys.exit(1)

print("\n" + "=" * 60)
print(" 编译成功")
print("=" * 60)
print(" APK :", apk)
print(" 大小:", "%.2f MB" % (os.path.getsize(apk) / 1048576))
run([APKSIGNER, "verify", "--print-certs", apk])