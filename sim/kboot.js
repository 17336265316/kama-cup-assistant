/*
 * 卡马杯助手 —— 页面注入脚本 v2（通用文本识别版）
 *
 * 不再依赖死选择器，改用文本特征定位：
 *   题干   = 页面里最长的、含「（）」或「( )」的中文文本块
 *   选项   = 匹配以 A-D 加点号开头的文本行
 *   点选项 = 文本正好是 A/B/C/D 的可点击元素
 *   下一题 = 文本含「下一题」「提交」「交卷」的按钮
 */
(function () {
  'use strict';
  if (window.__KMC_RUNNING__) return;
  window.__KMC_RUNNING__ = true;

  function LOG(s) {
    try {
      if (window.KMCBridge && window.KMCBridge.log) window.KMCBridge.log('[inject] ' + s);
      console.log('[KMC]', s);
    } catch (e) { }
  }

  // ---------- 答案浮层（双重保险）----------
  function ensureHint() {
    var el = document.getElementById('__kmc_hint');
    if (el) return el;
    el = document.createElement('div');
    el.id = '__kmc_hint';
    el.style.cssText = 'position:fixed;top:10px;right:10px;z-index:2147483647;'
      + 'background:rgba(12,20,40,.92);color:#7CFC00;'
      + 'font:bold 16px/1.55 -apple-system,"PingFang SC",monospace;'
      + 'padding:10px 14px;border-radius:10px;pointer-events:none;'
      + 'box-shadow:0 3px 12px rgba(0,0,0,.5);border:2px solid #C9A227;'
      + 'max-width:60vw;text-align:center;white-space:pre-line;';
    (document.body || document.documentElement).appendChild(el);
    return el;
  }

  /**
   * @param ans   答案字母，如 'B' 或 'ACD'
   * @param state 'auto' 已自动点 | 'manual' 需要手动点 | 'none' 完全认不出
   * @param idx   题号
   * @param total 总题数
   */
  function showHint(ans, state, idx, total) {
    var el = ensureHint();
    var head = '第 ' + (idx || '?') + ' / ' + (total || '?') + ' 题';
    if (state === 'auto') {
      el.style.borderColor = '#4f4';
      el.style.color = '#7CFC00';
      el.textContent = head + '\n✓ 已自动选 ' + ans;
    } else if (state === 'manual') {
      el.style.borderColor = '#ff5252';
      el.style.color = '#FFD700';
      el.textContent = head + '\n⚠ 请手动选：' + ans;
    } else {
      el.style.borderColor = '#888';
      el.style.color = '#aaa';
      el.textContent = head + '\n✗ 认不出这道题';
    }
  }

  function hideHint() {
    var el = document.getElementById('__kmc_hint');
    if (el && el.parentNode) el.parentNode.removeChild(el);
  }

  // ---------- 工具 ----------
  function txt(el) {
    return (el && el.textContent ? el.textContent : '').replace(/\s+/g, ' ').trim();
  }
  function visible(el) {
    if (!el || !el.getBoundingClientRect) return false;
    var r = el.getBoundingClientRect();
    if (r.width < 4 || r.height < 4) return false;
    var st = getComputedStyle(el);
    return st.display !== 'none' && st.visibility !== 'hidden' && st.opacity !== '0';
  }
  function clickable(el) {
    if (!el) return false;
    var tag = el.tagName;
    if (tag === 'BUTTON' || tag === 'A') return true;
    if (el.getAttribute && (el.getAttribute('onclick') || el.getAttribute('role') === 'button')) return true;
    var st = getComputedStyle(el);
    return st.cursor === 'pointer';
  }

  // ---------- 找题干 ----------
  function findStem() {
    var best = null, bestLen = 0;
    var nodes = document.querySelectorAll('div,p,span,section');
    for (var i = 0; i < nodes.length; i++) {
      var el = nodes[i];
      if (!visible(el)) continue;
      // 只取最内层（不含子 div 的长文本）
      if (el.querySelector && el.querySelector('div,p')) continue;
      var t = txt(el);
      if (t.length < 15) continue;
      if (t.length > 600) continue;
      // 题干特征：含括号占位或问号
      var hasBlank = t.indexOf('（）') >= 0 || t.indexOf('( )') >= 0 ||
                     t.indexOf('(  )') >= 0 || t.indexOf('（ ）') >= 0 ||
                     t.indexOf('？') >= 0 || t.indexOf('。') >= 0;
      if (!hasBlank) continue;
      // 排除选项行
      if (/^[A-D][.．、]/.test(t)) continue;
      // 排除导航/按钮
      if (/^(下一题|上一题|提交|返回|确定|取消)/.test(t)) continue;
      if (t.length > bestLen) { bestLen = t.length; best = el; }
    }
    return best;
  }

  // ---------- 找选项文本 ----------
  function findOptionTexts() {
    var out = [];
    var nodes = document.querySelectorAll('div,p,span,li,label');
    for (var i = 0; i < nodes.length; i++) {
      var el = nodes[i];
      if (!visible(el)) continue;
      var t = txt(el);
      if (t.length < 2 || t.length > 200) continue;
      var m = t.match(/^([A-D])[.．、]\s*(.+)$/);
      if (!m) continue;
      // 去重（父子节点会重复命中）
      var code = m[1], body = m[2].trim();
      var dup = false;
      for (var k = 0; k < out.length; k++) {
        if (out[k].code === code && out[k].text === body) { dup = true; break; }
      }
      if (!dup) out.push({ code: code, text: body, el: el });
    }
    out.sort(function (a, b) { return a.code < b.code ? -1 : 1; });
    return out;
  }

  // ---------- 找可点的选项按钮 ----------
  function findOptionButtons() {
    var out = {};
    var nodes = document.querySelectorAll('button,div,span,a,li,label');
    for (var i = 0; i < nodes.length; i++) {
      var el = nodes[i];
      if (!visible(el) || !clickable(el)) continue;
      var t = txt(el);
      if (!/^[A-D]$/.test(t)) continue;
      // 选最内层的那个
      if (!out[t] || (out[t] && out[t].contains(el) === false && el.contains(out[t]))) {
        out[t] = el;
      }
    }
    return out;
  }

  // ---------- 找下一题按钮 ----------
  function findNext() {
    var nodes = document.querySelectorAll('button,div,span,a');
    for (var i = 0; i < nodes.length; i++) {
      var el = nodes[i];
      if (!visible(el)) continue;
      var t = txt(el);
      if (t.length > 12) continue;
      if (/^(下一题|下一頁|下一页|提交答案|交卷|完成)$/.test(t)) {
        if (clickable(el)) return el;
      }
    }
    // 退一步：包含关键字
    for (var j = 0; j < nodes.length; j++) {
      var e2 = nodes[j];
      if (!visible(e2)) continue;
      var t2 = txt(e2);
      if (t2.length > 10) continue;
      if (t2.indexOf('下一题') >= 0 && clickable(e2)) return e2;
    }
    return null;
  }

  // ---------- 读整道题 ----------
  function readQuestion() {
    var stemEl = findStem();
    if (!stemEl) return null;
    var opts = findOptionTexts();
    if (opts.length < 2) return null;
    var btns = findOptionButtons();

    var stem = txt(stemEl);
    // 去掉题号前缀 "1."
    stem = stem.replace(/^\d+[.．、]\s*/, '');
    // 如果题干把选项也包进去了，截断
    var cut = stem.search(/[A-D][.．、]/);
    if (cut > 10) stem = stem.substring(0, cut).trim();

    var total = 0, cur = 0;
    var bodyText = document.body.innerText || '';
    var m = bodyText.match(/(\d+)\s*\/\s*(\d+)/);
    if (m) { cur = parseInt(m[1], 10); total = parseInt(m[2], 10); }

    return {
      stem: stem,
      opts: opts,
      btns: btns,
      cur: cur,
      total: total,
      next: findNext(),
      key: stem.slice(0, 30) + '|' + opts.map(function (o) { return o.code; }).join('')
    };
  }

  // ---------- 点选（带生效验证）----------
  /** 拍一张 DOM 状态快照：所有元素的 class + 关键属性 */
  function snap() {
    var out = [];
    var els = document.querySelectorAll('button,div,span,li,label,input');
    for (var i = 0; i < els.length; i++) {
      var e = els[i];
      out.push(e.className || '',
               e.getAttribute && (e.getAttribute('aria-checked') || ''),
               e.getAttribute && (e.getAttribute('data-checked') || ''),
               e.checked ? '1' : '');
    }
    return out.join('|');
  }

  /**
   * 点选，并验证是否真的生效。
   * @returns {{ ok: number, tried: number, verified: boolean }}
   *   ok       成功点到的个数（DOM 有变化的才算）
   *   tried    尝试点击的个数
   *   verified 是否检测到界面变化
   */
  function pick(q, codes) {
    var before = snap();
    var tried = 0;
    var ok = 0;

    for (var i = 0; i < codes.length; i++) {
      var b = q.btns[codes[i]];
      if (b) {
        try { b.click(); tried++; } catch (e) { }
      } else {
        for (var k = 0; k < q.opts.length; k++) {
          if (q.opts[k].code === codes[i]) {
            try { q.opts[k].el.click(); tried++; } catch (e) { }
            break;
          }
        }
      }
    }

    // 给页面一点时间响应
    var after = snap();
    var verified = (before !== after);

    if (verified) ok = tried;      // 有变化，认为都生效了
    else ok = 0;                   // 没变化，一个都没生效

    return { ok: ok, tried: tried, verified: verified };
  }

  // ---------- 主循环 ----------
  var seen = {}, done = 0, startAt = Date.now(), lastAt = 0;
  var stage = 'wait';

  function durationMs() {
    try {
      if (window.KMCBridge && window.KMCBridge.getDurationMs)
        return parseInt(window.KMCBridge.getDurationMs(), 10) || 660000;
    } catch (e) { }
    return 660000;
  }

  function ask(stem, texts) {
    try {
      if (window.KMCBridge && window.KMCBridge.solve) {
        var r = window.KMCBridge.solve(stem, JSON.stringify(texts));
        if (r) return String(r).split('').filter(function (c) { return c >= 'A' && c <= 'D'; });
      }
    } catch (e) { }
    return ['A'];
  }

  function record(stem, texts, ans) {
    try {
      if (window.KMCBridge && window.KMCBridge.record)
        window.KMCBridge.record(stem, JSON.stringify(texts), ans, 0);
    } catch (e) { }
  }

  function dumpDebug() {
    try {
      var out = [];
      out.push('=== 页面诊断 ===');
      out.push('URL: ' + location.href.slice(0, 60));
      out.push('题干: ' + (findStem() ? txt(findStem()).slice(0, 40) : '未找到'));
      out.push('选项数: ' + findOptionTexts().length);
      var b = findOptionButtons();
      out.push('按钮: ' + Object.keys(b).join(',') || '无');
      out.push('下一题: ' + (findNext() ? '有' : '无'));
      out.push('body前200: ' + (document.body.innerText || '').slice(0, 200));
      if (window.KMCBridge && window.KMCBridge.log) window.KMCBridge.log(out.join(' | '));
    } catch (e) { }
  }

  function tick() {
    if (stage === 'finished') return;
    var q = readQuestion();
    if (!q) {
      var body = document.body.innerText || '';
      var onResult = body.indexOf('本次得分') >= 0 || body.indexOf('答题完成') >= 0
                  || /\/score|\/result/.test(location.href);
      if (onResult) {
        stage = 'finished';
        LOG('检测到成绩页，结束');
        try { if (window.KMCBridge) window.KMCBridge.onFinished(); } catch (e) { }
        return;
      }
      if (Date.now() - startAt > 5000 && !window.__KMC_ALERTED__) {
        window.__KMC_ALERTED__ = true;
        var bt = document.body ? document.body.innerText : '';
        if (bt.indexOf('本次得分') < 0 && bt.indexOf('答题完成') < 0) {
          showHint('', 'none', 0, 0);
          dumpDebug();
        }
      }
      setTimeout(tick, 600);
      return;
    }

    var qkey = q.key;
    if (stage === 'wait') {
      if (seen[qkey]) { setTimeout(tick, 500); return; }
      var total = q.total || 80;
      var gap = Math.max(2000, Math.floor(durationMs() / total));
      var wait = lastAt ? Math.max(0, gap - (Date.now() - lastAt)) : 0;

      stage = 'pick';
      setTimeout(function () {
        var texts = q.opts.map(function (o) { return o.text; });
        var codes = ask(q.stem, texts);
        var ansStr = codes.join('');
        var r = pick(q, codes);
        record(q.stem, texts, ansStr);

        // ★ 双重保险：只有 DOM 真的变了才算自动成功
        if (r.verified && r.ok >= codes.length) {
          showHint(ansStr, 'auto', q.cur, total);
        } else {
          showHint(ansStr, 'manual', q.cur, total);
        }

        LOG('第 ' + (q.cur || '?') + '/' + total + ' 题 → ' + ansStr
            + '（尝试' + r.tried + '个，生效 ' + (r.verified ? '是' : '否') + '）');
        seen[qkey] = 1; done++; lastAt = Date.now();

        stage = 'next';
        setTimeout(function () {
          var nb = q.next || findNext();
          if (nb) { try { nb.click(); LOG('→ 下一题'); } catch (e) { } }
          stage = 'wait';
          setTimeout(tick, 700);
        }, 550 + Math.floor(Math.random() * 350));
      }, wait);
      return;
    }
    setTimeout(tick, 500);
  }

  function boot() {
    LOG('v2 就绪，等页面渲染…');
    setTimeout(tick, 1200);
  }
  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', boot);
  else boot();

  window.__KMC__ = {
    read: readQuestion,
    next: findNext,
    opts: findOptionTexts,
    dump: dumpDebug,
    hint: showHint,
    hide: hideHint,
    stats: function () { return { done: done }; }
  };
})();