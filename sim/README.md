# 仿真测试环境

改了注入脚本后**先在这里验证再打包**。

## 用法

`ash
cd sim
python -m http.server 8899
`

浏览器打开：

| 地址 | 场景 | 预期 |
|---|---|---|
| http://127.0.0.1:8899/index.html | 按钮可点 | 绿框 ✓ 已自动选 B |
| http://127.0.0.1:8899/nobtn.html | 按钮是 div 不可点 | 红框 ⚠ 请手动选：B |

页面底部黑条实时打印脚本动作。

## 文件

- index.html — 模拟答题页，按钮用 <button>
- 
obtn.html — 同上，但按钮换成 <div>（模拟点不到的情况）
- kboot.js — 就是 ndroid/assets/inject2.js 的副本

## 为什么要 HTTP 服务

ile:// 协议下浏览器会拦截本地脚本加载，<script src> 和 etch 都不行。
