# 协议文档

逆向自 `cn.com.zjol` v8.9.0（潮新闻）与真实抓包。所有签名算法均用真实样本验证通过。

---

## 一、两套签名

这个比赛涉及**两个后端**，签名机制不同：

| 后端 | 域名 | 用途 | 盐 |
|---|---|---|---|
| theory | `theory.tidenews.com.cn` | 答题主流程 | `YH?362&4>9k` |
| 潮新闻 | `app-api.tidenews.com.cn` | 账号体系 | `cK1!dJ0&aA0` |

### 1.1 theory 站签名

```python
import hashlib, uuid, time

SALT = "YH?362&4>9k"

def sign(rid, ts):
    return hashlib.sha256(f"{rid}&&{ts}&&{SALT}".encode()).hexdigest()

rid = str(uuid.uuid4())          # X-REQUEST-ID
ts  = str(int(time.time() * 1000))  # X-TIMESTAMP
```

请求头：

```
X-REQUEST-ID : <uuid>
X-TIMESTAMP  : <毫秒时间戳>
X-SIGNATURE  : <sha256 小写 hex>
X-SESSION-ID : <登录后拿到的 session>
```

### 1.2 潮新闻签名（坑点在这里）

```python
def sign(url_or_path, sid, rid, ts):
    # 关键：只用 encodedPath，不含 scheme/host/query！
    path = encoded_path(url_or_path)   # "/api/account/auth_login"
    plain = f"{path}&&{sid}&&{rid}&&{ts}&&cK1!dJ0&aA0"
    return hashlib.sha256(plain.encode()).hexdigest()

def encoded_path(url):
    # http://host/a/b?x=1  →  /a/b
    from urllib.parse import urlparse
    return urlparse(url).path or "/"
```

反编译依据（`cn.com.zjol.biz.core.network.DailyHeaderInterceptor`）：

```java
String signature(String url, String sessionId, String requestId, String timestamp) {
    String s = String.format(Locale.ROOT, "%s&&%s&&%s&&%s&&%s",
                             url, sessionId, requestId, timestamp, "cK1!dJ0&aA0");
    return Hashing.b(s);  // SHA-256 → 小写 hex
}
// 调用处：url = request.url().toString() 实际用的是 HttpUrl.encodedPath()
// 即 okhttp 的 HttpUrl.w() 混淆名对应 encodedPath()
```

**52 组真实样本 100% 验证通过。**

---

## 二、答题主流程（theory 站）

基址 `https://theory.tidenews.com.cn/api`，全部要带签名头。

### 2.1 登录（用潮新闻 accountId 换 session）

```
POST /account/loginZjxw
Content-Type: application/json

{"id": "<accountId>"}

→ {"code":0,"data":{
     "id": "<X-SESSION-ID>",       ← 后续请求要带这个
     "account_id": "18169174666132",
     "nick_name": "破晓素净晚风闻香",
     "today_num": 0,
     "all_num": 80,
     "is_in_exam": false,
     ...
   }}
```

**必须同时带 `T-SESSION-ID` 头**，否则返回 `80004 根据ID获取用户信息失败`。

### 2.2 提交参赛信息

```
POST /account/corp/chose
Content-Type: application/json

{
  "corp_id": "37",                    ← 学校 ID，37 = 浙江药科职业大学
  "crop_name": "浙江药科职业大学",      ← 注意前端拼错成 crop
  "college": "药学院",
  "true_name": "张三",
  "student_id": "2023011234"
}
```

学校列表：`GET /corp/list` → 105 所，含 id/sort/name。

### 2.3 开始答题

```
POST /question/begin

→ {"code":0,"data":{
     "id": "18151804938886",
     "question_content": "我们的党是（）的政党…",
     "option_list": ["权为民所用","利为民所谋","全心全意为人民服务","情为民所系"],
     "type": 0,                 ← 0=单选 1=多选 2=是非 3=填空
     "answer_num": null,
     "all_num": 80,
     "next_type": 0,
     "left_time": 1803,         ← 剩余秒数，30 分钟
     "type_all_num": 60,
     "subject": 8
   }}
```

**每天只能调一次**，用完了返回 `80005 今日答题次数已用完`。

### 2.4 提交单题

```
GET /question/result?questionId=<id>&result=<答案>

result 格式：
  单选 → "A"
  多选 → "ABC"（直接拼接，不是数组）
```

返回：

