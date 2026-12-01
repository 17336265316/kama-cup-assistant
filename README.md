# 卡马杯助手

第九届「卡尔·马克思杯」浙江省大学生理论知识竞赛 —— 自动答题 Android 客户端。

**原版 H5 界面 · 本地题库匹配 · 自动点击 · 答案兜底 · 众包更新**

[![Release](https://img.shields.io/github/v/release/17336265316/kama-cup-assistant)](https://github.com/17336265316/kama-cup-assistant/releases)
[![License](https://img.shields.io/github/license/17336265316/kama-cup-assistant)](LICENSE)

> 仅供学习安卓逆向、HTTP 协议分析、WebView 自动化。请自行评估使用风险。

---

## 核心特性

### 🎯 原版界面，一个像素不改

WebView 直接加载官方 H5（`theory.tidenews.com.cn`），注入脚本在下面完成识别和点击。你看到的就是官方页面，截图交作业不会穿帮。

### 🧠 文本特征识别，不依赖类名

不写死 `.question-text`、`.options .option` 这类选择器（那些从编译产物反推，跟实际 DOM 对不上），改成基于**文本特征**定位：

| 元素 | 识别方式 |
|---|---|
| 题干 | 页面里最长的、含 `（）` / `？` / `。` 的文本块 |
| 选项 | 匹配 `/^([A-D])[.．、]\s*(.+)$/` 的文本行 |
| 点击目标 | 文本正好是 `A`/`B`/`C`/`D` 的可点元素 |
| 下一题 | 文本是「下一题」「提交答案」「交卷」「完成」 |

页面改版也不容易挂。

### 🛡️ 答案浮层（双重保险）

自动点击后右上角常驻显示状态：

| 显示 | 颜色 | 含义 |
|---|---|---|
| `✓ 已自动选 B` | 🟢 绿框绿字 | 点击生效，无需操作 |
| `⚠ 请手动选：B` | 🔴 红框黄字 | 点不到，自己点 |
| `✗ 认不出这道题` | ⚫ 灰框灰字 | 题干读不到 |

多选题显示多个字母，如 `⚠ 请手动选：ACD`。

**判断依据是点击前后 DOM 快照对比**，不是"有没有点到元素"——因为 `div.click()` 不抛异常但界面毫无变化，只看返回值会假成功。

### 📱 手机号验证码登录

不需要抓包，填手机号 → 自动过滑块 → 收短信 → 填码 → 进主页。

滑块需要**手动拖一次**（5 秒），因为纯 Java 实现的图像识别准确率不够。拖到位后，AES 加密、token 拼接、check、发短信全自动。

### 📚 6860 题本地题库

`data/tiku.db`（SQLite），三级匹配：

1. 题干归一化（全角转半角、去空白、统一标点）
2. 精确 → 子串 → 相似度（bigram Jaccard）
3. **按选项文本一对一指派**，绝不按字母对答案（接口会打乱选项顺序）

实测：800 题随机打乱选项，798 正确（99.75%），3.8 ms/题。

### 🔄 众包更新

答完一场静默上传到你的 GitHub 仓库，Actions 自动合并去重，每天构建新题库，所有用户下次启动自动更新。

---

## 快速开始

### 用现成 APK

到 [Releases](https://github.com/17336265316/kama-cup-assistant/releases) 下载最新版。

> ⚠️ Release 里是**干净版**，`Uploader.java` 里是占位符，不会自动上传题目、不会自动更新题库。想启用众包功能需要自己配 token（见下文）。

### 自己编译

**环境**：

| 依赖 | 版本 |
|---|---|
| JDK | 17 |
| Android SDK | `build-tools;34.0.0` + `platforms;android-34` |
| Python | 3.8+ |

```bash
export JAVA_HOME=/path/to/jdk17
export ANDROID_HOME=/path/to/android-sdk

cd android
python build_apk.py
```

产物：`android/out/卡马杯助手.apk`

**不用 Gradle、不用 AndroidX、不用任何第三方库。** 脚本直接调 `aapt2` → `javac` → `d8` → `zipalign` → `apksigner`。

### 装

```bash
adb install -r 卡马杯助手.apk
```

或者传到手机点安装（需要允许「未知来源」）。

---

## 配置众包功能（可选）

不开也能用，只是用内置题库、不参与贡献。

### 1. 建题库仓库

新建一个仓库（**建议私有**），把 `data/` 和 `scripts/` 以及 `.github/workflows/` 推上去。

### 2. 生成 token

[Fine-grained token](https://github.com/settings/tokens?type=beta)，只选那个题库仓库：

```
Contents    → Read and write     ← 上传题库
Issues      → Read and write     ← 提交贡献
Workflows   → Read and write     ← 推 .github 目录时需要
```

**不要**给 `Administration`。

### 3. 改三处

**`Uploader.java`**

```java
private static final String OWNER = "你的用户名";
private static final String REPO  = "你的题库仓库名";
private static final String TOKEN = "github_pat_xxxxx";
```

**`Updater.java`**

```java
private static final String API =
    "https://api.github.com/repos/你的用户名/你的仓库名/contents/data/";
```

### 4. 开 Actions 权限

题库仓库 → Settings → Actions → General → **Read and write permissions** → Save

不开的话，Actions 合并完题库推不回去。

---

## 仿真测试

**改了注入脚本后先在浏览器里验证，不要靠推理打包。** 这个项目在 v3.3~v3.6 栽过一次——注释里一个 `*/` 让整个脚本语法错误，五个版本都没跑起来，用户看到的一直是「等题目渲染」。

```bash
cd sim
python -m http.server 8899
```

浏览器打开：

| 地址 | 场景 | 预期 |
|---|---|---|
| `http://127.0.0.1:8899/index.html` | 按钮可点 | 🟢 `✓ 已自动选 B` |
| `http://127.0.0.1:8899/nobtn.html` | 按钮是 `<div>` 不可点 | 🔴 `⚠ 请手动选：B` |

页面底部黑条实时打印脚本动作，包括 DOM 诊断：

```
[inject] v2 就绪，等页面渲染…
[solve]  题干= "三个代表"重要思想反映了当代世界和中国…
[click]  B
[inject] 第 1/80 题 → B（尝试1个，生效 是）
[inject] → 下一题

=== 页面诊断 ===
题干: 1.“三个代表”重要思想反映了…  选项数: 5  按钮: A,B,C,D  下一题: 有
```

---

## 目录

```
android/
├─ AndroidManifest.xml
├─ res/values/strings.xml
├─ assets/
│  ├─ inject2.js          页面注入脚本（文本识别 + 双重保险）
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
├─ answer_lib.py          题库匹配（Java 版孪生实现）
├─ chushi_bot.py          命令行答题
├─ kmc_bot.py             另一套命令行
├─ receive_questions.py   电脑端拉取题目
└─ export_bank.py         db → bank.json

sim/
├─ index.html             仿真页（按钮可点）
└─ nobtn.html             仿真页（按钮不可点）

docs/
PROTOCOL.md               ★ 协议文档（最有价值的部分）
CHANGELOG.md              更新日志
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

## FAQ

**Q: 装上之后答题页不动，一直显示「等题目渲染」？**

A: 看底部黑条。按 v3.7 的逻辑应该会显示诊断信息。如果连 `[inject] v2 就绪` 都没有，说明脚本没加载。

**Q: 右上角显示「⚠ 请手动选：B」，但我不点会怎样？**

A: 不会自动提交。你需要自己点 B 再点下一题。红色出现说明页面结构和预期不符，可以把当时的截图提个 issue。

**Q: 手机号登录卡在滑块？**

A: 滑块需要手动拖到缺口位置。如果拖了还失败，说明缺口找错了位置，重新点「获取验证码」换一张图。

**Q: 题库什么时候更新？**

A: 每天凌晨 2 点（北京时间）Actions 构建一次。App 启动时比对 sha256，不一致就下载。

**Q: 会不会被检测到？**

A: 服务端能看到答题时间、题目顺序、答案正确率。速度设在 10 分钟以上（规则要求），答案正确率别 100%（题库覆盖 6860/约 1 万），看起来就像真人。

---

## 已知限制

| 限制 | 说明 |
|---|---|
| 滑块要手动拖 | 纯 Java 图像识别准确率不足，拖一次 5 秒 |
| 题库覆盖 | 内置 6860 题，官方题池约 1 万 |
| 每天 1 次 | 服务端限制，改不了 |
| 登录凭证时效 | 会话 ID 几小时过期，但手机号登录可以随时重新拿 |

## License

[MIT](LICENSE)