(function () {
  'use strict';
  var $ = function (s) { return document.querySelector(s); };
  var canvas = $('#fb'), pad = $('#pad'), hint = pad.querySelector('.hint');
  var logEl = $('#log'), dot = $('#dot'), urlEl = $('#url'), btn = $('#connect');

  urlEl.value = (location.protocol === 'https:' ? 'wss://' : 'ws://') + location.host + '/websockify';

  function log(s) {
    var lines = (logEl.textContent + '\n' + s).split('\n');
    logEl.textContent = lines.slice(-6).join('\n');
  }

  var rfb = null;
  var px = 0, py = 0, heldMask = 0, leftDown = false;
  var heldSyms = new Set();

  function state(name, info) {
    if (name === 'open') log('WebSocket 已连，等待 RFB 握手');
    else if (name === 'ready') {
      dot.className = 'dot ok';
      log('已连接 ' + info.w + '×' + info.h + '  ' + info.name);
    } else if (name === 'error') {
      dot.className = 'dot err'; btn.textContent = '连接'; log('错误：' + info);
    } else if (name === 'closed') {
      dot.className = 'dot'; btn.textContent = '连接'; log('已断开');
    }
  }

  function connect() {
    if (rfb) { rfb.close(); rfb = null; }
    dot.className = 'dot';
    rfb = new RFBClient({
      url: urlEl.value.trim(),
      canvas: canvas,
      onState: state,
      onLog: log,
      onResize: function (w, h) { px = w / 2; py = h / 2; log('画面 ' + w + '×' + h); }
    });
    rfb.connect();
    btn.textContent = '断开';
  }

  btn.onclick = function () {
    if (btn.textContent === '断开') {
      if (rfb) rfb.close();
      rfb = null; dot.className = 'dot'; btn.textContent = '连接'; log('已断开');
    } else connect();
  };

  function clamp(v, lo, hi) { return Math.max(lo, Math.min(hi, v)); }
  function move(dx, dy) {
    if (!rfb) return;
    px = clamp(px + dx * 1.7, 0, rfb.fbW - 1);
    py = clamp(py + dy * 1.7, 0, rfb.fbH - 1);
    hint.textContent = '指针 ' + Math.round(px) + ', ' + Math.round(py);
    rfb.pointer(px, py, heldMask);
  }

  /* 画面：轻点直接把指针移过去并左键单击 */
  canvas.addEventListener('pointerdown', function (e) {
    if (!rfb) return;
    var r = canvas.getBoundingClientRect();
    px = (e.clientX - r.left) * canvas.width / r.width;
    py = (e.clientY - r.top) * canvas.height / r.height;
    leftDown = true;
    rfb.pointer(px, py, 1);
  });

  window.addEventListener('pointerup', function () {
    if (!rfb) return;
    if (leftDown) { leftDown = false; rfb.pointer(px, py, 0); }
    if (heldMask) { heldMask = 0; rfb.pointer(px, py, 0); }
  });

  /* 独立触摸板：相对移动 */
  var tracking = false, lastX = 0, lastY = 0;
  pad.addEventListener('pointerdown', function (e) {
    tracking = true; lastX = e.clientX; lastY = e.clientY;
    try { pad.setPointerCapture(e.pointerId); } catch (err) {}
  });
  pad.addEventListener('pointermove', function (e) {
    if (!tracking) return;
    move(e.clientX - lastX, e.clientY - lastY);
    lastX = e.clientX; lastY = e.clientY;
  });
  pad.addEventListener('pointerup', function () { tracking = false; });
  pad.addEventListener('pointercancel', function () { tracking = false; });

  /* 左 / 中 / 右 / 滚轮 */
  Array.prototype.forEach.call(document.querySelectorAll('#btns button'), function (b) {
    var m = parseInt(b.dataset.btn, 10);
    b.addEventListener('pointerdown', function (e) {
      e.preventDefault();
      if (!rfb) return;
      if (m === 8 || m === 16) { rfb.pointer(px, py, m); rfb.pointer(px, py, 0); }
      else { heldMask |= m; rfb.pointer(px, py, heldMask); }
    });
  });

  function chip(label, fn, wide) {
    var b = document.createElement('button');
    b.className = 'chip' + (wide ? ' wide' : '');
    b.textContent = label;
    b.onclick = fn;
    return b;
  }
  function tap(sym) { if (rfb) { rfb.key(sym, true); rfb.key(sym, false); } }

  /* 粘滞修饰键 */
  var MODS = [['Shift', 0xffe1], ['Ctrl', 0xffe3], ['Alt', 0xffe9], ['Meta', 0xffe7], ['Win', 0xffeb]];
  MODS.forEach(function (m) {
    var b = chip(m[0], function () {
      if (!rfb) return;
      if (heldSyms.has(m[1])) { rfb.key(m[1], false); heldSyms.delete(m[1]); b.classList.remove('on'); }
      else { rfb.key(m[1], true); heldSyms.add(m[1]); b.classList.add('on'); }
    }, true);
    $('#mods').appendChild(b);
  });

  /* 功能键 */
  var KEYS = [
    ['Esc', 0xff1b], ['Tab', 0xff09], ['⌫', 0xff08], ['⏎', 0xff0d], ['Space', 0x20],
    ['Ins', 0xff63], ['Del', 0xffff], ['Home', 0xff50], ['End', 0xff57],
    ['PgUp', 0xff55], ['PgDn', 0xff56],
    ['↑', 0xff52], ['↓', 0xff54], ['←', 0xff51], ['→', 0xff53],
    ['PrtSc', 0xff61], ['Pause', 0xff13], ['Menu', 0xff67]
  ];
  for (var i = 1; i <= 12; i++) KEYS.push(['F' + i, 0xffbd + i]);
  KEYS.forEach(function (k) { $('#keys').appendChild(chip(k[0], function () { tap(k[1]); }, true)); });

  /* 组合键 */
  function combo(mods, key) {
    if (!rfb) return;
    var add = mods.filter(function (s) { return !heldSyms.has(s); });
    add.forEach(function (s) { rfb.key(s, true); });
    rfb.key(key, true); rfb.key(key, false);
    add.slice().reverse().forEach(function (s) { rfb.key(s, false); });
  }
  var COMBOS = [
    ['Ctrl+C', [0xffe3], 0x63], ['Ctrl+V', [0xffe3], 0x76], ['Ctrl+Z', [0xffe3], 0x7a],
    ['Alt+Tab', [0xffe9], 0xff09], ['Alt+F4', [0xffe9], 0xffc1],
    ['Ctrl+Alt+Del', [0xffe3, 0xffe9], 0xffff],
    ['Win+D', [0xffeb], 0x64], ['Ctrl+Sh+Esc', [0xffe3, 0xffe1], 0xff1b]
  ];
  COMBOS.forEach(function (c) { $('#combos').appendChild(chip(c[0], function () { combo(c[1], c[2]); })); });

  /* ASCII 文本（中文走容器内输入法） */
  function sendText(s) {
    if (!rfb) return;
    var skipped = 0;
    for (var i = 0; i < s.length; i++) {
      var c = s.charCodeAt(i);
      if (c === 10 || c === 13) tap(0xff0d);
      else if (c === 9) tap(0xff09);
      else if (c >= 32 && c < 127) tap(c);
      else skipped++;
    }
    if (skipped) log('跳过 ' + skipped + ' 个非 ASCII 字符：中文请用容器内输入法');
  }
  $('#send').onclick = function () { sendText($('#text').value); $('#text').value = ''; };
  $('#text').addEventListener('keydown', function (e) {
    if (e.key === 'Enter') { sendText($('#text').value); $('#text').value = ''; }
  });
})();