```json
{"code":0,"data":{"id":null,"result":null,"is_right":0}}
```

**注意**：`is_right` 恒为 0，**初赛不告诉你对错**（体验赛的 `/toAnswer` 才会回传 `answerArr`）。

### 2.5 下一题

```
GET /question/next?type=<next_type>

→ 结构同 begin 的 data；没有 data 说明答完了
```

### 2.6 交卷

```
POST /question/end?type=0

→ {"code":0,"data":{
     "current_score": 74,
     "highest_score": 74,
     "cost_time": "1001841",     ← 毫秒 = 16分42秒
     "join_rank": {
       "sort": 8,
       "corp_id": 37,
       "corp_name": "浙江药科职业大学",
       "score": "4.13%"
     }
   }}
```

### 2.7 错题本（拿正确答案的唯一途径）

```
GET /question/error/answer
→ {"code":0,"data":[{"id":1,"account_result":"A"},{"id":2,"account_result":"D"}, ...]}

GET /question/info?id=<序号>
→ {"code":0,"data":{
     "id": "18151804942661",
     "question_content": "（）是强化党内监督的核心。",
     "question_result": "B",        ← 正确答案！
     "option_list": ["强化自上而下的组织监督","坚持民主集中制","发挥巡视利剑作用","落实党委主体责任"],
     "type": 0
   }}
```

**这是补题库的官方途径**：答错的题会进错题本，错题本能查正确答案。

`id` 是错题序号（1,2,3…），不是题目 ID。超出范围返回 `80010 没有该错题`。

### 2.8 其他接口

```
GET  /question/answer/list   → 题型统计 [{type,name,num,score}]
GET  /question/type          → 同上
POST /question/change        → 换题型（需 body QuestionVO，会话内有效）
GET  /question/timing        → 计时
GET  /rank                   → 排行榜
```

---

## 三、潮新闻账号体系（app-api 站）

基址 `https://app-api.tidenews.com.cn`。

### 3.1 手机号加密

反编译 `cn.com.zjol.biz.core.utils.EncryptUtil`：

```python
from Crypto.Cipher import AES
import base64

KEY = b"12FRJ9op4MKgTv99"    # 16 字节
IV  = b"FRJ9op4MKgTvfBEA"    # 16 字节

def encrypt_phone(phone):
    c = AES.new(KEY, AES.MODE_CBC, IV)
    pad = 16 - len(phone) % 16
    data = phone.encode() + bytes([pad]) * pad
    return base64.b64encode(c.encrypt(data)).decode()

# encrypt_phone("18657265569") == "SJX7CCVQoZ5Blbeom6xJhQ=="
```

### 3.2 游客 session

```
POST /api/account/init
（空 body，签名照带）

→ {"code":0,"data":{"session":{"id":"<游客sid>","account_id":"...","anonymous":true}}}
```

### 3.3 用 authorization_code 登录

```
POST /api/account/auth_login
Content-Type: application/x-www-form-urlencoded

auth_type=phone_number
&code=<authorization_code>
&union_id=<encrypt(手机号)>
&auth_uid=<encrypt(手机号)>
&check_token=<32位随机 + "tianmuandroid" 的 sha256>

→ {"code":0,"data":{
     "session": {"id":"...","access_token":"..."},
     "account": {"id":"6b0be5dec61d360001431053", ...}
   }}
```

**注意**：
- `X-SESSION-ID` 不能为空，必须是 3.2 拿到的游客 sid
- `check_token` 服务端不校验，传随机值也行
- `10400` 是**限流**不是参数错误，等 12~15 秒再试

---

## 四、登录链路（passport）

域名 `https://passport.8531.cn`，`client_id=44`。

### 4.1 完整四步

```
① POST /web/security/44/captcha/get
   {"captchaType":"blockPuzzle"}
   → {"repData":{
        "originalImageBase64":"...",   ← 背景图
        "jigsawImageBase64":"...",     ← 滑块图
        "secretKey":"Td6VxG3iv3yJACgT",
        "token":"4fa010d2..."
      }}

② POST /web/security/44/captcha/check
   {"pointJson":"<AES加密的{x,y}>","captchaType":"blockPuzzle","token":"..."}
   → {"repData":{"result":true,"pointJson":"<服务端回显>"}}

③ POST /web/security/send_security_code_newcaptcha
   captcha_verification=<???>&client_id=44&phone_number=<手机号>
   → {"code":0}                        （发短信）

④ POST /web/oauth/security_code_auth
   client_id=44&phone_number=<手机号>&security_code=<短信码>
   → {"code":0,"data":{"authorization_code":{"code":"jPm8Rr..."}}}
```

