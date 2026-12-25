/**
 * 本地网页 Galgame 运行器 - 汉化注入脚本
 *
 * 设计约束：
 *  - 只做“显示层”替换：改写 DOM 文本 / 少量属性；不修改任何游戏文件，也不改动游戏逻辑用到的数据。
 *  - 每份字典可以叠加，切换字典不需要重启页面。
 *  - 每个文本节点都会记住自己的原文，关掉汉化可以完整还原。
 *  - 除 DOM 文本外，也 hook 了 Canvas 的 fillText / strokeText / measureText，
 *    这样 RPG Maker MV 这类把对白画在 canvas 上的游戏也能被替换。
 */
(function () {
  'use strict';
  if (window.__galTr) return;

  // ------------------------------------------------------------ 日志上报（仅本机）
  // 运行时诊断：把页面内的汉化/错误信息写回本机 127.0.0.1 服务，供用户复制或导出 TXT 反馈。
  // 不联网、不上传；队列满或定时发送。
  var LOG_QUEUE = [];
  var LOG_QUEUE_CHARS = 0;
  var logFlushTimer = null;

  function safeStr(v) {
    if (typeof v === 'string') return v;
    if (v === null || v === undefined) return String(v);
    if (v && v.message) return String(v.message);
    try {
      return JSON.stringify(v);
    } catch (e) {
      return String(v);
    }
  }

  function flushLogs(sync) {
    if (!LOG_QUEUE.length) return;
    var body = LOG_QUEUE.join('\n');
    LOG_QUEUE = [];
    LOG_QUEUE_CHARS = 0;
    if (logFlushTimer) {
      clearTimeout(logFlushTimer);
      logFlushTimer = null;
    }
    try {
      if (sync) {
        var x = new XMLHttpRequest();
        x.open('POST', '/__tr/log', false);
        x.setRequestHeader('Content-Type', 'text/plain;charset=UTF-8');
        x.send(body);
        return;
      }
      if (navigator.sendBeacon) {
        try {
          if (navigator.sendBeacon('/__tr/log', new Blob([body], {type: 'text/plain;charset=UTF-8'}))) return;
        } catch (e) {
        }
      }
      var y = new XMLHttpRequest();
      y.open('POST', '/__tr/log', true);
      y.setRequestHeader('Content-Type', 'text/plain;charset=UTF-8');
      y.send(body);
    } catch (e) {
    }
  }

  function queueLog(line) {
    try {
      line = String(line);
      if (line.length > 1800) line = line.slice(0, 1800) + '…';
      LOG_QUEUE.push(line);
      LOG_QUEUE_CHARS += line.length;
      if (LOG_QUEUE.length > 300 || LOG_QUEUE_CHARS > 24000) {
        flushLogs(false);
        return;
      }
      if (!logFlushTimer) {
        logFlushTimer = setTimeout(function () {
          logFlushTimer = null;
          flushLogs(false);
        }, 1200);
      }
    } catch (e) {
    }
  }

  try {
    window.addEventListener('error', function (ev) {
      if (ev && (ev.message || ev.error)) {
        queueLog('[页面异常] ' + (ev.message || safeStr(ev.error)) + ' @ ' + (ev.filename || '') + ':' + (ev.lineno || 0));
      }
    });
    window.addEventListener('unhandledrejection', function (ev) {
      var r = ev && ev.reason;
      queueLog('[未处理异常] ' + safeStr(r));
    });
  } catch (e) {
  }

  // 入口 URL 带一次性 token（换会话 Cookie）；Cookie 拿到后从地址栏去掉，避免泄漏
  try {
    if (window.top === window && window.location.search.indexOf('__wgb=') >= 0) {
      var clean = new URL(window.location.href);
      clean.searchParams.delete('__wgb');
      history.replaceState(null, '', clean.pathname + clean.search + clean.hash);
    }
  } catch (e) {
    // 跨域 iframe 等情况直接忽略
  }

  var SKIP_TAGS = {
    SCRIPT: 1, STYLE: 1, NOSCRIPT: 1, TEXTAREA: 1, CANVAS: 1, IFRAME: 1,
    SVG: 1, MATH: 1, CODE: 1, PRE: 1, INPUT: 1, SELECT: 1, OPTION: 1, HEAD: 1,
    RUBY: 1, RB: 1, RT: 1, RP: 1
  };
  var ATTR_NAMES = ['title', 'placeholder', 'alt', 'aria-label'];

  var enabled = true;
  var dict = null;
  var originals = new WeakMap();  // 文本节点 -> 第一次见到的原文
  var outputs = new WeakMap();    // 文本节点 -> 我们最后一次写进去的译文
  var attrs = new WeakMap();      // 元素 -> { attr: [原文, 最后输出] }
  var observer = null;
  var framesSeen = new WeakSet();

  // ------------------------------------------------------------ 存档镜像
  //
  // 服务端 filesDir 里保存一份 localStorage 快照。脚本在 <head> 最前面同步拉取，
  // 因此在游戏脚本启动前就已完成恢复；切内核、覆盖安装 APK 后都能续上进度。
  var STATE_TS_KEY = '__gal_state_t';

  function readServerState() {
    try {
      var x = new XMLHttpRequest();
      x.open('GET', '/__tr/state?ts=' + Date.now(), false);
      x.send(null);
      if (x.status >= 200 && x.status < 300 && x.responseText) {
        var s = JSON.parse(x.responseText);
        if (s && s.ls && typeof s.t === 'number' && s.t > 0) return s;
      }
    } catch (e) {
    }
    return null;
  }

  function restoreState() {
    try {
      var s = readServerState();
      if (!s) return;
      var localT = Number(localStorage.getItem(STATE_TS_KEY) || 0);
      if (s.t <= localT) return;
      for (var k in s.ls) {
        if (!Object.prototype.hasOwnProperty.call(s.ls, k)) continue;
        var v = s.ls[k];
        if (typeof v === 'string') {
          try {
            localStorage.setItem(k, v);
          } catch (e) {
          }
        }
      }
      try {
        localStorage.setItem(STATE_TS_KEY, String(s.t));
      } catch (e) {
      }
      log('存档已恢复（' + (s.ls ? Object.keys(s.ls).length : 0) + ' 项）');
    } catch (e) {
    }
  }

  function snapshotState() {
    var ls = {};
    try {
      for (var i = 0; i < localStorage.length; i++) {
        var k = localStorage.key(i);
        if (!k || k === STATE_TS_KEY) continue;
        ls[k] = localStorage.getItem(k);
      }
    } catch (e) {
    }
    return {t: Date.now(), ls: ls};
  }

  function flushState(sync) {
    try {
      var s = snapshotState();
      var body = JSON.stringify(s);
      try {
        localStorage.setItem(STATE_TS_KEY, String(s.t));
      } catch (e) {
      }
      if (sync) {
        var x = new XMLHttpRequest();
        x.open('POST', '/__tr/state', false);
        x.setRequestHeader('Content-Type', 'text/plain;charset=UTF-8');
        x.send(body);
        return;
      }
      if (navigator.sendBeacon) {
        try {
          var blob = new Blob([body], {type: 'text/plain;charset=UTF-8'});
          if (navigator.sendBeacon('/__tr/state', blob)) return;
        } catch (e) {
        }
      }
      var y = new XMLHttpRequest();
      y.open('POST', '/__tr/state', true);
      y.setRequestHeader('Content-Type', 'text/plain;charset=UTF-8');
      y.send(body);
    } catch (e) {
    }
  }

  // 必须在游戏脚本之前完成恢复
  restoreState();

  // ------------------------------------------------------------ 桌面 save/ 导入
  //
  // 桌面版（NW.js）把存档写在游戏目录 save/ 里；网页运行时引擎不走文件存储，
  // 所以直接替换 save/ 不会被读到。这里在启动时把这些文件搬进引擎真正的存储：
  //   MV -> localStorage["RPG fileN"] / ["RPG global"]
  //   MZ -> localforage("rmmzsave.fileN" / "rmmzsave.global")，写完重载一次
  // 用指纹避免每次启动重复导入覆盖新进度。
  var SAVE_FP_KEY = '__gal_save_fp';

  function fetchSaveList() {
    try {
      var x = new XMLHttpRequest();
      x.open('GET', '/__tr/saves?ts=' + Date.now(), false);
      x.send(null);
      if (x.status >= 200 && x.status < 300 && x.responseText) {
        var s = JSON.parse(x.responseText);
        if (s && s.files && s.files.length && (s.engine === 'mv' || s.engine === 'mz')) return s;
      }
    } catch (e) {
    }
    return null;
  }

  function saveSlotName(fileName) {
    var i = fileName.lastIndexOf('.');
    return i > 0 ? fileName.substring(0, i) : fileName;
  }

  function fetchSaveText(fileName, sync) {
    var x = new XMLHttpRequest();
    x.open('GET', '/save/' + encodeURIComponent(fileName) + '?ts=' + Date.now(), !sync);
    try {
      x.overrideMimeType('text/plain; charset=utf-8');
    } catch (e) {
    }
    if (sync) {
      x.send(null);
      return (x.status >= 200 && x.status < 300) ? x.responseText : null;
    }
    return x;
  }

  function importMvSaves(list, fp) {
    var ok = true;
    for (var i = 0; i < list.files.length; i++) {
      var name = list.files[i].name;
      var text = fetchSaveText(name, true);
      if (text === null) {
        ok = false;
        continue;
      }
      try {
        localStorage.setItem('RPG ' + saveSlotName(name), text);
      } catch (e) {
        ok = false;
      }
    }
    if (ok) {
      try {
        localStorage.setItem(SAVE_FP_KEY, fp);
      } catch (e) {
      }
      log('已从 save/ 导入 ' + list.files.length + ' 个存档');
      flushState(true);
    } else {
      log('save/ 导入未完成，下次启动重试');
    }
  }

  function importMzSaves(list, fp) {
    var gameId = list.gameId;
    if (!gameId) {
      log('MZ 缺少 gameId（data/System.json），跳过 save/ 导入');
      return;
    }
    var tries = 0;
    (function waitForLocalforage() {
      if (window.localforage) {
        run(window.localforage);
        return;
      }
      if (++tries > 200) {
        log('未找到 localforage，跳过 save/ 导入');
        return;
      }
      setTimeout(waitForLocalforage, 50);
    })();

    function run(lf) {
      var ready = (lf.ready ? lf.ready() : Promise.resolve());
      ready.then(function () {
        var chain = Promise.resolve();
        var failed = false;
        list.files.forEach(function (f) {
          chain = chain.then(function () {
            return new Promise(function (resolve) {
              var x = fetchSaveText(f.name, false);
              x.onload = function () {
                if (x.status < 200 || x.status >= 300) {
                  failed = true;
                  resolve();
                  return;
                }
                lf.setItem('rmmzsave.' + gameId + '.' + saveSlotName(f.name), x.responseText).then(function () {
                  resolve();
                }).catch(function () {
                  failed = true;
                  resolve();
                });
              };
              x.onerror = function () {
                failed = true;
                resolve();
              };
              x.send(null);
            });
          });
        });
        chain.then(function () {
          if (failed) {
            log('save/ 导入失败，下次启动重试');
            return;
          }
          try {
            localStorage.setItem(SAVE_FP_KEY, fp);
          } catch (e) {
          }
          log('已从 save/ 导入 ' + list.files.length + ' 个存档，重新载入');
          location.reload();
        });
      }).catch(function () {
      });
    }
  }

  function importSaveFolder() {
    var list = fetchSaveList();
    if (!list) return;
    var fp = list.fp || '';
    try {
      if (localStorage.getItem(SAVE_FP_KEY) === fp) return;
    } catch (e) {
      return;
    }
    if (list.engine === 'mv') importMvSaves(list, fp);
    else importMzSaves(list, fp);
  }

  importSaveFolder();

  function log() {
    var a = [];
    for (var i = 0; i < arguments.length; i++) a.push(safeStr(arguments[i]));
    var line = a.join(' ');
    try {
      if (window.console && console.log) console.log('[galTr] ' + line);
    } catch (e) {
    }
    queueLog('[汉化] ' + line);
  }

  // ------------------------------------------------------------ 字典构建

  function addBucket(buckets, src, dst, ci) {
    var key = src.substr(0, 2).toLowerCase();
    var arr = buckets.get(key);
    if (!arr) {
      arr = [];
      buckets.set(key, arr);
    }
    arr.push([src, dst, ci]);
  }

  /** 把翻译包里夹带的 KAG 标签（[p]/[l]/[r]/[ruby ...] 等）或 HTML 标签/实体清掉 */
  function cleanMarkup(s) {
    var t = s;
    try {
      if (t.indexOf('[') >= 0) t = t.replace(/\[\/?[A-Za-z][^\[\]\r\n]{0,160}\]/g, '');
      if (t.indexOf('<') >= 0) t = t.replace(/<[^>]{1,160}>/g, '');
      if (t.indexOf('&') >= 0) {
        t = t.replace(/&nbsp;/gi, ' ')
          .replace(/&quot;/gi, '"')
          .replace(/&#0*39;/g, "'")
          .replace(/&#x0*27;/gi, "'")
          .replace(/&lt;/gi, '<')
          .replace(/&gt;/gi, '>')
          .replace(/&amp;/gi, '&');
      }
      t = t.replace(/[ \t]+/g, ' ').replace(/^[ \t]+|[ \t]+$/g, '');
    } catch (e) {
    }
    return t;
  }

  function addExact(d, src, dst, ci, alias) {
    if (!src || !dst || src === dst) return false;
    var key = normKey(src);
    if (ci) {
      var lk = key.toLowerCase();
      if (alias && d.exactCI.has(lk)) return false;
      d.exactCI.set(lk, dst);
      return true;
    }
    var added = false;
    if (!alias || !d.exact.has(key)) {
      d.exact.set(key, dst);
      added = true;
    }
    // 原文里有换行/连续空格时，额外登记一个规范化别名，
    // 方便引擎把台词拆成多行后仍能整句命中
    var flat = normKey(src.replace(/\s+/g, ' ').trim());
    if (flat && flat !== key && (!alias || !d.exact.has(flat))) {
      d.exact.set(flat, dst);
      added = true;
    }
    return added;
  }

  function buildDict(items) {
    var d = {
      exact: new Map(),
      exactCI: new Map(),
      rules: [],
      buckets: new Map(),
      size: 0,
      aliases: 0,
      withTags: 0,
      samples: []
    };
    if (!items || !items.length) return d;
    for (var i = 0; i < items.length; i++) {
      var it = items[i];
      if (!it || it.length < 2) continue;
      var src = it[0];
      var dst = it[1];
      var flags = it[2] | 0;
      if (typeof src !== 'string' || typeof dst !== 'string') continue;
      if (!src || !dst || src === dst) continue;
      d.size++;
      if (flags & 1) {
        // regex 条目
        try {
          d.rules.push([new RegExp(src, (flags & 2) ? 'gi' : 'g'), dst]);
        } catch (e) {
        }
        continue;
      }
      var ci = (flags & 2) !== 0;
      if (/\[\/?[A-Za-z]|<[A-Za-z\/]|&[a-zA-Z#0-9]+;/.test(src)) d.withTags++;
      if (d.samples.length < 2) d.samples.push((src.length > 70 ? src.slice(0, 70) + '…' : src) + ' => ' + (dst.length > 50 ? dst.slice(0, 50) + '…' : dst));
      addExact(d, src, dst, ci, false);
      // 翻译包若按 .ks 原文提取，原文可能带 [p]/[l]/[r] 等标签或 HTML 实体；
      // 额外登记去掉标记后的别名，网页里实际显示的纯文本就能命中。
      if (/[\[<&]/.test(src)) {
        var cleaned = cleanMarkup(src);
        if (cleaned && cleaned !== src && addExact(d, cleaned, dst, ci, true)) d.aliases++;
      }
      // 只有纯 ASCII 原文才做片段替换：日文/中文没有词边界，短词在长句里
      // 会被无差别替换（如「はい」出现在「おはいり」中），整句匹配更安全
      if (src.length >= 2 && /^[\x00-\x7F]+$/.test(src)) {
        addBucket(d.buckets, src, dst, ci);
      }
    }
    d.buckets.forEach(function (arr) {
      arr.sort(function (a, b) { return b[0].length - a[0].length; });
    });
    return d;
  }

  /** 匹配用的规范化：全角/半角、假名组合、波浪线统一，避免差一个字符就漏翻 */
  function normKey(s) {
    if (!s) return s;
    var t = s;
    if (t.indexOf('\uFF5E') >= 0) t = t.replace(/\uFF5E/g, '\u301C');
    try {
      t = t.normalize('NFKC');
    } catch (e) {
    }
    return t;
  }

  function exactLookup(s) {
    var v = dict.exact.get(s);
    if (v !== undefined) return v;
    var n = s;
    // 纯 ASCII 不需要规范化，跳过可以省掉高频 fillText 的开销
    if (/[\u0080-\uFFFF]/.test(s)) {
      n = normKey(s);
      if (n !== s) {
        v = dict.exact.get(n);
        if (v !== undefined) return v;
      }
    }
    if (dict.exactCI.size) {
      v = dict.exactCI.get(n.toLowerCase());
      if (v !== undefined) return v;
      if (n !== s) {
        v = dict.exactCI.get(s.toLowerCase());
        if (v !== undefined) return v;
      }
    }
    return null;
  }

  var WORD = /[A-Za-z0-9_]/;

  function boundaryOk(s, start, end, src) {
    var first = src.charAt(0);
    var last = src.charAt(src.length - 1);
    if (WORD.test(first) && start > 0 && WORD.test(s.charAt(start - 1))) return false;
    if (WORD.test(last) && end < s.length && WORD.test(s.charAt(end))) return false;
    return true;
  }

  /** 片段替换：用于按钮、短标签这类嵌在更长字符串里的原文 */
  function substrTranslate(s) {
    if (s.length > 600) return null;
    var out = '';
    var i = 0;
    var changed = false;
    while (i < s.length) {
      var key = s.substr(i, 2).toLowerCase();
      var arr = dict.buckets.get(key);
      var matched = null;
      if (arr && arr.length) {
        for (var k = 0; k < arr.length; k++) {
          var e = arr[k];
          var src = e[0];
          if (i + src.length > s.length) continue;
          var seg = s.substr(i, src.length);
          if (e[2] ? (seg.toLowerCase() === src.toLowerCase()) : (seg === src)) {
            if (boundaryOk(s, i, i + src.length, src)) {
              matched = e;
              break;
            }
          }
        }
      }
      if (matched) {
        out += matched[1];
        i += matched[0].length;
        changed = true;
      } else {
        out += s.charAt(i);
        i++;
      }
    }
    return changed ? out : null;
  }

  function translateCore(s) {
    var v = exactLookup(s);
    if (v !== null) return v;

    // 空白规范化后再试一次：引擎或插件可能把长句拆成了多行
    var flat = s.replace(/\s+/g, ' ').trim();
    if (flat !== s) {
      v = exactLookup(flat);
      if (v !== null) return v;
    }

    // 多行文本按行匹配
    if (s.indexOf('\n') >= 0 && s.indexOf('\r') < 0) {
      var lines = s.split('\n');
      var changed = false;
      for (var i = 0; i < lines.length; i++) {
        var lv = exactLookup(lines[i].trim());
        if (lv !== null) {
          lines[i] = lv;
          changed = true;
        }
      }
      if (changed) return lines.join('\n');
    }

    // 正则条目
    for (var j = 0; j < dict.rules.length; j++) {
      var pair = dict.rules[j];
      pair[0].lastIndex = 0;
      var replaced = s.replace(pair[0], pair[1]);
      if (replaced !== s) return replaced;
    }

    return substrTranslate(s);
  }

  function isSpaceCode(c) {
    return c === 32 || c === 9 || c === 10 || c === 13 || c === 160 || c === 0x3000 ||
      c === 0x2028 || c === 0x2029 || c === 0x202F || c === 0x205F;
  }

  /** 保留首尾空白，只替换中间的内容 */
  function translateString(s) {
    if (!s || s.length > 4000) return s;
    var start = 0;
    var end = s.length;
    while (start < end && isSpaceCode(s.charCodeAt(start))) start++;
    while (end > start && isSpaceCode(s.charCodeAt(end - 1))) end--;
    if (start >= end) return s;
    var out = translateCore(s.substring(start, end));
    if (out === null) return s;
    return s.substring(0, start) + out + s.substring(end);
  }

  // ------------------------------------------------------------ 运行统计 / 未匹配采样
  // 只把「稳定显示但没翻出来」的日文文本记下来，方便定位是词库缺失还是匹配失败。
  var stats = {seen: 0, writes: 0, groups: 0};
  var statsLogged = {seen: 0, writes: 0, groups: 0};
  var missKeys = {};
  var missLogged = 0;
  var missDropped = 0;
  var MISS_MAX = 300;
  var pendingMiss = new WeakMap();

  function interestingText(s) {
    if (!s) return false;
    var t = String(s).replace(/\s+/g, ' ').trim();
    if (t.length < 2 || t.length > 240) return false;
    // 只采样含假名的文本：中文译文/原文不会命中，避免把我们自己写进去的译文当成漏翻
    return /[\u3040-\u30ff\u31f0-\u31ff]/.test(t);
  }

  function describeNode(node) {
    try {
      var el = node && node.nodeType === 3 ? node.parentElement : node;
      var parts = [];
      var depth = 0;
      while (el && el.nodeType === 1 && depth < 3) {
        var s = el.nodeName.toLowerCase();
        if (el.id) s += '#' + el.id;
        var cls = (el.getAttribute && el.getAttribute('class') || '').trim().split(/\s+/).slice(0, 2).join('.');
        if (cls) s += '.' + cls;
        parts.unshift(s);
        el = el.parentElement;
        depth++;
      }
      return parts.join('>') || '?';
    } catch (e) {
      return '?';
    }
  }

  function recordMiss(text, ctx) {
    if (!dict || !enabled) return;
    var key = String(text).replace(/\s+/g, ' ').trim();
    if (!interestingText(key)) return;
    if (missKeys[key]) {
      missKeys[key]++;
      return;
    }
    if (missLogged >= MISS_MAX) {
      missDropped++;
      return;
    }
    missKeys[key] = 1;
    missLogged++;
    log('未匹配[' + ctx + ']：' + key.slice(0, 200));
  }

  function scheduleMiss(node, text, ctx) {
    try {
      if (!dict || !enabled) return;
      var key = String(text).replace(/\s+/g, ' ').trim();
      if (!interestingText(key)) return;
      if (missKeys[key]) {
        missKeys[key]++;
        return;
      }
      if (missLogged >= MISS_MAX) {
        missDropped++;
        return;
      }
      var prev = pendingMiss.get(node);
      if (prev) clearTimeout(prev.timer);
      var timer = setTimeout(function () {
        pendingMiss.delete(node);
        try {
          if (!node.isConnected) return;
          if (node.nodeValue !== text) return;
          if (!dict || !enabled) return;
          if (translateString(text) !== text) return;
          recordMiss(text, ctx);
        } catch (e) {
        }
      }, 450);
      pendingMiss.set(node, {timer: timer});
    } catch (e) {
    }
  }

  // ------------------------------------------------------------ DOM 替换

  function skipContext(node) {
    var p = node.parentNode;
    var depth = 0;
    while (p && p.nodeType === 1 && depth++ < 8) {
      if (SKIP_TAGS[p.nodeName] === 1) return true;
      if (p.isContentEditable) return true;
      p = p.parentNode;
    }
    return false;
  }

  function applyTextNode(node) {
    var cur = node.nodeValue;
    if (cur === null || cur === undefined) return;
    // Tyrano v5 会把对白拆成每个字一个 span.char，单个字符节点交给整句容器 applyGroup 处理
    if (cur.length < 2) return;
    var orig = originals.get(node);
    var last = outputs.get(node);
    if (orig === undefined) {
      orig = cur;
      originals.set(node, orig);
    } else if (cur !== orig && cur !== last) {
      // 游戏自己改写了文本，以新的文本作为原文重新翻译
      orig = cur;
      originals.set(node, orig);
    }

    var out;
    if (!enabled || !dict) {
      out = orig;
    } else {
      if (skipContext(node)) return;
      stats.seen++;
      out = translateString(orig);
    }
    outputs.set(node, out);
    if (out !== cur) {
      node.nodeValue = out;
      if (dict && enabled && out !== orig) stats.writes++;
    }
    if (dict && enabled && out === orig) {
      scheduleMiss(node, orig, describeNode(node));
    }
  }

  function applyAttr(el, name) {
    var cur = el.getAttribute(name);
    if (cur === null) return;
    var store = attrs.get(el);
    if (!store) {
      store = {};
      attrs.set(el, store);
    }
    var rec = store[name];
    if (!rec) {
      rec = [cur, cur];
      store[name] = rec;
    } else if (cur !== rec[0] && cur !== rec[1]) {
      rec[0] = cur;
    }
    var out = (!enabled || !dict) ? rec[0] : translateString(rec[0]);
    rec[1] = out;
    if (out !== cur) el.setAttribute(name, out);
  }

  function applyAttributes(el) {
    var a = el.attributes;
    if (!a || a.length === 0) return;
    for (var i = 0; i < ATTR_NAMES.length; i++) {
      if (el.hasAttribute(ATTR_NAMES[i])) applyAttr(el, ATTR_NAMES[i]);
    }
    var tag = el.nodeName;
    if ((tag === 'BUTTON' || tag === 'INPUT') && el.hasAttribute('value')) {
      var type = tag === 'INPUT' ? (el.getAttribute('type') || '').toLowerCase() : '';
      if (tag === 'BUTTON' || type === 'submit' || type === 'button' || type === 'reset') {
        applyAttr(el, 'value');
      }
    }
  }

  // Tyrano 的对白容器（.current_span 等）：
  //  - v5 会把每个字包成 span.char，再按文本段包一层 span 追加进 current_span；
  //  - v4 直接是文本 + ruby 等内联标签。
  // 这里按「文本块」整句匹配：逐字 span 块只替换自己的那一块，不会影响同一容器里后续追加的台词。
  var chunkOriginals = new WeakMap();

  function isGroupEl(el) {
    var tag = el.nodeName;
    if (tag !== 'SPAN' && tag !== 'P' && tag !== 'DIV') return false;
    var cls = el.getAttribute('class') || '';
    return /(^|\s)(current_span|chara_name_area|backlog_text)(\s|$)/.test(cls);
  }

  /** 只允许纯排版标签，避免误伤选项/按钮/图片等交互结构 */
  function groupSafe(el) {
    var kids = el.querySelectorAll('*');
    for (var i = 0; i < kids.length; i++) {
      var k = kids[i];
      if (!/^(RUBY|RB|RT|RP|SPAN|BR|B|I|EM|STRONG|FONT|MARK|U|S|SMALL|SUP|SUB|BIG|DEL|INS|ABBR|NOBR|WBR)$/.test(k.nodeName)) return false;
      var kc = k.getAttribute('class') || '';
      if (k.getAttribute('onclick') || /(^|\s)glink(\s|$)/.test(kc)) return false;
    }
    return true;
  }

  function groupText(el) {
    try {
      var clone = el.cloneNode(true);
      var drop = clone.querySelectorAll('rt, rp, script, style');
      for (var i = 0; i < drop.length; i++) {
        if (drop[i].parentNode) drop[i].parentNode.removeChild(drop[i]);
      }
      return clone.textContent || '';
    } catch (e) {
      return el.textContent || '';
    }
  }

  var pendingGroupMiss = new WeakMap();

  function scheduleGroupMiss(el, text, ctx) {
    try {
      if (!dict || !enabled) return;
      var key = String(text).replace(/\s+/g, ' ').trim();
      if (!interestingText(key)) return;
      if (missKeys[key]) {
        missKeys[key]++;
        return;
      }
      if (missLogged >= MISS_MAX) {
        missDropped++;
        return;
      }
      var prev = pendingGroupMiss.get(el);
      if (prev) clearTimeout(prev.timer);
      var timer = setTimeout(function () {
        pendingGroupMiss.delete(el);
        try {
          if (!el.isConnected) return;
          if (groupText(el) !== text) return;
          if (!dict || !enabled) return;
          if (translateString(text) !== text) return;
          recordMiss(text, ctx);
        } catch (e) {
        }
      }, 450);
      pendingGroupMiss.set(el, {timer: timer});
    } catch (e) {
    }
  }

  function restoreChunk(el) {
    var rec = chunkOriginals.get(el);
    if (!rec) return;
    try {
      if (el.textContent === rec.out) el.innerHTML = rec.html;
    } catch (e) {
    }
    chunkOriginals.delete(el);
  }

  /** 翻译一个文本块（整句）；el 可以是逐字 span 的外层 span，也可以是整个消息容器 */
  function applyChunk(el, text) {
    if (!dict) return false;
    if (!groupSafe(el)) return false;
    if (text === undefined || text === null) text = groupText(el);
    if (!text || text.length < 2 || text.length > 2000) return false;
    var out = translateString(text);
    if (out === text || !out) {
      scheduleGroupMiss(el, text, 'chunk:' + describeNode(el));
      return false;
    }
    try {
      chunkOriginals.set(el, {html: el.innerHTML, out: out});
      el.textContent = out;
      stats.writes++;
      stats.groups++;
      return true;
    } catch (e) {
      return false;
    }
  }

  function applyGroup(el) {
    if (!dict) return false;
    if (!enabled) {
      restoreChunk(el);
      var rk = el.children;
      for (var ri = 0; ri < rk.length; ri++) restoreChunk(rk[ri]);
      return false;
    }
    // 没有子元素且只有一个文本节点：普通文本节点路径会处理
    if (el.childNodes.length <= 1 && !(el.querySelector && el.querySelector('*'))) return false;

    // v5：直接子元素是包着 .char 的逐字文本块，逐块翻译，保留块之间的拼接/换行结构
    if (el.querySelector && el.querySelector('.char')) {
      var chunks = [];
      var kids = el.children;
      for (var i = 0; i < kids.length; i++) {
        if (kids[i].querySelector && kids[i].querySelector('.char')) chunks.push(kids[i]);
      }
      if (chunks.length) {
        var changed = false;
        for (var j = 0; j < chunks.length; j++) {
          var c = chunks[j];
          var rec = chunkOriginals.get(c);
          if (rec && c.textContent === rec.out) continue;
          if (applyChunk(c, null)) changed = true;
        }
        if (changed) return true;
        // 逐块都没命中时，再按整个容器整句试一次（词库若按整行、跨了内联样式标签）
        return applyChunk(el, null);
      }
    }

    // v4 / 普通结构（标签直接嵌在容器里，如 ruby）：整个容器当一句
    return applyChunk(el, null);
  }

  /** 从被改动/新插入的节点向上找对白容器（.current_span 等），整句匹配一次 */
  function tryAncestorGroup(node) {
    try {
      var el = node && node.nodeType === 3 ? node.parentNode : node;
      var depth = 0;
      while (el && el.nodeType === 1 && depth++ < 4) {
        if (isGroupEl(el)) {
          applyGroup(el);
          return;
        }
        // 逐字文本块自身被追加/改写时，继续向上找 .current_span
        el = el.parentNode;
      }
    } catch (e) {
    }
  }

  function walk(el) {
    if (!el) return;
    if (el.nodeType === 1) {
      if (SKIP_TAGS[el.nodeName] === 1) return;
      if (el.getAttribute && el.getAttribute('translate') === 'no') return;
      if (el.isContentEditable) return;
      applyAttributes(el);
      if (isGroupEl(el) && applyGroup(el)) return;
      if (el.nodeName === 'IFRAME') hookFrame(el);
    }
    var c = el.firstChild;
    while (c) {
      var next = c.nextSibling;
      if (c.nodeType === 3) applyTextNode(c);
      else if (c.nodeType === 1) walk(c);
      c = next;
    }
  }

  function hookFrame(frame) {
    if (framesSeen.has(frame)) return;
    framesSeen.add(frame);
    try {
      var doc = frame.contentDocument;
      if (doc && doc.documentElement) walk(doc.documentElement);
    } catch (e) {
    }
    frame.addEventListener('load', function () {
      try {
        var d = frame.contentDocument;
        if (d && d.documentElement) walk(d.documentElement);
      } catch (e) {
      }
    });
  }

  function reapplyAll() {
    var root = document.documentElement;
    if (!root) return;
    walk(root);
    var frames = document.querySelectorAll('iframe');
    for (var i = 0; i < frames.length; i++) hookFrame(frames[i]);
  }

  // ------------------------------------------------------------ Canvas 文本

  function canvasTranslate(text) {
    if (!dict || !enabled) return null;
    if (typeof text !== 'string' || text.length === 0 || text.length > 600) return null;
    var t = translateString(text);
    if (t !== text) return t;
    if (text.length >= 2) scheduleCanvasMiss(text);
    return null;
  }

  var canvasPending = {};
  function scheduleCanvasMiss(text) {
    try {
      var key = String(text).replace(/\s+/g, ' ').trim();
      if (!interestingText(key)) return;
      if (missKeys[key] || canvasPending[key]) return;
      canvasPending[key] = setTimeout(function () {
        delete canvasPending[key];
        recordMiss(key, 'canvas');
      }, 500);
    } catch (e) {
    }
  }

  function hookCanvas() {
    var proto = window.CanvasRenderingContext2D && window.CanvasRenderingContext2D.prototype;
    if (!proto || proto.__galTrHooked) return;
    proto.__galTrHooked = true;

    var fillText = proto.fillText;
    var strokeText = proto.strokeText;
    var measureText = proto.measureText;

    proto.fillText = function (text, x, y, maxWidth) {
      var t = canvasTranslate(text);
      if (t !== null) text = t;
      if (arguments.length > 3) return fillText.call(this, text, x, y, maxWidth);
      return fillText.call(this, text, x, y);
    };
    proto.strokeText = function (text, x, y, maxWidth) {
      var t = canvasTranslate(text);
      if (t !== null) text = t;
      if (arguments.length > 3) return strokeText.call(this, text, x, y, maxWidth);
      return strokeText.call(this, text, x, y);
    };
    proto.measureText = function (text) {
      var t = canvasTranslate(text);
      return measureText.call(this, t !== null ? t : text);
    };
  }

  // ------------------------------------------------------------ 引擎层预翻译
  //
  // RPG Maker MV/MZ 的对白不会整段交给 canvas：引擎先按窗口宽度换行（MV 甚至逐字绘制），
  // fillText 收到的是一行或一个字，长句永远匹配不到词典里的整句，所以只有菜单/UI 能翻。
  // 这里在引擎绘制前，把 $gameMessage 的每条文本整体替换，换行交给引擎重新计算。

  function translateMessageText(text) {
    if (!dict || !enabled) return text;
    if (typeof text !== 'string' || !text) return text;
    // 方括号参数码（\C[1] / \N[1]）以及 \. \! \| \> \< \^ \{ \} 这类单字符控制码；
    // \n 故意不拆，留给整句匹配（多行句靠空白规范化命中）
    var parts = text.split(/(\\[A-Za-z]+\[[^\]]*\]|\\[.^|!><{}])/);
    var changed = false;
    for (var i = 0; i < parts.length; i += 2) {
      var seg = parts[i];
      if (!seg) continue;
      var t = translateString(seg);
      if (t !== seg) {
        parts[i] = t;
        changed = true;
      }
    }
    if (changed) return parts.join('');
    // 控制码夹在句子中间时，整句会被拆碎导致匹配失败；去掉控制码再整体试一次，
    // 命中后把控制码放到译文前面（颜色/字号仍生效，等待类码位置略有变化）
    if (parts.length > 1) {
      var plain = '';
      var codes = '';
      for (var j = 0; j < parts.length; j++) {
        if (j % 2 === 0) plain += parts[j];
        else codes += parts[j];
      }
      var tp = translateString(plain);
      if (tp !== plain && tp) return codes + tp;
    }
    return text;
  }

  /** 逐条翻译；重复调用时复用上一次的原文，避免把译文再当原文 */
  function translateTextsArray(arr) {
    var key = arr.join('\u0000');
    var src = (arr.__galOutKey === key && arr.__galSrc) ? arr.__galSrc : arr.slice();
    var out = [];
    for (var i = 0; i < src.length; i++) out.push(translateMessageText(src[i]));
    out.__galSrc = src;
    out.__galOutKey = out.join('\u0000');
    return out;
  }

  function translateGameMessage() {
    var gm = window.$gameMessage;
    if (!gm) return;
    if (gm._texts && gm._texts.length) gm._texts = translateTextsArray(gm._texts);
    if (gm._choices && gm._choices.length) gm._choices = translateTextsArray(gm._choices);
    if (typeof gm._speakerName === 'string' && gm._speakerName) {
      gm._speakerName = translateMessageText(gm._speakerName);
    }
  }

  function wrapStartMessage() {
    var W = window.Window_Message;
    if (!W || !W.prototype || typeof W.prototype.startMessage !== 'function') return;
    var cur = W.prototype.startMessage;
    if (cur.__galWrapped) return;
    var wrapped = function () {
      try {
        translateGameMessage();
      } catch (e) {
      }
      return cur.apply(this, arguments);
    };
    wrapped.__galWrapped = true;
    W.prototype.startMessage = wrapped;
  }

  /** MV/MZ 的 Bitmap.drawText 会拿到整段文本，在这里先翻译，交给引擎重新换行 */
  function wrapBitmapDrawText() {
    var B = window.Bitmap;
    if (!B || !B.prototype || typeof B.prototype.drawText !== 'function') return;
    var cur = B.prototype.drawText;
    if (cur.__galWrapped) return;
    var wrapped = function (text) {
      try {
        // 单字符（MV 对白逐字绘制）没有翻译价值，直接放行，避免拖慢打字机效果
        if (enabled && dict && typeof text === 'string' && text.length > 1) {
          var t = translateString(text);
          if (t !== text) {
            var args = Array.prototype.slice.call(arguments);
            args[0] = t;
            return cur.apply(this, args);
          }
        }
      } catch (e) {
      }
      return cur.apply(this, arguments);
    };
    wrapped.__galWrapped = true;
    B.prototype.drawText = wrapped;
  }

  /** 有些插件绕过 Window_Message 直接取 allText()，这里也保一层 */
  function wrapAllText() {
    var G = window.Game_Message;
    if (!G || !G.prototype || typeof G.prototype.allText !== 'function') return;
    var cur = G.prototype.allText;
    if (cur.__galWrapped) return;
    var wrapped = function () {
      try {
        translateGameMessage();
      } catch (e) {
      }
      return cur.apply(this, arguments);
    };
    wrapped.__galWrapped = true;
    G.prototype.allText = wrapped;
  }

  function hookEngine() {
    wrapStartMessage();
    wrapAllText();
    wrapBitmapDrawText();
  }

  // ------------------------------------------------------------ 变更监听

  function onMutations(records) {
    for (var i = 0; i < records.length; i++) {
      var r = records[i];
      if (r.type === 'characterData') {
        if (r.target && r.target.nodeType === 3) applyTextNode(r.target);
        tryAncestorGroup(r.target);
      } else if (r.type === 'childList') {
        var added = r.addedNodes;
        for (var j = 0; j < added.length; j++) {
          var n = added[j];
          if (n.nodeType === 3) applyTextNode(n);
          else if (n.nodeType === 1) walk(n);
        }
        // Tyrano v5 逐字 span 是追加进已经存在的 .current_span 的，
        // 新增子树里看不到容器本身，需要向上找到容器按整句翻译
        if (added.length > 0) tryAncestorGroup(r.target);
      }
    }
  }

  // ------------------------------------------------------------ 字典加载

  var loading = false;

  // 纯服务端热切换：轮询版本号，变化就重新拉字典。
  // 不依赖任何原生 JS 注入 API，两种内核行为一致。
  var lastVersion = null;

  function pollVersion() {
    try {
      var x = new XMLHttpRequest();
      x.open('GET', '/__tr/version?ts=' + Date.now(), true);
      x.onreadystatechange = function () {
        if (x.readyState !== 4) return;
        if (x.status < 200 || x.status >= 300) return;
        var v = x.responseText;
        if (lastVersion === null) {
          lastVersion = v;
        } else if (v !== lastVersion) {
          lastVersion = v;
          log('检测到翻译变更，重新加载字典');
          fetchDict();
        }
      };
      x.send(null);
    } catch (e) {
    }
  }

  function startVersionWatch() {
    pollVersion();
    setInterval(function () {
      if (document.hidden) return;
      pollVersion();
    }, 3000);
  }

  function fetchDict() {
    if (loading) return;
    loading = true;
    try {
      var xhr = new XMLHttpRequest();
      xhr.open('GET', '/__tr/dict.json?rev=' + Date.now(), true);
      xhr.onreadystatechange = function () {
        if (xhr.readyState !== 4) return;
        loading = false;
        if (xhr.status >= 200 && xhr.status < 300) {
          try {
            var items = JSON.parse(xhr.responseText);
            dict = buildDict(items);
            log('字典已加载：' + dict.size + ' 条（regex ' + dict.rules.length
                + '，忽略大小写 ' + dict.exactCI.size + '，标签别名 ' + dict.aliases
                + '，原文含标签/实体 ' + dict.withTags + '）');
            for (var si = 0; si < dict.samples.length; si++) log('字典样例：' + dict.samples[si]);
            if (!dict.size && items && items.length) log('字典为空：源文件有 ' + items.length + ' 项但都不符合 src/dst 结构');
          } catch (e) {
            log('字典解析失败', e);
            return;
          }
          reapplyAll();
        }
      };
      xhr.send();
    } catch (e) {
      loading = false;
      log('字典请求失败', e);
    }
  }

  // ------------------------------------------------------------ 对外接口

  window.__galTr = {
    version: '1.0',
    /** 重新拉取字典并全量重刷（切换汉化时调用，无需重启游戏） */
    reload: function () {
      fetchDict();
    },
    /** 立即用当前字典重刷一次画面 */
    refresh: function () {
      reapplyAll();
    },
    /** 立即把 localStorage 快照写回服务端（sync=true 时同步等待完成） */
    flush: flushState,
    setEnabled: function (v) {
      enabled = !!v;
      reapplyAll();
    },
    isEnabled: function () {
      return enabled;
    },
    info: function () {
      return {
        loaded: !!dict,
        entries: dict ? dict.size : 0,
        regex: dict ? dict.rules.length : 0,
        aliases: dict ? dict.aliases : 0,
        checked: stats.seen,
        writes: stats.writes,
        groups: stats.groups,
        misses: missLogged
      };
    },
    flushLog: function () {
      queueLog('[汉化] 手动刷新日志（info=' + safeStr(window.__galTr.info()) + '）');
      flushLogs(true);
    }
  };

  hookCanvas();
  hookEngine();
  // 引擎脚本/插件在 <head> 之后才加载，轮询补挂；插件覆盖了方法也会被重新包装
  setInterval(function () {
    if (document.hidden) return;
    hookEngine();
  }, 500);
  try {
    observer = new MutationObserver(onMutations);
    if (document.documentElement) {
      observer.observe(document.documentElement, {
        childList: true,
        subtree: true,
        characterData: true
      });
    }
  } catch (e) {
    log('MutationObserver 初始化失败', e);
  }

  // 主动保存：切后台 / 退出 / 定时兜底
  try {
    setInterval(function () {
      if (document.hidden) return;
      flushState(false);
    }, 10000);
    document.addEventListener('visibilitychange', function () {
      if (document.visibilityState === 'hidden') flushState(true);
    });
    window.addEventListener('pagehide', function () {
      flushState(true);
    });
    window.addEventListener('beforeunload', function () {
      flushState(true);
    });
  } catch (e) {
  }

  var engineLogged = false;

  function logEnv() {
    try {
      log('页面已加载：origin=' + location.origin + ' · path=' + location.pathname
        + ' · UA=' + (navigator.userAgent || '').slice(0, 120));
    } catch (e) {
    }
  }

  /** Tyrano 在页面 load 之后才初始化，延迟探测再记一次引擎信息 */
  function detectEngine(tries) {
    if (engineLogged) return;
    try {
      if (window.TYRANO && TYRANO.kag) {
        engineLogged = true;
        var info = '检测到 Tyrano';
        try {
          info += ' · configSave=' + TYRANO.kag.config.configSave;
        } catch (e) {
        }
        try {
          info += ' · version=' + (TYRANO.kag.version || TYRANO.kag.config.config_version
            || TYRANO.kag.config.version || '?');
        } catch (e) {
        }
        try {
          info += ' · projectID=' + TYRANO.kag.config.projectID;
        } catch (e) {
        }
        log(info);
        return;
      }
    } catch (e) {
    }
    if ((tries || 0) >= 12) {
      engineLogged = true;
      log('未检测到 Tyrano（普通网页或其他引擎）');
      return;
    }
    setTimeout(function () {
      detectEngine((tries || 0) + 1);
    }, 500);
  }

  function startDiagWatch() {
    setInterval(function () {
      if (document.hidden) return;
      if (stats.seen !== statsLogged.seen || stats.writes !== statsLogged.writes || stats.groups !== statsLogged.groups) {
        log('统计：检查文本 ' + stats.seen + ' 次，写入译文 ' + stats.writes + ' 次（整句容器 ' + stats.groups
          + ' 次），未匹配样例 ' + missLogged + ' 条' + (missDropped ? '（另有 ' + missDropped + ' 次重复/超限未记录）' : ''));
        statsLogged.seen = stats.seen;
        statsLogged.writes = stats.writes;
        statsLogged.groups = stats.groups;
      }
      flushLogs(false);
    }, 6000);
  }

  function boot() {
    logEnv();
    fetchDict();
    reapplyAll();
    startVersionWatch();
    startDiagWatch();
    detectEngine(0);
  }

  try {
    document.addEventListener('visibilitychange', function () {
      if (document.visibilityState === 'hidden') flushLogs(false);
    });
    window.addEventListener('pagehide', function () {
      flushLogs(false);
    });
  } catch (e) {
  }

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', boot);
  } else {
    boot();
  }
})();
