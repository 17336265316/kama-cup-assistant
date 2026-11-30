# -*- coding: utf-8 -*-
"""纯手工编译 APK：aapt2 → javac → d8 → 打包 → zipalign → apksigner"""
import os, sys, subprocess, shutil, zipfile, glob, time

ROOT = r"D:\deep seek\build"
APP = os.path.join(ROOT, "app")
TOOLS = os.path.join(ROOT, "tools")
SDK = os.path.join(TOOLS, "sdk")
JAVA_HOME = os.path.join(TOOLS, "jdk", "zulu17.54.21-ca-jdk17.0.13-win_x64")
BT = os.path.join(SDK, "build-tools", "34.0.0")
AJAR = os.path.join(SDK, "platforms", "android-34", "android.jar")
OUT = os.path.join(ROOT, "out")

JAVAC = os.path.join(JAVA_HOME, "bin", "javac.exe")
JAVA = os.path.join(JAVA_HOME, "bin", "java.exe")
KEYTOOL = os.path.join(JAVA_HOME, "bin", "keytool.exe")
AAPT2 = os.path.join(BT, "aapt2.exe")
D8 = os.path.join(BT, "d8.bat")
ZIPALIGN = os.path.join(BT, "zipalign.exe")
APKSIGNER = os.path.join(BT, "apksigner.bat")

ENV = dict(os.environ, JAVA_HOME=JAVA_HOME, PATH=os.path.join(JAVA_HOME, "bin") + os.pathsep + os.environ.get("PATH", ""))

def run(cmd, cwd=None, timeout=600):
    print("  $", " ".join(cmd[:3]), "..." if len(cmd) > 3 else "")
    r = subprocess.run(cmd, cwd=cwd, env=ENV, capture_output=True, text=True,
                       encoding="utf-8", errors="replace", timeout=timeout)
    if r.returncode != 0:
        print("  !! 退出码", r.returncode)
        print((r.stdout or "")[-2500:])
        print((r.stderr or "")[-2500:])
        return False
    out = (r.stdout or "").strip()
    if out:
        print("  ", out[-800:].replace("\n", "\n   "))
    return True

shutil.rmtree(OUT, ignore_errors=True)
os.makedirs(OUT, exist_ok=True)

# ---------- 0. 准备 assets ----------
assets = os.path.join(APP, "assets")
os.makedirs(assets, exist_ok=True)
bank_src = r"D:\deep seek\kama-cup\apk\app\src\main\assets\bank.json"
if not os.path.exists(os.path.join(assets, "bank.json")):
    shutil.copy(bank_src, os.path.join(assets, "bank.json"))
print("[assets]", ", ".join(os.listdir(assets)))

# ---------- 1. 编译资源 ----------
print("\n[1/6] aapt2 compile")
flat = os.path.join(OUT, "res.flata")
if not run([AAPT2, "compile", "--dir", os.path.join(APP, "res"), "-o", flat]):
    sys.exit(1)

# ---------- 2. link ----------
print("\n[2/6] aapt2 link")
unsigned = os.path.join(OUT, "unsigned.apk")
if not run([AAPT2, "link", "-o", unsigned,
            "-I", AJAR,
            "--manifest", os.path.join(APP, "AndroidManifest.xml"),
            "-R", flat,
            "-A", assets,
            "--auto-add-overlay",
            "--min-sdk-version", "21",
            "--target-sdk-version", "34"]):
    sys.exit(1)

# ---------- 3. javac ----------
print("\n[3/6] javac")
classes = os.path.join(OUT, "classes")
os.makedirs(classes, exist_ok=True)
srcs = glob.glob(os.path.join(APP, "java", "**", "*.java"), recursive=True)
print("  源文件:", len(srcs))
if not run([JAVAC, "-source", "8", "-target", "8", "-encoding", "utf-8",
            "-bootclasspath", AJAR, "-classpath", AJAR,
            "-d", classes] + srcs):
    sys.exit(1)

# ---------- 4. d8 ----------
print("\n[4/6] d8")
dexs = os.path.join(OUT, "dex")
os.makedirs(dexs, exist_ok=True)
class_files = glob.glob(os.path.join(classes, "**", "*.class"), recursive=True)
print("  class 文件:", len(class_files))
if not run([D8, "--lib", AJAR, "--min-api", "21", "--output", dexs] + class_files):
    sys.exit(1)

# ---------- 5. 把 dex 和 assets 塞进 apk ----------
print("\n[5/6] 打包")
final_unsigned = os.path.join(OUT, "packed.apk")
shutil.copy(unsigned, final_unsigned)
with zipfile.ZipFile(final_unsigned, "a", zipfile.ZIP_DEFLATED) as z:
    for f in os.listdir(dexs):
        if f.endswith(".dex"):
            z.write(os.path.join(dexs, f), f)
            print("   +", f, os.path.getsize(os.path.join(dexs, f)) // 1024, "KB")

# ---------- 6. zipalign + 签名 ----------
print("\n[6/6] zipalign + 签名")
aligned = os.path.join(OUT, "aligned.apk")
if not run([ZIPALIGN, "-f", "-p", "4", final_unsigned, aligned]):
    sys.exit(1)

ks = os.path.join(OUT, "debug.keystore")
if not os.path.exists(ks):
    run([KEYTOOL, "-genkeypair", "-keystore", ks, "-storepass", "android",
         "-keypass", "android", "-alias", "kmc", "-keyalg", "RSA",
         "-keysize", "2048", "-validity", "10000",
         "-dname", "CN=KMC, OU=Pro, O=KMC, L=Hangzhou, ST=ZJ, C=CN"])

ok = True
apk = os.path.join(OUT, "卡马杯助手.apk")
for v in ([ "1", "2", "3" ]):
    args = [APKSIGNER, "sign", "--ks", ks, "--ks-pass", "pass:android",
            "--key-pass", "pass:android", "--ks-key-alias", "kmc",
            "--out", apk, aligned]
    if run(args):
        break
else:
    ok = False

if ok and os.path.exists(apk):
    print("\n" + "=" * 60)
    print(" 编译成功")
    print("=" * 60)
    print(" APK :", apk)
    print(" 大小: %.2f MB" % (os.path.getsize(apk) / 1048576))
    run([APKSIGNER, "verify", "--print-certs", apk], timeout=120)
else:
    print("\n编译失败")
    sys.exit(1)