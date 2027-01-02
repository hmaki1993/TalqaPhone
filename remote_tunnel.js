const https = require('https');
const http = require('http');
const tls = require('tls');
const fs = require('fs');
const path = require('path');
const crypto = require('crypto');
const { spawn } = require('child_process');
const { Duplex } = require('stream');

const NTFY_HOST = 'ntfy.sh';
const CF_DL_URL = 'https://github.com/cloudflare/cloudflared/releases/latest/download/cloudflared-windows-amd64.exe';

// ==================== E2EE RENDEZVOUS CRYPTO (AES-256-GCM) ====================
function deriveRdv(token) {
  const tok = String(token || '').trim();
  if (!tok) return null;
  const topic = 'tq_' + crypto.createHash('sha256').update('talqa-rdv-topic-v1:' + tok).digest('hex').slice(0, 32);
  const key = crypto.createHash('sha256').update('talqa-rdv-key-v1:' + tok).digest();
  return { topic, askTopic: topic + '_ask', key };
}

function encryptRdvPayload(obj, key) {
  const iv = crypto.randomBytes(12);
  const cipher = crypto.createCipheriv('aes-256-gcm', key, iv);
  const plain = Buffer.from(JSON.stringify(obj), 'utf8');
  const ct = Buffer.concat([cipher.update(plain), cipher.final()]);
  const tag = cipher.getAuthTag();
  return Buffer.concat([iv, ct, tag]).toString('base64url');
}

// ==================== PURE ZERO-DEP RFC-6455 WEBSOCKET -> NODE DUPLEX STREAM ====================
function encodeWsFrame(opcode, payloadBuf) {
  const len = payloadBuf ? payloadBuf.length : 0;
  let hdr;
  if (len < 126) {
    hdr = Buffer.allocUnsafe(2);
    hdr[0] = 0x80 | (opcode & 0x0f);
    hdr[1] = len;
  } else if (len < 65536) {
    hdr = Buffer.allocUnsafe(4);
    hdr[0] = 0x80 | (opcode & 0x0f);
    hdr[1] = 126;
    hdr.writeUInt16BE(len, 2);
  } else {
    hdr = Buffer.allocUnsafe(10);
    hdr[0] = 0x80 | (opcode & 0x0f);
    hdr[1] = 127;
    hdr.writeUInt32BE(Math.floor(len / 0x100000000), 2);
    hdr.writeUInt32BE(len >>> 0, 6);
  }
  return len > 0 ? Buffer.concat([hdr, payloadBuf]) : hdr;
}

class WsDuplexSocket extends Duplex {
  constructor(rawSocket) {
    super({ highWaterMark: 256 * 1024 });
    this._raw = rawSocket;
    this._rxBuf = Buffer.alloc(0);
    this._closed = false;
    this._writing = false;
    this._lastRxAt = Date.now();
    this._drainingRx = false;
    this.isRemoteCloud = true;
    this.remoteAddress = rawSocket.remoteAddress || '';

    rawSocket.setNoDelay(true);
    rawSocket.setKeepAlive(true, 15000);

    rawSocket.on('data', (chunk) => this._onRawData(chunk));
    rawSocket.on('error', () => this._cleanup());
    rawSocket.on('close', () => this._cleanup());
    rawSocket.on('end', () => this._cleanup());

    // Keep Cloudflare edge proxy alive with periodic WebSocket pings (every 25s)
    this._pingTimer = setInterval(() => {
      if (this._closed || this._raw.destroyed || this._writing) return;
      try { this._raw.write(encodeWsFrame(0x9, Buffer.alloc(0))); } catch (_) {}
    }, 25000);
    if (this._pingTimer.unref) this._pingTimer.unref();
  }

  setNoDelay(v) { try { this._raw.setNoDelay(v); } catch (_) {} return this; }
  setKeepAlive(e, d) { try { this._raw.setKeepAlive(e, d); } catch (_) {} return this; }
  setTimeout(ms, cb) { try { this._raw.setTimeout(ms, cb); } catch (_) {} return this; }
  ref() { try { this._raw.ref(); } catch (_) {} return this; }
  unref() { try { this._raw.unref(); } catch (_) {} return this; }

  _onRawData(chunk) {
    if (this._closed) return;
    this._lastRxAt = Date.now();
    this._rxBuf = this._rxBuf.length ? Buffer.concat([this._rxBuf, chunk]) : chunk;
    this._drainRx();
  }

