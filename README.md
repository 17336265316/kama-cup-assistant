# 卡马杯助手

第九届「卡尔·马克思杯」浙江省大学生理论知识竞赛 —— 自动答题 Android 客户端。

原版 H5 界面 + 本地题库 + 众包更新。

> 仅供学习安卓逆向、HTTP 协议分析、WebView 自动化。

---

## 它能做什么

| 功能 | 说明 |
|---|---|
| **原版界面** | WebView 直接加载官方 H5，一个像素不改 |
| **自动答题** | 注入脚本读题干、查本地题库、点选项、点下一题 |
| **手机号登录** | 自动过滑块验证码 + 发短信 + 换 accountId，全自动 |
| **速度可调** | 10~30 分钟滑块，实时算交卷时刻 |
| **题目导出** | App 内起 HTTP 服务，电脑浏览器拉取 |
| **题库自动更新** | 启动时比对 sha256，自动下载新版 |

---

## 快速开始

### 编译

**环境**：JDK 17 + Android SDK（`build-tools;34.0.0` + `platforms;android-34`）+ Python 3.8+

```bash
export JAVA_HOME=/path/to/jdk17
export ANDROID_HOME=/path/to/android-sdk
python android/build_apk.py
```

产物：`android/out/卡马杯助手.apk`

不用 Gradle、不用 AndroidX、不用任何第三方库。

### 装

```bash
adb install -r 卡马杯助手.apk
```

### 登录

打开 App → 填手机号 → 点「① 获取验证码」→ 弹出滑块 → 拖到位 → 确认 → 收短信 → 填验证码 → 点「登录并绑定」。

滑块那一步需要手动拖（Java 里没引 OpenCV，纯手写识别不准）。

---

## ⚠️ 上传功能需要你自己配 token

`android/java/cn/kmc/pro/Uploader.java` 里有个占位符：

```java
private static final String OWNER = "YOUR_GITHUB_NAME";
private static final String REPO  = "YOUR_REPO";
private static final String TOKEN = "YOUR_GITHUB_TOKEN_HERE";
```

**换成你自己的**：

1. 建一个仓库放题库（可以私有）
2. 生成 [Fine-grained token](https://github.com/settings/tokens?type=beta)：
   - `Contents` → Read and write
   - `Issues` → Read and write
   - `Workflows` → Read and write
3. 填进 `Uploader.java` 和 `Updater.java`

**不配也能用**，只是不会自动上传和更新题库，用的是 `assets/bank.json` 里的内置版本（6860 题）。

---

## 目录

```
android/
├─ AndroidManifest.xml
├─ res/values/strings.xml
├─ assets/
│  ├─ inject2.js          页面注入脚本（文本识别版）
│  └─ bank.json           内置题库
├─ java/cn/kmc/pro/
│  ├─ MainActivity.java   界面 + JSBridge + 答题流程
│  ├─ Bank.java           题库匹配（归一化 + 三级检索 + 选项配对）
│  ├─ Net.java            theory 站客户端
│  ├─ Signature.java      签名 + AES 加密
│  ├─ CxwLogin.java       潮新闻手机号登录
│  ├─ CxwCaptcha.java     自动过滑块 + 发短信
│  ├─ MiniHttpServer.java 题目导出服务
│  ├─ Uploader.java       众包上传（GitHub Issues）
│  ├─ Updater.java        题库在线更新
│  └─ Store.java          AES 加密的本地配置
└─ build_apk.py           纯手工编译脚本

data/
├─ tiku.db                6860 题（SQLite）
└─ bank.json              导出格式

python/
├─ answer_lib.py          题库匹配（Java 版的孪生实现）
├─ chushi_bot.py          命令行答题
├─ kmc_bot.py             另一套命令行
├─ receive_questions.py   电脑端拉取题目
└─ export_bank.py         db → bank.json

docs/
PROTOCOL.md               ★ 协议文档（最有价值的部分）
README.md
LICENSE
```

---

## 协议文档

**[PROTOCOL.md](PROTOCOL.md)** 记录了全部逆向结果：

| 内容 | 说明 |
|---|---|
| theory 站签名 | `sha256(rid && ts && "YH?362&4>9k")` |
| 潮新闻签名 | `sha256(encodedPath && sid && rid && ts && "cK1!dJ0&aA0")` |
| 答题流程 | begin / result / next / end，含返回结构 |
| 错题本机制 | 拿官方正确答案的唯一途径 |
| 手机号加密 | AES/CBC，key+iv 完整还原 |
| 登录四步 | captcha → check → send_code → security_code_auth |
| 滑块三个坑 | double 序列化 / `---` 分隔符 / 用明文 JSON |
| 错误码表 | 80004 / 80005 / 200002 / 200003 / 52012 / 10400 / 30300 |

**拿着这份文档，不看代码也能把整个协议重写一遍。**

---

## 已知限制

| 限制 | 说明 |
|---|---|
| 滑块要手动拖 | 纯 Java 实现的图像识别准确率不够，拖一次 5 秒 |
| DOM 选择器 | 用文本特征识别，页面大改时可能要调 |
| 题库覆盖 | 内置 6860 题，官方题池约 1 万 |
| 每天 1 次 | 服务端限制 |

## License

MIT