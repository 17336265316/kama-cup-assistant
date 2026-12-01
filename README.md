# 卡尔·马克思杯助手 v3.3.0

第九届「卡尔·马克思杯」浙江省大学生理论知识竞赛 —— 自动答题客户端 + 本地题库。

> 仅供学习安卓逆向、HTTP 协议分析、WebView 自动化。请自行评估使用风险。

---

## 它能做什么

| 功能 | 说明 |
|---|---|
| **原版界面** | WebView 直接加载官方 H5，一个像素不改 |
| **自动答题** | 注入脚本读题干、查本地题库、点选项、点下一题 |
| **速度可调** | 10~30 分钟滑动调节，实时算交卷时刻 |
| **题目导出** | App 内起 HTTP 服务，电脑浏览器拉取题目 JSON |
| **本地题库** | 6860 题，带答案，乱序选项自动对齐 |
| **离线匹配** | 不联网也能算答案 |

---

## 快速开始

### 1. 拿到你的凭证

潮新闻的会话 ID 是**会话级**的，几小时就过期，所以每次用前都要抓一次。

**手机装 [Reqable](https://reqable.com)**（或 HttpCanary / Charles 都行），开 VPN 模式抓包，然后：

1. 打开潮新闻 App，随便点进一个页面
2. 在抓包列表里找任意一条 `theory.tidenews.com.cn` 或 `app-api.tidenews.com.cn` 的请求
3. 看它的 **请求头**，复制这两个值：

```
X-SESSION-ID : 6b0d113745f2e500011e9f61     ← 填 App 第一个框
T-SESSION-ID : 6b0d113745f2e500011e9f62     ← 填 App 第二个框
```

**两个必须来自同一次抓包的同一个请求**，配对才有效。

### 2. 装 App

```bash
adb install -r 卡马杯助手.apk
```

或者传到手机点安装（需要允许「未知来源」）。

### 3. 绑定

打开 App →「备用 · 配对绑定」→ 两个框都填 →「配对绑定」。

成功会跳转到主页，显示昵称和「题目上传服务 http://192.168.x.x:8080/」。

---

## 编译

### 环境

- JDK 17
- Android SDK：`build-tools;34.0.0` + `platforms;android-34`
- Python 3.8+（打包脚本用）

### 一键编译

```bash
python android/build_apk.py
```

脚本会依次跑：`aapt2 compile` → `aapt2 link` → `javac` → `d8` → 打包 → `zipalign` → `apksigner`。

产物：`out/卡马杯助手.apk`

**不用 Gradle，不用 AndroidX，不用任何第三方库。**

### 目录约定

```
android/
├─ AndroidManifest.xml
├─ res/values/strings.xml
├─ assets/
│  ├─ inject2.js      ← 页面注入脚本
│  └─ bank.json       ← 题库（从 data/tiku.db 导出）
├─ java/cn/kmc/pro/
│  ├─ MainActivity.java     界面 + 答题流程
│  ├─ inject2.js 的宿主       WebView + DOM 注入
│  ├─ Bank.java             题库匹配
│  ├─ Net.java              theory 站客户端
│  ├─ Signature.java        签名 + AES 加密
│  ├─ CxwLogin.java         潮新闻登录（实验性）
│  ├─ MiniHttpServer.java   题目导出服务
│  └─ Store.java            AES 加密的本地配置
└─ build_apk.py
```

---

## 题目导出到电脑

App 启动就在 `0.0.0.0:8080` 起服务，主页显示地址（如 `http://192.168.1.5:8080/`）。

**电脑浏览器打开这个地址** → 看到题目数、下载按钮、实时预览表格。

**或者用脚本自动入库**：

```bash
python python/receive_questions.py --url http://192.168.1.5:8080
```

它会拉取、按题干归一化去重、合并进 `data/tiku.db`。

跨网络就配 frp / natapp / cpolar，见 `题目上传说明.md`。

---

## 题库

`data/tiku.db`（SQLite），6860 题。

表结构：

```sql
CREATE TABLE q(
  id INTEGER PRIMARY KEY,
  cat TEXT,        -- 分类
  q TEXT,          -- 题干原文
  qnorm TEXT,      -- 归一化题干（匹配用）
  ans TEXT,        -- 答案，如 "C" 或 "ABD"
  a TEXT, b TEXT, c TEXT, d TEXT,   -- 四个选项原文
  src TEXT         -- 来源
);
```

**匹配算法**（`python/answer_lib.py` / `android/.../Bank.java`）：

1. 题干归一化（全角转半角、去空白、统一标点）
2. 三级检索：精确 → 子串 → 相似度（difflib / bigram Jaccard）
3. **按选项文本一对一指派**——绝不按字母对答案，因为接口会打乱选项顺序

实测：800 题随机打乱选项，798 正确（99.75%），3.8 ms/题。

---

## 已知限制

| 限制 | 说明 |
|---|---|
| **登录需要抓包** | 会话 ID 几小时过期，没法做成"输入手机号自动登录" |
| **手机号登录不完整** | 滑块能自动过，但 `captcha_verification` 的生成方式没完全还原（见 PROTOCOL.md） |
| **DOM 选择器未真机验证** | 从编译产物反推的，实际页面结构可能微调 |
| **题库覆盖有限** | 官方题池约 1 万题，本地 6860 题 |
| **每天 1 次** | 服务端限制，改不了 |

---

## 协议文档

签名算法、接口清单、答题流程、验证码流程 —— 全在 **[PROTOCOL.md](PROTOCOL.md)**。

---

## 致谢

- 题库来自公开下载的《第九届卡马杯公开下载题库》
- 协议通过逆向 `cn.com.zjol` v8.9.0 与真实抓包还原

## License

MIT