**第 ④ 步不需要签名**（实测：无签名也会走到"验证码无效"而不是"签名错误"）。

### 4.2 滑块算法

`pointJson` 加密：

```python
def encrypt_point(x, y, secret_key):
    pt = json.dumps({"x": x, "y": y}, separators=(",", ":"))
    c = AES.new(secret_key.encode(), AES.MODE_ECB)
    pad = 16 - len(pt.encode()) % 16
    return base64.b64encode(c.encrypt(pt.encode() + bytes([pad]) * pad)).decode()
```

**AES-128-ECB + PKCS7**，key 直接用 `secretKey` 字符串。

找缺口：OpenCV `matchTemplate`

```python
import cv2, numpy as np
bg  = cv2.imdecode(np.frombuffer(base64.b64decode(rd["originalImageBase64"]), np.uint8), cv2.IMREAD_COLOR)
jg  = cv2.imdecode(np.frombuffer(base64.b64decode(rd["jigsawImageBase64"]), np.uint8), cv2.IMREAD_UNCHANGED)
alpha = jg[:, :, 3] if jg.shape[2] == 4 else None
jig   = jg[:, :, :3] if jg.shape[2] == 4 else jg
res = cv2.matchTemplate(bg, jig, cv2.TM_CCOEFF_NORMED, mask=alpha)
_, maxv, _, maxl = cv2.minMaxLoc(res)
x = maxl[0]     # 缺口位置
```

实测三次都一次命中（相似度 0.92~0.98）。

### 4.3 ⚠ 未解决的部分

`captcha_verification` 的生成方式**没还原出来**。

已知：
- 是 64 字节密文，base64 后 88 字符
- 用 `AES-ECB( token + pointJson, secretKey )` 能对上**前 40 字符**，后面不同
- 试过 `token+pointJson`、`pointJson+token`、JSON 两种键序、带 cookie 会话、直接用回显的 pointJson —— 全部返回 `200003 图形验证码无效`

推测：可能还需要 passport 前端 JS 里的额外处理，或者 HAR 里那条样本数据本身残缺（pointJson 只有 43 字符，不是合法 base64）。

**如果你能补上这一环，手机号登录就通了。**

---

## 五、错误码对照

| code | 含义 | 处理 |
|---|---|---|
| 0 | 成功 | — |
| 10102 | 缺 sid/rid/ts | 签名头没带全 |
| 10300 | 参数错误 / 资源不存在 | 看 message |
| 80004 | 根据ID获取用户信息失败 | accountId 过期，重抓 |
| 80005 | 今日答题次数已用完 | 明天再来 |
| 80006 | 答题时间结束或试卷已提交 | 会话失效 |
| 80010 | 没有该错题 | 序号超范围 |
| 200002 | 短信验证码无效 | 过期 / 跨 App |
| 200003 | 图形验证码无效 | captcha_verification 不对 |
| 52012 | 授权码信息无效 | authorization_code 过期 |
| 10400 | 限流 | 等 12~15 秒 |

---

## 六、页面 DOM 结构

答题页（Vue 2 + Vant）编译产物里反推出的结构：

```html
<main class="quiz-page">
  <section class="quiz-card">
    <div class="quiz-head">
      <span class="quiz-index">3<small>/80</small></span>
      <span class="quiz-type">（单选）</span>
      <span class="quiz-timer">08:42</span>
    </div>
    <div class="seg-bar">进度条</div>
    <p class="question-text">题干文字</p>
    <div class="options" role="radiogroup">
      <button class="option picked">        <!-- 可点击 -->
        <span class="option-key">A</span>
        <span class="option-text">选项内容</span>
      </button>
      ...
    </div>
    <div class="quiz-foot">
      <button class="btn-solid">下一题</button>   <!-- 可点击 -->
    </div>
  </section>
</main>
```

注入脚本 `android/assets/inject2.js` 就是按这套选择器写的：

```javascript
document.querySelector('.question-text')                    // 题干
document.querySelectorAll('.options .option')               // 选项
document.querySelector('.quiz-foot .btn-solid')             // 下一题
```

**注意**：这套选择器是从编译产物反推的，未在真机上逐一验证。如果实际 DOM 有额外包装层，改这三个选择器即可。