  _drainRx() {
    if (this._closed || this._drainingRx) return;
    this._drainingRx = true;
    try {
      while (!this._closed && this._rxBuf.length >= 2) {
        const b0 = this._rxBuf[0];
        const b1 = this._rxBuf[1];
        const opcode = b0 & 0x0f;
        const masked = (b1 & 0x80) !== 0;
        let payloadLen = b1 & 0x7f;
        let offset = 2;

        if (payloadLen === 126) {
          if (this._rxBuf.length < 4) return;
          payloadLen = this._rxBuf.readUInt16BE(2);
          offset = 4;
        } else if (payloadLen === 127) {
          if (this._rxBuf.length < 10) return;
          const hi = this._rxBuf.readUInt32BE(2);
          const lo = this._rxBuf.readUInt32BE(6);
          payloadLen = hi * 0x100000000 + lo;
          offset = 10;
        }

        if (payloadLen > 16 * 1024 * 1024) {
          this._cleanup();
          return;
        }

        const maskLen = masked ? 4 : 0;
        if (this._rxBuf.length < offset + maskLen + payloadLen) return;

        let payload;
        if (masked) {
          const mask = this._rxBuf.subarray(offset, offset + 4);
          const enc = this._rxBuf.subarray(offset + 4, offset + 4 + payloadLen);
          payload = Buffer.allocUnsafe(payloadLen);
          for (let i = 0; i < payloadLen; i++) payload[i] = enc[i] ^ mask[i & 3];
        } else {
          payload = Buffer.from(this._rxBuf.subarray(offset, offset + payloadLen));
        }

        this._rxBuf = this._rxBuf.subarray(offset + maskLen + payloadLen);
        this._lastRxAt = Date.now();

        if (opcode === 0x8) {
          // Close
          try { this._raw.write(encodeWsFrame(0x8, Buffer.alloc(0))); } catch (_) {}
          this._cleanup();
          return;
        } else if (opcode === 0x9) {
          // Ping -> Pong
          try { this._raw.write(encodeWsFrame(0xA, payload)); } catch (_) {}
        } else if (opcode === 0xA) {
          // Pong -> ignore
        } else if (opcode === 0x2 || opcode === 0x1 || opcode === 0x0) {
          if (payload.length > 0) {
            if (!this.push(payload)) {
              try { this._raw.pause(); } catch (_) {}
              break;
            }
          }
        }
      }
    } finally {
      this._drainingRx = false;
    }
  }

  _read() {
    if (this._closed) return;
    try { if (!this._raw.destroyed) this._raw.resume(); } catch (_) {}
    if (this._rxBuf.length >= 2) {
      setImmediate(() => this._drainRx());
    }
  }

  _write(chunk, encoding, callback) {
    if (this._closed || this._raw.destroyed) {
      return callback(new Error('WebSocket tunnel closed'));
    }
    const buf = Buffer.isBuffer(chunk) ? chunk : Buffer.from(chunk, encoding);
    if (!buf.length) return callback();
    this._writing = true;
    let settled = false;
    const done = (err) => {
      if (settled) return;
      settled = true;
      this._writing = false;
      callback(err);
    };
    try {
      const CHUNK = 128 * 1024;
      let pos = 0;
      const writeNext = () => {
        while (pos < buf.length) {
          if (this._closed || this._raw.destroyed) return done(new Error('WebSocket tunnel closed'));
          const slice = buf.subarray(pos, Math.min(buf.length, pos + CHUNK));
          pos += slice.length;
          const ok = this._raw.write(encodeWsFrame(0x2, slice));
          if (!ok) {
            const onDrain = () => { cleanupWait(); if (pos >= buf.length) done(); else writeNext(); };
            const onClose = () => { cleanupWait(); done(new Error('WebSocket tunnel closed')); };
            const onErr = (err) => { cleanupWait(); done(err || new Error('WebSocket write error')); };
            const cleanupWait = () => {
              this._raw.removeListener('drain', onDrain);
              this._raw.removeListener('close', onClose);
              this._raw.removeListener('error', onErr);
            };
            this._raw.once('drain', onDrain);
            this._raw.once('close', onClose);
            this._raw.once('error', onErr);
            return;
          }
        }
        done();
      };
      writeNext();
    } catch (e) {
      done(e);
    }
  }

