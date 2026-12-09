/* 极简 RFB 3.8 客户端：仅 Raw / CopyRect / DesktopSize，仅 None 鉴权。
   面向 127.0.0.1 回环的 x11vnc，无第三方依赖。 */
(function (global) {
  'use strict';

  // 我们强制服务端用这套像素格式，后续帧按它解码
  var REQ_PF = {
    bpp: 32, depth: 24, bigEndian: 0, trueColor: 1,
    redMax: 255, greenMax: 255, blueMax: 255,
    redShift: 16, greenShift: 8, blueShift: 0
  };
  var RAW = 0, COPYRECT = 1, DESKTOPSIZE = -223;

  function RFBClient(opts) {
    this.url = opts.url;
    this.canvas = opts.canvas;
    this.ctx = this.canvas.getContext('2d', { alpha: false });
    this.onState = opts.onState || function () {};
    this.onLog = opts.onLog || function () {};
    this.onResize = opts.onResize || function () {};
    this.ws = null;
    this.buf = new Uint8Array(0);
    this.off = 0;
    this.stage = 'version';
    this.pf = REQ_PF;
    this.fbW = 0; this.fbH = 0;
    this.name = '';
    this.incremental = false;
    this.pending = false;
    this.dead = false;
  }

  RFBClient.prototype.connect = function () {
    var self = this;
    var ws = new WebSocket(this.url);
    ws.binaryType = 'arraybuffer';
    this.ws = ws;
    ws.onopen = function () { self.onState('open'); };
    ws.onclose = function () { if (!self.dead) self.onState('closed'); };
    ws.onerror = function () { self.onLog('WebSocket 连接出错'); };
    ws.onmessage = function (ev) {
      var chunk = new Uint8Array(ev.data);
      var m;
      if (self.buf.length === 0) {
        self.buf = chunk;
      } else {
        m = new Uint8Array(self.buf.length + chunk.length);
        m.set(self.buf, 0); m.set(chunk, self.buf.length);
        self.buf = m;
      }
      self.parse();
    };
  };

  RFBClient.prototype.close = function () {
    this.dead = true;
    if (this.ws) { try { this.ws.close(); } catch (e) {} }
  };

  RFBClient.prototype.fail = function (msg) {
    this.onState('error', msg);
    this.close();
  };

  /* ---- 字节读取 ---- */
  RFBClient.prototype.need = function (n) { return this.buf.length - this.off >= n; };
  RFBClient.prototype.view = function () {
    return new DataView(this.buf.buffer, this.buf.byteOffset, this.buf.byteLength);
  };
  RFBClient.prototype.u8 = function () { return this.buf[this.off++]; };
  RFBClient.prototype.u16 = function () {
    var v = (this.buf[this.off] << 8) | this.buf[this.off + 1]; this.off += 2; return v;
  };
  RFBClient.prototype.u32 = function () {
    var v = this.view().getUint32(this.off, false); this.off += 4; return v;
  };
  RFBClient.prototype.i32 = function () {
    var v = this.view().getInt32(this.off, false); this.off += 4; return v;
  };
  RFBClient.prototype.str = function (n) {
    var s = '', end = this.off + n;
    for (var i = this.off; i < end; i++) s += String.fromCharCode(this.buf[i]);
    this.off = end; return s;
  };
  RFBClient.prototype.u16At = function (p) { return (this.buf[p] << 8) | this.buf[p + 1]; };
  RFBClient.prototype.i32At = function (p) {
    return (this.buf[p] << 24) | (this.buf[p + 1] << 16) | (this.buf[p + 2] << 8) | this.buf[p + 3];
  };

  /* ---- 发送 ---- */
  RFBClient.prototype.sendBytes = function (arr) {
    if (!this.ws || this.ws.readyState !== 1) return;
    this.ws.send(new Uint8Array(arr));
  };
  RFBClient.prototype.sendText = function (s) {
    var a = new Uint8Array(s.length);
    for (var i = 0; i < s.length; i++) a[i] = s.charCodeAt(i) & 255;
    this.sendBytes(a);
  };
  RFBClient.prototype.sendPixelFormat = function () {
    var p = REQ_PF;
    this.sendBytes([
      0, 0, 0, 0,
      p.bpp, p.depth, p.bigEndian, p.trueColor,
      (p.redMax >> 8) & 255, p.redMax & 255,
      (p.greenMax >> 8) & 255, p.greenMax & 255,
      (p.blueMax >> 8) & 255, p.blueMax & 255,
      p.redShift, p.greenShift, p.blueShift,
      0, 0, 0
    ]);
  };
  RFBClient.prototype.sendEncodings = function () {
    this.sendBytes([
      2, 0, 0, 3,
      0, 0, 0, 0,            // Raw
      0, 0, 0, 1,            // CopyRect
      255, 255, 255, 0x21    // -223 DesktopSize
    ]);
  };
  RFBClient.prototype.requestUpdate = function (incr) {
    var w = this.fbW, h = this.fbH;
    this.sendBytes([3, incr ? 1 : 0, 0, 0, 0, 0,
      (w >> 8) & 255, w & 255, (h >> 8) & 255, h & 255]);
  };
  RFBClient.prototype.schedule = function () {
    var self = this;
    if (this.pending) return;
    this.pending = true;
    requestAnimationFrame(function () {
      self.pending = false;
      if (self.ws && self.ws.readyState === 1) self.requestUpdate(true);
    });
  };
  RFBClient.prototype.pointer = function (x, y, mask) {
    x = Math.max(0, Math.min(this.fbW - 1, Math.round(x)));
    y = Math.max(0, Math.min(this.fbH - 1, Math.round(y)));
    this.sendBytes([5, mask & 255, (x >> 8) & 255, x & 255, (y >> 8) & 255, y & 255]);
  };
  RFBClient.prototype.key = function (keysym, down) {
    this.sendBytes([4, down ? 1 : 0, 0, 0,
      (keysym >>> 24) & 255, (keysym >>> 16) & 255, (keysym >>> 8) & 255, keysym & 255]);
  };

  /* ---- 状态机 ---- */
  RFBClient.prototype.parse = function () {
    while (!this.dead) {
      var mark = this.off;   // 半包时回滚到这里，避免吞掉已读字节
      if (this.stage === 'version') {
        if (!this.need(12)) { this.off = mark; break; }
        var v = this.str(12);
        if (!/^RFB \d{3}\.\d{3}\n$/.test(v)) { this.fail('不是 RFB 握手：' + JSON.stringify(v)); return; }
        this.sendText('RFB 003.008\n');
        this.stage = 'security';

      } else if (this.stage === 'security') {
        if (!this.need(1)) { this.off = mark; break; }
        var n = this.u8();
        if (n === 0) { this.fail('服务端返回 0 个安全类型'); return; }
        if (!this.need(n)) { this.off = mark; break; }
        var types = [], i;
        for (i = 0; i < n; i++) types.push(this.u8());
        if (types.indexOf(1) >= 0) {
          this.sendBytes([1]);           // SecurityType None
          this.stage = 'secresult';
        } else if (types.indexOf(2) >= 0) {
          this.fail('这个 VNC 要密码（VNC Auth）。请用 -nopw 启动 x11vnc，或改用 RealVNC Viewer。');
          return;
        } else {
          this.fail('不支持的安全类型：' + types.join(',')); return;
        }

      } else if (this.stage === 'secresult') {
        if (!this.need(4)) { this.off = mark; break; }
        var r = this.u32();
        if (r !== 0) {
          if (!this.need(4)) { this.off = mark; break; }
          var l = this.u32();
          if (!this.need(l)) { this.off = mark; break; }
          this.fail('鉴权失败：' + this.str(l)); return;
        }
        this.sendBytes([1]);            // ClientInit: shared
        this.sendPixelFormat();
        this.sendEncodings();
        this.stage = 'serverinit';

      } else if (this.stage === 'serverinit') {
        if (!this.need(24)) { this.off = mark; break; }      // 2+2+16+4
        this.fbW = this.u16(); this.fbH = this.u16();
        // 读掉 ServerInit 里的像素格式（16B）；我们已发 SetPixelFormat，按 REQ_PF 解码
        this.off += 16;
        var nameLen = this.u32();
        if (!this.need(nameLen)) { this.off = mark; break; }
        this.name = this.str(nameLen);
        this.resize(this.fbW, this.fbH);
        this.onState('ready', { w: this.fbW, h: this.fbH, name: this.name });
        this.requestUpdate(false);      // 首帧全量
        this.stage = 'messages';

      } else if (this.stage === 'messages') {
        if (!this.need(1)) { this.off = mark; break; }
        var t = this.u8();
        if (t === 0) {
          if (!this.handleFBUpdate()) { this.off = mark; break; }
        } else if (t === 1) {
          if (!this.skipColourMap()) { this.off = mark; break; }
        } else if (t === 2) {
          /* Bell，忽略 */
        } else if (t === 3) {
          if (!this.skipCutText()) { this.off = mark; break; }
        } else {
          this.fail('未知服务端消息 type=' + t); return;
        }
      } else { this.off = mark; break; }
    }
    if (this.off > 0) { this.buf = this.buf.slice(this.off); this.off = 0; }
  };

  RFBClient.prototype.resize = function (w, h) {
    this.fbW = w; this.fbH = h;
    this.canvas.width = w; this.canvas.height = h;
    this.ctx.fillStyle = '#000'; this.ctx.fillRect(0, 0, w, h);
    this.onResize(w, h);
  };

  RFBClient.prototype.skipColourMap = function () {
    if (!this.need(5)) return false;
    this.off += 1;                    // padding
    this.u16();                       // firstColour
    var n = this.u16();               // nColours
    if (!this.need(n * 6)) return false;
    this.off += n * 6; return true;
  };
  RFBClient.prototype.skipCutText = function () {
    if (!this.need(7)) return false;
    this.off += 3;
    var l = this.u32();
    if (!this.need(l)) return false;
    this.off += l; return true;
  };

  /* 先整条扫描确认数据齐全，再解码，避免半包导致 CopyRect 重复执行 */
  RFBClient.prototype.handleFBUpdate = function () {
    if (!this.need(3)) return false;  // pad(1) + nRects(2)
    var p = this.off;
    var nRects = this.u16At(p + 1);
    var q = p + 3, i;
    for (i = 0; i < nRects; i++) {
      if (q + 12 > this.buf.length) return false;
      var w = this.u16At(q + 4), h = this.u16At(q + 6), e = this.i32At(q + 8);
      q += 12;
      if (e === RAW) q += w * h * (this.pf.bpp >> 3);
      else if (e === COPYRECT) q += 4;
      else if (e < 0) { /* 其它伪编码：无载荷，忽略 */ }
      else { this.fail('收到未声明的编码 ' + e + '（确认 x11vnc 尊重 Raw）'); return false; }
      if (q > this.buf.length) return false;
    }
    if (q > this.buf.length) return false;

    this.off += 3;                    // 消费 pad + nRects
    for (i = 0; i < nRects; i++) {
      var x = this.u16(), y = this.u16(), rw = this.u16(), rh = this.u16(), enc = this.i32();
      if (enc === RAW) this.paintRaw(x, y, rw, rh);
      else if (enc === COPYRECT) {
        var sx = this.u16(), sy = this.u16();
        var tmp = document.createElement('canvas');
        tmp.width = this.fbW; tmp.height = this.fbH;
        tmp.getContext('2d').drawImage(this.canvas, 0, 0);
        this.ctx.drawImage(tmp, sx, sy, rw, rh, x, y, rw, rh);
      } else if (enc === DESKTOPSIZE) {
        this.resize(rw, rh);
      }
    }
    this.schedule();
    return true;
  };

  RFBClient.prototype.paintRaw = function (x, y, w, h) {
    var bytesPP = this.pf.bpp >> 3;
    var n = w * h;
    if (this.off + n * bytesPP > this.buf.length) return;
    var img = this.ctx.createImageData(w, h);
    var dv = this.view(), src = this.off, dst = 0, pf = this.pf;
    var comp = function (v, max, shift) {
      var raw = (v >>> shift) & max;
      return max > 0 ? Math.round(raw * 255 / max) : 0;
    };
    for (var i = 0; i < n; i++) {
      var v;
      if (pf.bpp === 32) v = dv.getUint32(src, true);
      else if (pf.bpp === 16) v = dv.getUint16(src, true);
      else v = dv.getUint8(src);
      src += bytesPP;
      if (pf.trueColor) {
        img.data[dst] = comp(v, pf.redMax, pf.redShift);
        img.data[dst + 1] = comp(v, pf.greenMax, pf.greenShift);
        img.data[dst + 2] = comp(v, pf.blueMax, pf.blueShift);
      } else {
        var g = Math.round(v * 255 / (pf.redMax || 255));
        img.data[dst] = img.data[dst + 1] = img.data[dst + 2] = g;
      }
      img.data[dst + 3] = 255;
      dst += 4;
    }
    this.off = src;
    this.ctx.putImageData(img, x, y);
  };

  global.RFBClient = RFBClient;
})(window);