  _final(callback) {
    try { if (!this._closed && !this._raw.destroyed) this._raw.write(encodeWsFrame(0x8, Buffer.alloc(0))); } catch (_) {}
    this._cleanup();
    callback();
  }

  _destroy(err, callback) {
    this._cleanup();
    callback(err);
  }

  _cleanup() {
    if (this._closed) return;
    this._closed = true;
    clearInterval(this._pingTimer);
    try { this.push(null); } catch (_) {}
    try { if (!this._raw.destroyed) this._raw.destroy(); } catch (_) {}
    if (!this.destroyed) {
      try { this.destroy(); } catch (_) {}
    }
  }
}

function upgradeToWsDuplex(req, socket) {
  const key = req.headers['sec-websocket-key'];
  if (!key) return null;
  const accept = crypto
    .createHash('sha1')
    .update(key + '258EAFA5-E914-47DA-95CA-C5AB0DC85B11')
    .digest('base64');
  try {
    socket.setNoDelay(true);
    socket.write(
      'HTTP/1.1 101 Switching Protocols\r\n' +
      'Upgrade: websocket\r\n' +
      'Connection: Upgrade\r\n' +
      'Sec-WebSocket-Accept: ' + accept + '\r\n\r\n'
    );
  } catch (_) {
    try { socket.destroy(); } catch (__) {}
    return null;
  }
  return new WsDuplexSocket(socket);
}

// ==================== REMOTE TUNNEL MANAGER (CLOUDFLARED + E2EE NTFY RENDEZVOUS) ====================
function createRemoteTunnelManager(opts) {
  const {
    baseDir,
    port = 8780,
    getToken,
    getPcLanIp,
    getPcDisplayName,
    onUrlChanged = () => {}
  } = opts;

  const cfBin = path.join(baseDir, 'bin', 'cloudflared.exe');
  let cfProc = null;
  let remoteUrl = '';
  let remoteEdgeIp = '';
  let remoteUrlAt = 0;
  let alive = true;
  let restartTimer = null;
  let republishTimer = null;
  let healthTimer = null;
  let healthChecking = false;
  let healthFailStreak = 0;
  let lastHealthTickAt = Date.now();
  let askReq = null;
  let askIdleTimer = null;
  let askReconnectTimer = null;
  let lastAskRepublishAt = 0;
  let backoffMs = 2000;
  let downloadingCf = false;
  let launchingCf = false;
  let lastPublishedKey = '';

  function downloadCloudflaredIfNeeded() {
    return new Promise((resolve) => {
      if (fs.existsSync(cfBin) && fs.statSync(cfBin).size > 5 * 1024 * 1024) return resolve(true);
      if (downloadingCf) return resolve(false);
      downloadingCf = true;
      const binDir = path.dirname(cfBin);
      try { fs.mkdirSync(binDir, { recursive: true }); } catch (_) {}
      const part = cfBin + '.part';
      const fetchUrl = (urlStr, depth) => {
        if (depth > 5 || !alive) { downloadingCf = false; return resolve(false); }
        const req = https.get(urlStr, { headers: { 'User-Agent': 'TalqaPhone/1.4' }, timeout: 60000 }, (res) => {
          if ([301, 302, 303, 307, 308].includes(res.statusCode) && res.headers.location) {
            res.resume();
            return fetchUrl(res.headers.location, depth + 1);
          }
          if (res.statusCode !== 200) {
            res.resume();
            downloadingCf = false;
            return resolve(false);
          }
          const ws = fs.createWriteStream(part);
          let aborted = false;
          const failDl = () => {
            if (aborted) return;
            aborted = true;
            try { ws.destroy(); } catch (_) {}
            try { fs.unlinkSync(part); } catch (_) {}
            downloadingCf = false;
            resolve(false);
          };
          res.on('error', failDl);
          res.on('aborted', failDl);
          res.pipe(ws);
          ws.on('finish', () => {
            if (aborted || !res.complete) return failDl();
            ws.close(() => {
              try {
                if (fs.existsSync(cfBin)) fs.unlinkSync(cfBin);
                fs.renameSync(part, cfBin);
                downloadingCf = false;
                resolve(true);
              } catch (_) {
                failDl();
              }
            });
          });
          ws.on('error', failDl);
        });
        req.on('error', () => { downloadingCf = false; resolve(false); });
        req.on('timeout', () => { try { req.destroy(); } catch (_) {} downloadingCf = false; resolve(false); });
      };
      fetchUrl(CF_DL_URL, 0);
    });
  }

  function resolveViaDoHOnce(dohHost, dohPath) {
    return new Promise((resolve) => {
      const req = https.get({
        hostname: dohHost,
        port: 443,
        path: dohPath,
        headers: { 'Accept': 'application/dns-json' },
        timeout: 4500
      }, (res) => {
        let b = '';
        res.on('data', c => b += c);
        res.on('end', () => {
          try {
            const j = JSON.parse(b);
            const ans = (j.Answer || []).find(a => a && a.type === 1 && a.data);
            resolve(ans ? String(ans.data).trim() : '');
          } catch (_) { resolve(''); }
        });
      });
      req.on('error', () => resolve(''));
      req.on('timeout', () => { try { req.destroy(); } catch (_) {} resolve(''); });
    });
  }

  async function resolveViaDoH(host) {
    let ip = await resolveViaDoHOnce('1.1.1.1', '/dns-query?name=' + encodeURIComponent(host) + '&type=A');
    if (!ip) ip = await resolveViaDoHOnce('dns.google', '/resolve?name=' + encodeURIComponent(host) + '&type=A');
    return ip;
  }

  function publishEncryptedEndpoint(force = false) {
    if (!alive || !remoteUrl) return;
    const token = getToken();
    const rdv = deriveRdv(token);
    if (!rdv) return;

    const lan = getPcLanIp ? getPcLanIp() : '';
    const pubKey = `${rdv.topic}|${remoteUrl}|${remoteEdgeIp}|${lan}`;
    if (!force && pubKey === lastPublishedKey) return;

    const payload = encryptRdvPayload({
      u: remoteUrl,
      ip: remoteEdgeIp || '',
      lan,
      p: port,
      n: getPcDisplayName ? getPcDisplayName() : 'PC',
      ts: Date.now()
    }, rdv.key);

    const body = Buffer.from(payload, 'utf8');

    // Channel 1 (Primary): HTTPS port 443 KV (textdb.dev — ~170ms from Egypt, never blocked!)
    try {
      const kvReq = https.request({
        hostname: 'textdb.dev',
        port: 443,
        path: '/api/data/' + encodeURIComponent(rdv.topic),
        method: 'POST',
        headers: {
          'Content-Type': 'text/plain',
          'Content-Length': body.length
        },
        timeout: 6500
      }, (res) => {
        res.resume();
        if (res.statusCode >= 200 && res.statusCode < 300) {
          lastPublishedKey = pubKey;
        }
      });
      kvReq.on('error', () => {});
      kvReq.on('timeout', () => { try { kvReq.destroy(); } catch (_) {} });
      kvReq.write(body);
      kvReq.end();
    } catch (_) {}

    // Channel 2 (Backup): HiveMQ MQTT-over-TLS Retained Message (port 8883 — global & unblocked!)
    publishMqttRetain('broker.hivemq.com', 8883, 'talqa/v1/' + rdv.topic, payload, () => {
      lastPublishedKey = pubKey;
    });

    // Channel 3 (Legacy fallback): ntfy.sh
    try {
      const req = https.request({
        hostname: NTFY_HOST,
        port: 443,
        path: '/' + rdv.topic,
        method: 'POST',
        headers: {
          'Content-Type': 'text/plain',
          'Content-Length': body.length,
          'Title': 't',
          'Cache': 'yes'
        },
        timeout: 6500
      }, (res) => {
        res.resume();
        if (res.statusCode >= 200 && res.statusCode < 300) {
          lastPublishedKey = pubKey;
        }
      });
      req.on('error', () => {});
      req.on('timeout', () => { try { req.destroy(); } catch (_) {} });
      req.write(body);
      req.end();
    } catch (_) {}
  }

  function mqttEncStr(s) {
    const b = Buffer.from(s, 'utf8');
    return Buffer.concat([Buffer.from([(b.length >> 8) & 0xff, b.length & 0xff]), b]);
  }
  function mqttEncRemLen(n) {
    const out = [];
    do {
      let d = n % 128; n = Math.floor(n / 128);
      if (n > 0) d |= 0x80;
      out.push(d);
    } while (n > 0);
    return Buffer.from(out);
  }
  function publishMqttRetain(host, mPort, topic, msg, onOk) {
    try {
      const cid = 'tq_p_' + crypto.randomBytes(4).toString('hex');
      const connBody = Buffer.concat([mqttEncStr('MQTT'), Buffer.from([4, 2, 0, 20]), mqttEncStr(cid)]);
      const connPkt = Buffer.concat([Buffer.from([0x10]), mqttEncRemLen(connBody.length), connBody]);
      const pubBody = Buffer.concat([mqttEncStr(topic), Buffer.from(msg, 'utf8')]);
      const pubPkt = Buffer.concat([Buffer.from([0x31]), mqttEncRemLen(pubBody.length), pubBody]); // QoS0 + RETAIN

      let done = false;
      const sock = tls.connect({ host, port: mPort, servername: host, timeout: 5500 }, () => {
        try { sock.write(connPkt); } catch (_) {}
      });
      const finish = () => { if (!done) { done = true; try { sock.destroy(); } catch (_) {} } };
      sock.on('data', (d) => {
        if (!done && d && d.length >= 2 && d[0] === 0x20) {
          try {
            sock.write(pubPkt, () => {
              if (onOk) try { onOk(); } catch (_) {}
              setTimeout(finish, 180);
            });
          } catch (_) { finish(); }
        }
      });
      sock.on('error', finish);
      sock.on('timeout', finish);
      setTimeout(finish, 6500).unref();
    } catch (_) {}
  }

  function startAskListener() {
    if (!alive) return;
    stopAskListener();
    const token = getToken();
    const rdv = deriveRdv(token);
    if (!rdv) return;

    try {
      const req = https.get({
        hostname: NTFY_HOST,
        port: 443,
        path: '/' + rdv.askTopic + '/json',
        headers: { 'Accept': 'application/x-ndjson', 'User-Agent': 'TalqaPhone/1.4' }
      }, (res) => {
        if (res.statusCode !== 200) {
          res.resume();
          scheduleAskReconnect(15000);
          return;
        }
        let buf = '';
        const resetIdle = () => {
          clearTimeout(askIdleTimer);
          askIdleTimer = setTimeout(() => { try { req.destroy(); } catch (_) {} }, 90000);
          if (askIdleTimer.unref) askIdleTimer.unref();
        };
        resetIdle();
        res.on('data', (chunk) => {
          resetIdle();
          buf += chunk.toString('utf8');
          if (buf.length > 262144) buf = buf.slice(-65536);
          const lines = buf.split('\n');
          buf = lines.pop() || '';
          for (const line of lines) {
            const s = line.trim();
            if (!s) continue;
            try {
              const ev = JSON.parse(s);
              if (ev && ev.event === 'message' && ev.message) {
                const nowMs = Date.now();
                if (nowMs - lastAskRepublishAt >= 15000) {
                  lastAskRepublishAt = nowMs;
                  publishEncryptedEndpoint(true);
                }
              }
            } catch (_) {}
          }
        });
        const onAskEnd = (delayMs) => { clearTimeout(askIdleTimer); askIdleTimer = null; scheduleAskReconnect(delayMs); };
        res.on('end', () => onAskEnd(5000));
        res.on('close', () => onAskEnd(5000));
        res.on('error', () => onAskEnd(10000));
      });
      req.on('error', () => { clearTimeout(askIdleTimer); askIdleTimer = null; scheduleAskReconnect(15000); });
      askReq = req;
    } catch (_) {
      scheduleAskReconnect(15000);
    }
  }

  function stopAskListener() {
    clearTimeout(askReconnectTimer);
    clearTimeout(askIdleTimer);
    askIdleTimer = null;
    if (askReq) {
      try { askReq.destroy(); } catch (_) {}
      askReq = null;
    }
  }

  function scheduleAskReconnect(ms) {
    if (!alive) return;
    clearTimeout(askReconnectTimer);
    askReconnectTimer = setTimeout(() => startAskListener(), ms);
    if (askReconnectTimer.unref) askReconnectTimer.unref();
  }

  async function launchCloudflared() {
    if (!alive || launchingCf) return;
    if (cfProc && !cfProc.killed) return;
    launchingCf = true;
    clearTimeout(restartTimer);
    restartTimer = null;
    let ready = false;
    try {
      ready = await downloadCloudflaredIfNeeded();
    } finally {
      launchingCf = false;
    }
    if (!ready || !alive) {
      clearTimeout(restartTimer);
      restartTimer = setTimeout(() => launchCloudflared(), 20000);
      if (restartTimer.unref) restartTimer.unref();
      return;
    }

    try {
      const p = spawn(cfBin, [
        'tunnel',
        '--url', `http://127.0.0.1:${port}`,
        '--no-autoupdate',
        '--protocol', 'http2',
        '--edge-ip-version', '4'
      ], {
        windowsHide: true,
        stdio: ['ignore', 'pipe', 'pipe']
      });
      cfProc = p;
      let gotUrlForProc = false;
      const startupWatchdog = setTimeout(() => {
        if (alive && cfProc === p && !gotUrlForProc) {
          try { p.kill(); } catch (_) {}
        }
      }, 25000);
      if (startupWatchdog.unref) startupWatchdog.unref();

      let logBuf = '';
      const handleLog = (chunk) => {
        logBuf += chunk.toString('utf8');
        if (logBuf.length > 8192) logBuf = logBuf.slice(-4096);
        const matches = logBuf.match(/https:\/\/[a-z0-9-]+\.trycloudflare\.com/gi);
        const foundUrl = matches && matches.length ? matches[matches.length - 1] : '';
        if (foundUrl && foundUrl !== remoteUrl) {
          gotUrlForProc = true;
          clearTimeout(startupWatchdog);
          remoteUrl = foundUrl;
          remoteEdgeIp = '';
          remoteUrlAt = Date.now();
          healthFailStreak = 0;
          backoffMs = 2000;
          lastPublishedKey = '';
          (async () => {
            const host = new URL(foundUrl).host;
            for (let attempt = 0; attempt < 6; attempt++) {
              await new Promise(r => setTimeout(r, 2500));
              if (!alive || remoteUrl !== foundUrl) return;
              try {
                const ip = await resolveViaDoH(host);
                if (ip) {
                  remoteEdgeIp = ip;
                  break;
                }
              } catch (_) {}
            }
            if (!alive || remoteUrl !== foundUrl) return;
            publishEncryptedEndpoint(true);
            try { onUrlChanged(remoteUrl); } catch (_) {}

            // If Cloudflare took >15s to propagate DNS, keep polling DoH in background
            // and re-publish as soon as remoteEdgeIp is available so mobile bypasses stale NXDOMAIN!
            if (!remoteEdgeIp) {
              for (let late = 0; late < 24; late++) {
                await new Promise(r => setTimeout(r, 10000));
                if (!alive || remoteUrl !== foundUrl || remoteEdgeIp) return;
                try {
                  const ip = await resolveViaDoH(host);
                  if (ip) {
                    remoteEdgeIp = ip;
                    publishEncryptedEndpoint(true);
                    try { onUrlChanged(remoteUrl); } catch (_) {}
                    return;
                  }
                } catch (_) {}
              }
            }
          })();
        }
      };
      p.stdout.on('data', handleLog);
      p.stderr.on('data', handleLog);
      const scheduleCfRestart = () => {
        clearTimeout(startupWatchdog);
        if (cfProc === p) cfProc = null;
        if (!alive) return;
        clearTimeout(restartTimer);
        const wait = backoffMs;
        backoffMs = Math.min(backoffMs * 2, 30000);
        restartTimer = setTimeout(() => launchCloudflared(), wait);
        if (restartTimer.unref) restartTimer.unref();
      };
      p.on('exit', scheduleCfRestart);
      p.on('error', scheduleCfRestart);
    } catch (_) {}
  }

  function probeTunnelOnce(urlStr, edgeIp) {
    return new Promise((resolve) => {
      try {
        const u = new URL(urlStr);
        const host = u.hostname;
        const connectHost = edgeIp || host;
        const req = https.request({
          host: connectHost,
          port: 443,
          servername: host,
          path: '/api/pc-remote/info',
          method: 'GET',
          headers: {
            'Host': host,
            'User-Agent': 'TalqaPhone-Watchdog/1.0',
            'Connection': 'close'
          },
          timeout: 6500
        }, (res) => {
          const code = res.statusCode || 0;
          res.resume();
          // Any response < 500 (including 401 Unauthorized) proves traffic reached our local server.js through Cloudflare!
          resolve({ ok: code > 0 && code < 500, code });
        });
        req.on('error', () => resolve({ ok: false, code: 0 }));
        req.on('timeout', () => { try { req.destroy(); } catch (_) {} resolve({ ok: false, code: 0 }); });
        req.end();
      } catch (_) {
        resolve({ ok: false, code: 0 });
      }
    });
  }

  async function runTunnelHealthCheck() {
    if (!alive || healthChecking || launchingCf) return;
    if (!cfProc || cfProc.killed || !remoteUrl) return;
    // Allow 22s grace period after a fresh tunnel starts for Cloudflare Edge propagation
    if (Date.now() - remoteUrlAt < 22000) return;

    healthChecking = true;
    try {
      const targetUrl = remoteUrl;
      const targetProc = cfProc;
      let edgeIp = remoteEdgeIp;
      if (!edgeIp) {
        try {
          edgeIp = await resolveViaDoH(new URL(targetUrl).hostname);
          if (edgeIp && remoteUrl === targetUrl) {
            remoteEdgeIp = edgeIp;
            publishEncryptedEndpoint(true);
          }
        } catch (_) {}
      }
      const res = await probeTunnelOnce(targetUrl, edgeIp);
      if (!alive || cfProc !== targetProc || remoteUrl !== targetUrl) return;

      if (res.ok) {
        healthFailStreak = 0;
        return;
      }

      // First failure -> fast confirmation probe after 6s to ignore momentary Wi-Fi blips
      healthFailStreak++;
      if (healthFailStreak < 2) {
        await new Promise(r => setTimeout(r, 6000));
        if (!alive || cfProc !== targetProc || remoteUrl !== targetUrl) return;
        const retry = await probeTunnelOnce(targetUrl, edgeIp);
        if (retry.ok) {
          healthFailStreak = 0;
          return;
        }
        healthFailStreak++;
      }

      // Confirmed zombie tunnel (e.g. HTTP 530 / 502 / dead edge) -> kill & auto-respawn immediately!
      if (alive && cfProc === targetProc && !targetProc.killed) {
        healthFailStreak = 0;
        backoffMs = 1500;
        remoteUrl = '';
        remoteEdgeIp = '';
        lastPublishedKey = '';
        try { targetProc.kill('SIGKILL'); } catch (_) {
          try { targetProc.kill(); } catch (__) {}
        }
      }
    } finally {
      healthChecking = false;
    }
  }

  function start() {
    launchCloudflared();
    startAskListener();
    // Refresh E2EE rendezvous every 25 min so retained/KV entries stay fresh 24/7
    republishTimer = setInterval(() => {
      if (alive && remoteUrl) publishEncryptedEndpoint(true);
    }, 25 * 60 * 1000);
    if (republishTimer.unref) republishTimer.unref();

    // Auto-Heal Watchdog: verify tunnel reachability from outside every 45s (and immediately after PC wake from sleep)
    lastHealthTickAt = Date.now();
    healthTimer = setInterval(() => {
      const now = Date.now();
      const wokeFromSleep = (now - lastHealthTickAt) > 120000;
      lastHealthTickAt = now;
      if (wokeFromSleep) {
        setTimeout(() => runTunnelHealthCheck(), 3500);
      } else {
        runTunnelHealthCheck();
      }
    }, 45000);
    if (healthTimer.unref) healthTimer.unref();
  }

  function onTokenChanged() {
    lastPublishedKey = '';
    startAskListener();
    if (remoteUrl) publishEncryptedEndpoint(true);
  }

  function getRemoteUrl() {
    return remoteUrl;
  }

  function getRemoteEdgeIp() {
    return remoteEdgeIp;
  }

  function shutdown() {
    alive = false;
    clearTimeout(restartTimer);
    clearInterval(republishTimer);
    clearInterval(healthTimer);
    stopAskListener();
    if (cfProc && !cfProc.killed) {
      try { cfProc.kill(); } catch (_) {}
    }
    cfProc = null;
  }

  return {
    start,
    shutdown,
    onTokenChanged,
    getRemoteUrl,
    getRemoteEdgeIp,
    publishNow: () => publishEncryptedEndpoint(true),
    upgradeToWsDuplex
  };
}

module.exports = {
  createRemoteTunnelManager,
  upgradeToWsDuplex,
  deriveRdv,
  encryptRdvPayload
};
