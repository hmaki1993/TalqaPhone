const http = require('http');
const https = require('https');
const net = require('net');
const dgram = require('dgram');
const zlib = require('zlib');
const crypto = require('crypto');
const fs = require('fs');
const fsp = fs.promises;
const path = require('path');
const os = require('os');
try { os.setPriority(process.pid, os.constants.priority.PRIORITY_ABOVE_NORMAL); } catch (_) {}
const { execFile, execFileSync, spawn } = require('child_process');
const { createConnectionManager } = require('./connection_manager');
const { createRemoteTunnelManager, upgradeToWsDuplex } = require('./remote_tunnel');

process.on('uncaughtException', (err) => {
  try { console.error('[uncaughtException]', err && err.stack ? err.stack : err); } catch (_) {}
});
process.on('unhandledRejection', (err) => {
  try { console.error('[unhandledRejection]', err && err.stack ? err.stack : err); } catch (_) {}
});

const PORT = 8780;
const DISCOVERY_PORT = 8781;
const SCRCPY_CANDIDATES = [
  path.join(__dirname, 'bin', 'scrcpy'),
  path.join(path.dirname(__dirname), 'TalqaPhone_Release', 'bin', 'scrcpy'),
  'F:\\scrcpy-win64-v3.3.4'
];
const SCRCPY_DIR = SCRCPY_CANDIDATES.find(d => fs.existsSync(path.join(d, 'adb.exe'))) || SCRCPY_CANDIDATES[0];
const ADB_EXE = path.join(SCRCPY_DIR, 'adb.exe');
const SCRCPY_EXE = path.join(SCRCPY_DIR, 'scrcpy.exe');
const SCRCPY_SERVER = path.join(SCRCPY_DIR, 'scrcpy-server');
const IP_FILE = path.join(__dirname, 'ip.txt');
const COMPANION_FILE = path.join(__dirname, 'companion.json');
const CACHE_DIR = path.join(os.tmpdir(), 'TalqaPhoneCache');
const DOWNLOAD_DIR = path.join(os.homedir(), 'Downloads', 'TalqaPhone');

fs.mkdirSync(CACHE_DIR, { recursive: true });
fs.mkdirSync(DOWNLOAD_DIR, { recursive: true });

async function pruneDiskCache() {
  const MAX_CACHE_BYTES = 500 * 1024 * 1024;
  const subMaxAgeMs = 6 * 3600 * 1000;
  const now = Date.now();
  try {
    for (const sub of ['scans', 'drag_stage', 'clip_files']) {
      const subDir = path.join(CACHE_DIR, sub);
      const entries = await fsp.readdir(subDir, { withFileTypes: true }).catch(() => []);
      for (const ent of entries) {
        const full = path.join(subDir, ent.name);
        const st = await fsp.stat(full).catch(() => null);
        if (st && (now - st.mtimeMs) > subMaxAgeMs) {
          await fsp.rm(full, { recursive: true, force: true }).catch(() => {});
        }
      }
    }
    const entries = await fsp.readdir(CACHE_DIR, { withFileTypes: true }).catch(() => []);
    const files = [];
    let total = 0;
    for (const ent of entries) {
      if (!ent.isFile()) continue;
      if (ent.name === 'last_clip.json' || ent.name === 'albums_cache.json') continue;
      const full = path.join(CACHE_DIR, ent.name);
      const st = await fsp.stat(full).catch(() => null);
      if (st) {
        total += st.size;
        files.push({ full, size: st.size, mtimeMs: st.mtimeMs });
      }
    }
    if (total > MAX_CACHE_BYTES) {
      files.sort((a, b) => a.mtimeMs - b.mtimeMs);
      for (const f of files) {
        if (total <= MAX_CACHE_BYTES * 0.75) break;
        await fsp.unlink(f.full).catch(() => {});
        total -= f.size;
      }
    }
  } catch (_) {}
}
setTimeout(() => { pruneDiskCache(); }, 5000);
setInterval(() => { pruneDiskCache(); }, 3600 * 1000);

const sseClients = new Set();
function broadcastSse(event, data) {
  if (!sseClients.size) return;
  const payload = `event: ${event}\ndata: ${JSON.stringify(data || {})}\n\n`;
  for (const c of sseClients) {
    try {
      if (!c.writableEnded && !c.destroyed) c.write(payload);
      else sseClients.delete(c);
    } catch (_) { sseClients.delete(c); }
  }
}
setInterval(() => {
  for (const c of sseClients) {
    try {
      if (!c.writableEnded && !c.destroyed) c.write(': ping\n\n');
      else sseClients.delete(c);
    } catch (_) { sseClients.delete(c); }
  }
}, 25000);

let pcDisplayName = os.hostname();
try {
  execFile('powershell.exe', ['-NoProfile', '-Command', '(Get-CimInstance Win32_ComputerSystem).Model'], { timeout: 4000, windowsHide: true }, (err, out) => {
    const m = (!err && out) ? out.toString().trim() : '';
    if (m && m.length > 2 && !/^system product|to be filled/i.test(m)) pcDisplayName = m;
  });
} catch (_) {}

// ==================== UNIFIED CONNECTION MANAGER (Wi-Fi + USB + ADB + MTP) ====================
const MTP_BRIDGE_EXE = path.join(__dirname, 'mtp_bridge.exe');

function sanitizePipeArg(s) {
  return String(s || '').replace(/[\r\n|]/g, ' ');
}

function sanitizeWinName(name) {
  return String(name || 'file').replace(/[<>:"/\\|?*\x00-\x1f]/g, '_').replace(/[. ]+$/, '') || 'file';
}

function contentDispositionHeader(fname) {
  const safeAscii = String(fname || 'file').replace(/[^\x20-\x7e]/g, '_').replace(/["\\]/g, '_');
  const encoded = encodeURIComponent(String(fname || 'file')).replace(/['()*]/g, c => '%' + c.charCodeAt(0).toString(16).toUpperCase());
  return `attachment; filename="${safeAscii}"; filename*=UTF-8''${encoded}`;
}

function sendGzipJson(req, res, obj, code = 200) {
  const body = Buffer.from(JSON.stringify(obj), 'utf8');
  const ae = String(req.headers['accept-encoding'] || '');
  if (body.length > 2048 && /\bgzip\b/i.test(ae)) {
    zlib.gzip(body, { level: 4 }, (err, gz) => {
      if (err) {
        res.writeHead(code, { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store' });
        res.end(body);
        return;
      }
      res.writeHead(code, {
        'Content-Type': 'application/json; charset=utf-8',
        'Content-Encoding': 'gzip',
        'Vary': 'Accept-Encoding',
        'Cache-Control': 'no-store'
      });
      res.end(gz);
    });
    return;
  }
  res.writeHead(code, { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store' });
  res.end(body);
}

function normalizeSdPath(p) {
  if (typeof p !== 'string') return '';
  let clean = p.trim().replace(/\\/g, '/');
  if (clean === '/sdcard/' || clean === '/sdcard') return '/sdcard';
  clean = path.posix.normalize(clean).replace(/\/+$/, '');
  if (clean === '/sdcard' || clean.startsWith('/sdcard/')) return clean;
  return '';
}

function shQuote(s) {
  return "'" + String(s).replace(/'/g, "'\\''") + "'";
}

function isLocalRequest(req) {
  if (req && req.headers && (req.headers['cf-connecting-ip'] || req.headers['cf-ray'] || req.headers['x-forwarded-for'])) {
    return false;
  }
  const addr = (req.socket && req.socket.remoteAddress) || '';
  return addr === '127.0.0.1' || addr === '::1' || addr === '::ffff:127.0.0.1';
}

function isAllowedOrigin(req) {
  const origin = req.headers.origin;
  if (!origin) return true;
  return /^https?:\/\/(127\.0\.0\.1|localhost):8780$/i.test(origin);
}

function isAllowedHost(req) {
  const host = String((req && req.headers && req.headers.host) || '').trim().toLowerCase();
  if (!host) return true;
  const h = host.replace(/^\[([^\]]+)\](:\d+)?$/, '$1').replace(/:\d+$/, '');
  if (h === '127.0.0.1' || h === 'localhost' || h === '::1') return true;
  const m = h.match(/^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$/);
  if (!m) return false;
  const a = Number(m[1]), b = Number(m[2]), c = Number(m[3]), d = Number(m[4]);
  if (a > 255 || b > 255 || c > 255 || d > 255) return false;
  return a === 10 || (a === 172 && b >= 16 && b <= 31) || (a === 192 && b === 168) || (a === 169 && b === 254);
}

const WEB_SESSION_TTL_MS = 6 * 60 * 60 * 1000;
const webSessions = new Map();

function isAllowedWebRemoteOrigin(req) {
  const origin = String((req && req.headers && req.headers.origin) || '').trim();
  if (!origin) return true;
  if (/^https?:\/\/(127\.0\.0\.1|localhost)(:\d+)?$/i.test(origin)) return true;
  if (/^https?:\/\/(192\.168\.\d{1,3}\.\d{1,3}|10\.\d{1,3}\.\d{1,3}\.\d{1,3}|172\.(1[6-9]|2\d|3[01])\.\d{1,3}\.\d{1,3}):8780$/i.test(origin)) return true;
  if (/^https:\/\/hmaki1993\.github\.io$/i.test(origin)) return true;
  if (/^https:\/\/[a-z0-9-]+\.trycloudflare\.com$/i.test(origin)) return true;
  return false;
}

function pruneWebSessions() {
  const now = Date.now();
  for (const [tok, sess] of webSessions.entries()) {
    if (!sess || sess.expiresAt <= now) {
      webSessions.delete(tok);
      if (sess && sess.sockets) {
        for (const ws of sess.sockets) { try { ws.destroy(); } catch (_) {} }
        sess.sockets.clear();
      }
    }
  }
}

function getValidWebSession(tok) {
  if (typeof tok !== 'string' || !tok.startsWith('wt_')) return null;
  pruneWebSessions();
  for (const [storedTok, sess] of webSessions.entries()) {
    if (safeTokenEqual(tok, storedTok)) return sess;
  }
  return null;
}

function revokeWebSession(idOrAll) {
  let revoked = 0;
  for (const [tok, sess] of Array.from(webSessions.entries())) {
    if (idOrAll === true || (sess && sess.id === idOrAll)) {
      webSessions.delete(tok);
      revoked++;
      if (sess && sess.sockets) {
        for (const ws of sess.sockets) { try { ws.destroy(); } catch (_) {} }
        sess.sockets.clear();
      }
    }
  }
  return revoked;
}

function trackWebSessionSocket(req, ws) {
  const sess = req && req._webSession;
  if (!sess || !ws) return;
  sess.sockets.add(ws);
  const untrack = () => { try { sess.sockets.delete(ws); } catch (_) {} };
  ws.on('close', untrack);
  ws.on('error', untrack);
}

function isAuthorizedPcWs(req) {
  const reqUrl = String((req && req.url) || '');
  let qTok = '';
  try { qTok = new URL(reqUrl, 'http://127.0.0.1').searchParams.get('token') || ''; } catch (_) {}
  const tok = (req && req.headers && req.headers['x-talqa-token']) || qTok || '';
  if (safeTokenEqual(tok, companionState.token)) {
    if (req && req.headers && req.headers.origin && !isAllowedOrigin(req)) return false;
    return true;
  }
  const webSess = getValidWebSession(tok);
  if (webSess && isAllowedWebRemoteOrigin(req)) {
    req._webSession = webSess;
    return true;
  }
  if (req && req.headers && req.headers.origin && !isAllowedOrigin(req)) return false;
  return isLocalRequest(req) && isAllowedHost(req) && isAllowedOrigin(req);
}

function isProtectedPcDeletePath(resolved) {
  const lower = String(resolved || '').toLowerCase().replace(/[\\/]+$/, '');
  if (!lower || lower.length <= 2 || /^[a-z]:$/.test(lower)) return true;
  const home = os.homedir().toLowerCase().replace(/[\\/]+$/, '');
  if (lower === home || lower === 'c:\\users') return true;
  const blockedPrefixes = ['c:\\windows', 'c:\\program files', 'c:\\program files (x86)', 'c:\\programdata'];
  return blockedPrefixes.some(bp => lower === bp || lower.startsWith(bp + '\\'));
}

function safeTokenEqual(a, b) {
  if (typeof a !== 'string' || typeof b !== 'string' || !a || !b) return false;
  const ba = Buffer.from(a, 'utf8');
  const bb = Buffer.from(b, 'utf8');
  if (ba.length !== bb.length) return false;
  return crypto.timingSafeEqual(ba, bb);
}

function safeStreamFile(res, filePath) {
  const stream = fs.createReadStream(filePath);
  stream.on('error', () => {
    if (!res.headersSent) res.writeHead(404);
    if (!res.writableEnded) res.end();
  });
  res.on('close', () => { try { stream.destroy(); } catch (_) {} });
  stream.pipe(res);
}

const conn = createConnectionManager({
  companionFile: COMPANION_FILE,
  ipFile: IP_FILE,
  adbExe: ADB_EXE,
  mtpBridgeExe: MTP_BRIDGE_EXE,
  port: PORT,
  getPcDisplayName: () => pcDisplayName,
  sanitizePipeArg,
  onStatusChange: (st) => broadcastSse('status', Object.assign({}, st, { autoSyncScreenshots, lastSeenScreenshot })),
  onInvalidateCache: () => { if (typeof invalidateDirCache === 'function') invalidateDirCache(); },
  onTokenChanged: () => { if (typeof remoteTunnel !== 'undefined' && remoteTunnel) remoteTunnel.onTokenChanged(); }
});

const remoteTunnel = createRemoteTunnelManager({
  baseDir: __dirname,
  port: PORT,
  getToken: () => conn.companionState.token,
  getPcLanIp: () => conn.getPcLanIp(),
  getPcDisplayName: () => pcDisplayName,
  onUrlChanged: (url) => {
    broadcastSse('status', Object.assign({}, conn.getStatusSnapshot({ autoSyncScreenshots, lastSeenScreenshot }), { remoteUrl: url }));
  }
});
remoteTunnel.start();

const {
  companionState,
  saveCompanionState,
  readSavedIp,
  writeSavedIp,
  getPcLanIp,
  runAdb,
  getActiveSerial,
  sendMtpCmd,
  getMtpDevice,
  makePhoneHttpOptions,
  companionReq,
  companionJson,
  companionDownloadToFile,
  companionUploadFile,
  wpdPullFile,
  wpdDeleteFile,
  probeWpdUsb,
  getCompanion,
  getLiveTunnelCount
} = conn;

function getMime(filename) {
  const ext = path.extname(filename).toLowerCase();
  const map = {
    '.jpg': 'image/jpeg', '.jpeg': 'image/jpeg', '.png': 'image/png',
    '.webp': 'image/webp', '.gif': 'image/gif', '.bmp': 'image/bmp',
    '.mp4': 'video/mp4', '.webm': 'video/webm', '.mkv': 'video/x-matroska', '.mov': 'video/quicktime',
    '.pdf': 'application/pdf', '.mp3': 'audio/mpeg', '.m4a': 'audio/mp4', '.wav': 'audio/wav',
    '.ogg': 'audio/ogg', '.opus': 'audio/opus', '.aac': 'audio/aac', '.flac': 'audio/flac', '.amr': 'audio/amr',
    '.txt': 'text/plain; charset=utf-8', '.json': 'application/json'
  };
  return map[ext] || 'application/octet-stream';
}

function json(res, obj, code = 200) {
  res.writeHead(code, { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store' });
  res.end(JSON.stringify(obj));
}

function readBody(req, maxBytes = 64 * 1024 * 1024) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    let total = 0;
    let aborted = false;
    req.on('data', c => {
      if (aborted) return;
      total += c.length;
      if (total > maxBytes) {
        aborted = true;
        reject(new Error('Payload too large'));
        try { req.destroy(); } catch (_) {}
        return;
      }
      chunks.push(c);
    });
    req.on('end', () => { if (!aborted) resolve(Buffer.concat(chunks)); });
    req.on('error', (err) => { if (!aborted) reject(err); });
  });
}

async function readJsonBody(req, maxBytes = 4 * 1024 * 1024) {
  const buf = await readBody(req, maxBytes);
  const txt = buf.toString('utf8').trim();
  if (!txt) return {};
  return JSON.parse(txt);
}

// LIFO priority queue with abort cancellation: visible thumbnails always load FIRST, capped at 4 concurrent ADB pulls so navigation stays instant!
let activePulls = 0;
const MAX_ADB_PULLS = 4;
const pullQueue = [];
function queuedPull(fn, isAborted) {
  return new Promise((resolve, reject) => {
    const job = {
      isAborted: isAborted || (() => false),
      run: async () => {
        if (job.isAborted()) { resolve(null); pumpQueue(); return; }
        activePulls++;
        try { resolve(await fn()); }
        catch (e) { reject(e); }
        finally {
          activePulls--;
          pumpQueue();
        }
      }
    };
    const pumpQueue = () => {
      while (activePulls < MAX_ADB_PULLS && pullQueue.length) {
        const next = pullQueue.pop();
        if (next.isAborted()) {
          next.cancel();
          continue;
        }
        next.run();
      }
    };
    job.cancel = () => resolve(null);
    if (activePulls < MAX_ADB_PULLS) job.run();
    else {
      if (pullQueue.length > 36) {
        const dropped = pullQueue.shift();
        if (dropped && dropped.cancel) dropped.cancel();
      }
      pullQueue.push(job);
    }
  });
}

// Extract embedded EXIF JPEG thumbnail from first 64KB (50x faster over Wi-Fi!)
function extractExifThumb(buf) {
  if (!buf || buf.length < 100 || buf[0] !== 0xFF || buf[1] !== 0xD8) return null;
  // Find second SOI marker (FF D8 FF) inside EXIF header
  let start = -1;
  for (let i = 12; i < buf.length - 3; i++) {
    if (buf[i] === 0xFF && buf[i + 1] === 0xD8 && buf[i + 2] === 0xFF) {
      start = i;
      break;
    }
  }
  if (start === -1) return null;
  for (let j = start + 3; j < buf.length - 1; j++) {
    if (buf[j] === 0xFF && buf[j + 1] === 0xD9) {
      const thumb = buf.subarray(start, j + 2);
      return thumb.length > 1024 ? thumb : null;
    }
  }
  return null;
}

function readHead64K(serial, remotePath) {
  return new Promise((resolve) => {
    const child = spawn(ADB_EXE, ['-s', serial, 'exec-out', `dd if=${shQuote(remotePath)} bs=65536 count=1 2>/dev/null`], { windowsHide: true });
    const chunks = [];
    const timer = setTimeout(() => { try { child.kill(); } catch (_) {} }, 6000);
    child.stdout.on('data', c => chunks.push(c));
    child.on('close', () => {
      clearTimeout(timer);
      resolve(Buffer.concat(chunks));
    });
    child.on('error', () => {
      clearTimeout(timer);
      resolve(Buffer.alloc(0));
    });
  });
}

let autoSyncScreenshots = true;
let lastSeenScreenshot = null;
let inotifyProc = null;
let inotifySerial = null;
let clipDaemon = null;
let clipBuf = Buffer.alloc(0);
let clipPendingWaiter = null;
let thumbDaemon = null;
let thumbBuf = Buffer.alloc(0);
let thumbPendingWaiter = null;
let thumbQueue = Promise.resolve();
const CLIP_IMG_EXE = path.join(__dirname, 'clip_img.exe');
const PC_REMOTE_EXE = path.join(__dirname, 'pc_remote_agent.exe');
let pcRemoteDaemon = null;
let pcRemoteBuf = Buffer.alloc(0);
let pcRemoteWaiter = null;
let pcRemoteQueue = Promise.resolve();

const WASAPI_CAPTURE_EXE = path.join(__dirname, 'wasapi_capture.exe');
let pcAudioProc = null;
const pcAudioClients = new Set();
let pcAudioCarry = Buffer.alloc(0);
let pcAudioRestartTimer = null;

function stopPcAudioCapture() {
  if (pcAudioRestartTimer) { clearTimeout(pcAudioRestartTimer); pcAudioRestartTimer = null; }
  pcAudioCarry = Buffer.alloc(0);
  if (pcAudioProc) {
    const p = pcAudioProc;
    pcAudioProc = null;
    try { p.stdout && p.stdout.removeAllListeners(); } catch (_) {}
    try { p.removeAllListeners(); } catch (_) {}
    try { p.kill('SIGKILL'); } catch (_) {}
  }
}

function ensurePcAudioCapture() {
  if (pcAudioClients.size === 0 || pcAudioProc) return;
  if (!fs.existsSync(WASAPI_CAPTURE_EXE)) return;
  pcAudioCarry = Buffer.alloc(0);
  try {
    const p = spawn(WASAPI_CAPTURE_EXE, [], { stdio: ['ignore', 'pipe', 'ignore'], windowsHide: true });
    pcAudioProc = p;
    p.stdout.on('data', (chunk) => {
      if (pcAudioProc !== p || pcAudioClients.size === 0) return;
      const combined = pcAudioCarry.length ? Buffer.concat([pcAudioCarry, chunk]) : chunk;
      const usableLen = combined.length - (combined.length % 8);
      pcAudioCarry = (usableLen < combined.length) ? Buffer.from(combined.subarray(usableLen)) : Buffer.alloc(0);
      if (usableLen <= 0) return;
      const lanBuf = combined.subarray(0, usableLen);
      let cloudBuf = null;
      for (const c of pcAudioClients) {
        if (!c || !c.ws || c.ws.destroyed || c.ws._closed) continue;
        if (!c.cloud) {
          if ((c.ws.writableLength || 0) < 65536) {
            try { c.ws.write(lanBuf); } catch (_) {}
          }
        } else {
          if (!cloudBuf) {
            const outSamples = usableLen >> 3;
            cloudBuf = Buffer.allocUnsafe(outSamples * 2);
            for (let i = 0; i < outSamples; i++) {
              const off = i * 8;
              const l0 = lanBuf.readInt16LE(off);
              const r0 = lanBuf.readInt16LE(off + 2);
              const l1 = lanBuf.readInt16LE(off + 4);
              const r1 = lanBuf.readInt16LE(off + 6);
              cloudBuf.writeInt16LE((l0 + r0 + l1 + r1) >> 2, i * 2);
            }
          }
          if ((c.ws.writableLength || 0) < 32768) {
            try { c.ws.write(cloudBuf); } catch (_) {}
          }
        }
      }
    });
    const onStop = () => {
      if (pcAudioProc === p) pcAudioProc = null;
      if (pcAudioClients.size > 0 && !pcAudioRestartTimer) {
        pcAudioRestartTimer = setTimeout(() => {
          pcAudioRestartTimer = null;
          ensurePcAudioCapture();
        }, 1500);
      }
    };
    p.on('exit', onStop);
    p.on('error', onStop);
  } catch (_) {
    pcAudioProc = null;
  }
}

function getPrimaryPcMac() {
  try {
    const lanIp = getPcLanIp();
    const nets = os.networkInterfaces();
    let fallbackMac = '';
    for (const name of Object.keys(nets)) {
      for (const n of (nets[name] || [])) {
        if (!n || n.internal || !n.mac || n.mac === '00:00:00:00:00:00') continue;
        if (n.family === 'IPv4' && n.address === lanIp) return n.mac.toUpperCase();
        if (n.family === 'IPv4' && !fallbackMac) fallbackMac = n.mac.toUpperCase();
      }
    }
    return fallbackMac;
  } catch (_) { return ''; }
}

function ensurePcRemoteDaemon() {
  if (pcRemoteDaemon && !pcRemoteDaemon.killed && pcRemoteDaemon.exitCode === null) return pcRemoteDaemon;
  if (!fs.existsSync(PC_REMOTE_EXE)) return null;
  pcRemoteBuf = Buffer.alloc(0);
  const proc = spawn(PC_REMOTE_EXE, [], { stdio: ['pipe', 'pipe', 'ignore'], windowsHide: true });
  proc.stdout.on('data', (chunk) => {
    pcRemoteBuf = Buffer.concat([pcRemoteBuf, chunk]);
    let nl;
    while ((nl = pcRemoteBuf.indexOf(10)) >= 0) {
      const line = pcRemoteBuf.subarray(0, nl).toString('utf8').trim();
      pcRemoteBuf = pcRemoteBuf.subarray(nl + 1);
      if (line && pcRemoteWaiter) {
        const w = pcRemoteWaiter;
        pcRemoteWaiter = null;
        w(line);
      }
    }
  });
  proc.on('error', () => {
    if (pcRemoteDaemon !== proc) return;
    pcRemoteDaemon = null;
    if (pcRemoteWaiter) { const w = pcRemoteWaiter; pcRemoteWaiter = null; w(''); }
  });
  proc.on('exit', () => {
    if (pcRemoteDaemon !== proc) return;
    pcRemoteDaemon = null;
    if (pcRemoteWaiter) { const w = pcRemoteWaiter; pcRemoteWaiter = null; w(''); }
  });
  pcRemoteDaemon = proc;
  return pcRemoteDaemon;
}

const pcRemoteHighQueue = [];
const pcRemoteLowQueue = [];
let pcRemoteBusy = false;

function drainPcRemoteQueue() {
  if (pcRemoteBusy) return;
  const item = pcRemoteHighQueue.length ? pcRemoteHighQueue.shift() : pcRemoteLowQueue.shift();
  if (!item) return;
  pcRemoteBusy = true;
  const { cmdLine, timeoutMs, resolve } = item;
  const d = ensurePcRemoteDaemon();
  if (!d || !d.stdin || !d.stdin.writable) {
    pcRemoteBusy = false;
    resolve('');
    setImmediate(drainPcRemoteQueue);
    return;
  }
  let done = false;
  const finish = (val) => {
    if (done) return;
    done = true;
    pcRemoteBusy = false;
    resolve(val);
    setImmediate(drainPcRemoteQueue);
  };
  const timer = setTimeout(() => {
    if (pcRemoteWaiter) pcRemoteWaiter = null;
    try { d.kill(); } catch (_) {}
    pcRemoteDaemon = null;
    finish('');
  }, timeoutMs);
  pcRemoteWaiter = (line) => { clearTimeout(timer); finish(line); };
  try { d.stdin.write(cmdLine + '\n', 'utf8'); }
  catch (_) { clearTimeout(timer); pcRemoteWaiter = null; finish(''); }
}

// Dedicated ZERO-CONTENTION input daemon (never blocked by SCREEN_MEM captures!)
let pcInputDaemon = null;
let pcInputBuf = Buffer.alloc(0);
let pcInputWaiter = null;
const pcInputQueue = [];
let pcInputBusy = false;

function ensurePcInputDaemon() {
  if (pcInputDaemon && !pcInputDaemon.killed && pcInputDaemon.exitCode === null) return pcInputDaemon;
  if (!fs.existsSync(PC_REMOTE_EXE)) return null;
  pcInputBuf = Buffer.alloc(0);
  const proc = spawn(PC_REMOTE_EXE, [], { stdio: ['pipe', 'pipe', 'ignore'], windowsHide: true });
  proc.stdout.on('data', (chunk) => {
    pcInputBuf = Buffer.concat([pcInputBuf, chunk]);
    let nl;
    while ((nl = pcInputBuf.indexOf(10)) >= 0) {
      const line = pcInputBuf.subarray(0, nl).toString('utf8').trim();
      pcInputBuf = pcInputBuf.subarray(nl + 1);
      if (line && pcInputWaiter) {
        const w = pcInputWaiter;
        pcInputWaiter = null;
        w(line);
      }
    }
  });
  proc.on('error', () => {
    if (pcInputDaemon !== proc) return;
    pcInputDaemon = null;
    if (pcInputWaiter) { const w = pcInputWaiter; pcInputWaiter = null; w(''); }
  });
  proc.on('exit', () => {
    if (pcInputDaemon !== proc) return;
    pcInputDaemon = null;
    if (pcInputWaiter) { const w = pcInputWaiter; pcInputWaiter = null; w(''); }
  });
  pcInputDaemon = proc;
  return pcInputDaemon;
}

function isFireAndForgetInputCmd(cmdLine) {
  if (typeof cmdLine !== 'string') return false;
  if (
    cmdLine.startsWith('MOVE_ABS|') ||
    cmdLine.startsWith('MOVE_REL|') ||
    cmdLine.startsWith('DOWN_ABS|') ||
    cmdLine.startsWith('UP_ABS|') ||
    cmdLine.startsWith('SCROLL|') ||
    cmdLine.startsWith('SCROLL_H|') ||
    cmdLine.startsWith('KEY_DOWN|') ||
    cmdLine.startsWith('KEY_UP|') ||
    cmdLine.startsWith('KEY|') ||
    cmdLine.startsWith('TEXT|') ||
    cmdLine.startsWith('EDIT|')
  ) return true;
  if ((cmdLine.startsWith('CLICK|') || cmdLine.startsWith('TAP_ABS|')) && !cmdLine.endsWith('|CHECK')) return true;
  return false;
}

function drainPcInputQueue() {
  if (pcInputBusy) return;
  const item = pcInputQueue.shift();
  if (!item) return;
  pcInputBusy = true;
  const { cmdLine, timeoutMs, resolve } = item;
  const d = ensurePcInputDaemon();
  if (!d || !d.stdin || !d.stdin.writable) {
    pcInputBusy = false;
    resolve('');
    process.nextTick(drainPcInputQueue);
    return;
  }
  let done = false;
  const finish = (val) => {
    if (done) return;
    done = true;
    pcInputBusy = false;
    resolve(val);
    process.nextTick(drainPcInputQueue);
  };
  if (isFireAndForgetInputCmd(cmdLine)) {
    try {
      d.stdin.write(cmdLine + '\n', 'utf8');
      finish('OK');
    } catch (_) {
      finish('');
    }
    return;
  }
  const timer = setTimeout(() => {
    if (pcInputWaiter) pcInputWaiter = null;
    try { d.kill(); } catch (_) {}
    pcInputDaemon = null;
    finish('');
  }, timeoutMs);
  pcInputWaiter = (line) => { clearTimeout(timer); finish(line); };
  try { d.stdin.write(cmdLine + '\n', 'utf8'); }
  catch (_) { clearTimeout(timer); pcInputWaiter = null; finish(''); }
}

function sendPcInputCmd(cmdLine, timeoutMs = 2500) {
  if (!pcInputBusy && pcInputQueue.length === 0 && isFireAndForgetInputCmd(cmdLine)) {
    const d = ensurePcInputDaemon();
    if (d && d.stdin && d.stdin.writable) {
      try {
        d.stdin.write(cmdLine + '\n', 'utf8');
        return Promise.resolve('OK');
      } catch (_) {}
    }
  }
  return new Promise((resolve) => {
    const isMoveAbs = typeof cmdLine === 'string' && cmdLine.startsWith('MOVE_ABS|');
    const isMoveRel = typeof cmdLine === 'string' && cmdLine.startsWith('MOVE_REL|');
    const isScroll = typeof cmdLine === 'string' && cmdLine.startsWith('SCROLL|');
    const isScrollH = typeof cmdLine === 'string' && cmdLine.startsWith('SCROLL_H|');
    const effTimeout = (isMoveAbs || isMoveRel || isScroll || isScrollH) ? Math.min(timeoutMs, 900) : timeoutMs;
    const last = pcInputQueue.length ? pcInputQueue[pcInputQueue.length - 1] : null;
    if (last && typeof last.cmdLine === 'string') {
      if (isMoveAbs && last.cmdLine.startsWith('MOVE_ABS|')) {
        try { last.resolve('OK'); } catch (_) {}
        last.cmdLine = cmdLine;
        last.resolve = resolve;
        last.timeoutMs = effTimeout;
        return;
      }
      if (isMoveRel && last.cmdLine.startsWith('MOVE_REL|')) {
        const p1 = last.cmdLine.split('|');
        const p2 = cmdLine.split('|');
        const dx = (parseInt(p1[1] || '0', 10) || 0) + (parseInt(p2[1] || '0', 10) || 0);
        const dy = (parseInt(p1[2] || '0', 10) || 0) + (parseInt(p2[2] || '0', 10) || 0);
        try { last.resolve('OK'); } catch (_) {}
        last.cmdLine = `MOVE_REL|${dx}|${dy}`;
        last.resolve = resolve;
        last.timeoutMs = effTimeout;
        return;
      }
      if (isScroll && last.cmdLine.startsWith('SCROLL|')) {
        const d1 = parseInt(last.cmdLine.slice(7), 10) || 0;
        const d2 = parseInt(cmdLine.slice(7), 10) || 0;
        const sum = Math.max(-360, Math.min(360, d1 + d2));
        try { last.resolve('OK'); } catch (_) {}
        last.cmdLine = `SCROLL|${sum}`;
        last.resolve = resolve;
        last.timeoutMs = effTimeout;
        return;
      }
      if (isScrollH && last.cmdLine.startsWith('SCROLL_H|')) {
        const d1 = parseInt(last.cmdLine.slice(9), 10) || 0;
        const d2 = parseInt(cmdLine.slice(9), 10) || 0;
        const sum = Math.max(-360, Math.min(360, d1 + d2));
        try { last.resolve('OK'); } catch (_) {}
        last.cmdLine = `SCROLL_H|${sum}`;
        last.resolve = resolve;
        last.timeoutMs = effTimeout;
        return;
      }
      if (typeof cmdLine === 'string' && cmdLine.startsWith('SET_VOL|') && last.cmdLine.startsWith('SET_VOL|')) {
        try { last.resolve('OK'); } catch (_) {}
        last.cmdLine = cmdLine;
        last.resolve = resolve;
        last.timeoutMs = effTimeout;
        return;
      }
      if (typeof cmdLine === 'string' && cmdLine.startsWith('EDIT|') && last.cmdLine.startsWith('EDIT|')) {
        const p1 = last.cmdLine.split('|');
        const p2 = cmdLine.split('|');
        let bs1 = parseInt(p1[1] || '0', 10) || 0;
        let t1 = p1[2] ? Buffer.from(p1[2], 'base64').toString('utf8') : '';
        let bs2 = parseInt(p2[1] || '0', 10) || 0;
        const t2 = p2[2] ? Buffer.from(p2[2], 'base64').toString('utf8') : '';
        const chars1 = Array.from(t1);
        while (bs2 > 0 && chars1.length > 0) {
          chars1.pop();
          bs2--;
        }
        t1 = chars1.join('');
        const totalBs = Math.min(64, bs1 + bs2);
        const totalTxt = (t1 + t2).slice(0, 500);
        const totalB64 = totalTxt ? Buffer.from(totalTxt, 'utf8').toString('base64') : '';
        try { last.resolve('OK'); } catch (_) {}
        last.cmdLine = `EDIT|${totalBs}|${totalB64}`;
        last.resolve = resolve;
        last.timeoutMs = effTimeout;
        return;
      }
    }
    pcInputQueue.push({ cmdLine, timeoutMs: effTimeout, resolve });
    drainPcInputQueue();
  });
}

function sendPcRemoteCmd(cmdLine, timeoutMs = 4000) {
  const isInput = typeof cmdLine === 'string' && (
    cmdLine.startsWith('EDIT|') ||
    cmdLine.startsWith('KEY|') ||
    cmdLine.startsWith('KEY_DOWN|') ||
    cmdLine.startsWith('KEY_UP|') ||
    cmdLine === 'MOD_RESET' ||
    cmdLine.startsWith('TEXT|') ||
    cmdLine.startsWith('CLICK|') ||
    cmdLine.startsWith('TAP_ABS|') ||
    cmdLine.startsWith('DOWN_ABS|') ||
    cmdLine.startsWith('UP_ABS|') ||
    cmdLine.startsWith('MOVE_ABS|') ||
    cmdLine.startsWith('MOVE_REL|') ||
    cmdLine.startsWith('SCROLL|') ||
    cmdLine.startsWith('SCROLL_H|') ||
    cmdLine.startsWith('VOL_STEP|') ||
    cmdLine.startsWith('SET_VOL|') ||
    cmdLine === 'GET_VOL'
  );
  if (isInput) return sendPcInputCmd(cmdLine, timeoutMs);
  return new Promise((resolve) => {
    const isScreen = typeof cmdLine === 'string' && (cmdLine.startsWith('SCREEN|') || cmdLine.startsWith('SCREEN_MEM|'));
    const q = isScreen ? pcRemoteLowQueue : pcRemoteHighQueue;
    if (isScreen && q.length >= 1) {
      const dropped = q.shift();
      if (dropped) dropped.resolve('');
    }
    q.push({ cmdLine, timeoutMs, resolve });
    drainPcRemoteQueue();
  });
}

async function execPcRemoteInputObj(body) {
  const type = String((body && body.type) || '');
  let out = 'ERR';
  let caret = false;
  let caretMode = 'text';
  if (type === 'move_abs') {
    const nx = Number(body.x), ny = Number(body.y);
    if (isFinite(nx) && isFinite(ny)) out = await sendPcRemoteCmd(`MOVE_ABS|${nx.toFixed(5)}|${ny.toFixed(5)}`, 2500);
  } else if (type === 'tap_abs') {
    const nx = Number(body.x), ny = Number(body.y);
    const btn = String(body.btn || 'left');
    if (isFinite(nx) && isFinite(ny)) {
      const checkFlag = (btn === 'left' && !body.noCaret) ? '|CHECK' : '';
      out = await sendPcRemoteCmd(`TAP_ABS|${nx.toFixed(5)}|${ny.toFixed(5)}|${sanitizePipeArg(btn)}${checkFlag}`, 2500);
      if (out && out.includes('|CARET_NUM')) { caret = true; caretMode = 'num'; }
      else if (out && out.includes('|CARET')) { caret = true; caretMode = 'text'; }
    }
  } else if (type === 'down_abs') {
    const nx = Number(body.x), ny = Number(body.y);
    const btn = String(body.btn || 'left');
    if (isFinite(nx) && isFinite(ny)) out = await sendPcRemoteCmd(`DOWN_ABS|${nx.toFixed(5)}|${ny.toFixed(5)}|${sanitizePipeArg(btn)}`, 2500);
  } else if (type === 'up_abs') {
    const nx = Number(body.x), ny = Number(body.y);
    const btn = String(body.btn || 'left');
    if (isFinite(nx) && isFinite(ny)) out = await sendPcRemoteCmd(`UP_ABS|${nx.toFixed(5)}|${ny.toFixed(5)}|${sanitizePipeArg(btn)}`, 2500);
  } else if (type === 'move_rel') {
    const dx = Math.round(Number(body.dx) || 0);
    const dy = Math.round(Number(body.dy) || 0);
    out = await sendPcRemoteCmd(`MOVE_REL|${dx}|${dy}`, 2500);
  } else if (type === 'click') {
    const btn = String(body.btn || 'left');
    if (btn === 'left' && !body.noCaret) {
      out = await sendPcRemoteCmd('CLICK|left|CHECK', 2500);
      if (out && out.includes('|CARET_NUM')) { caret = true; caretMode = 'num'; }
      else if (out && out.includes('|CARET')) { caret = true; caretMode = 'text'; }
    } else {
      out = await sendPcRemoteCmd(`CLICK|${sanitizePipeArg(btn)}`, 2500);
    }
  } else if (type === 'scroll') {
    const delta = Math.round(Number(body.delta) || 0);
    out = await sendPcRemoteCmd(`SCROLL|${delta}`, 2500);
  } else if (type === 'scroll_h') {
    const delta = Math.round(Number(body.delta) || 0);
    out = await sendPcRemoteCmd(`SCROLL_H|${delta}`, 2500);
  } else if (type === 'key_down') {
    const key = String(body.key || '');
    if (key) out = await sendPcRemoteCmd('KEY_DOWN|' + sanitizePipeArg(key), 2500);
  } else if (type === 'key_up') {
    const key = String(body.key || '');
    if (key) out = await sendPcRemoteCmd('KEY_UP|' + sanitizePipeArg(key), 2500);
  } else if (type === 'mod_reset') {
    out = await sendPcRemoteCmd('MOD_RESET', 1500);
  } else if (type === 'edit') {
    const bs = Math.max(0, Math.min(64, Math.round(Number(body.bs) || 0)));
    const txt = String(body.text || '');
    const b64 = txt ? Buffer.from(txt.slice(0, 500), 'utf8').toString('base64') : '';
    out = await sendPcRemoteCmd(`EDIT|${bs}|${b64}`, 3000);
  } else if (type === 'text') {
    const txt = String(body.text || '');
    if (txt && txt.length <= 2000) {
      out = await sendPcRemoteCmd('TEXT|' + Buffer.from(txt, 'utf8').toString('base64'), 3500);
    }
  } else if (type === 'key') {
    const key = String(body.key || '');
    if (key) out = await sendPcRemoteCmd('KEY|' + sanitizePipeArg(key), 2500);
  } else if (type === 'vol_step') {
    const steps = Math.max(-15, Math.min(15, Math.round(Number(body.steps) || 0)));
    if (steps !== 0) out = await sendPcRemoteCmd(`VOL_STEP|${steps}`, 1500);
    else out = 'OK';
  } else if (type === 'get_vol') {
    out = await sendPcRemoteCmd('GET_VOL', 1500);
    if (out && out.startsWith('OK|')) {
      const ps = out.split('|');
      const vol = Math.max(0, Math.min(100, parseInt(ps[1], 10) || 0));
      return { ok: true, caret: false, vol, muted: ps[2] === '1' };
    }
  } else if (type === 'set_vol') {
    const vol = Math.max(0, Math.min(100, Math.round(Number(body.vol) || 0)));
    out = await sendPcRemoteCmd(`SET_VOL|${vol}`, 1500);
  }
  return { ok: !!(out && out.startsWith('OK')), caret, caretMode };
}

let pcMediaDaemon = null;
let pcMediaBuf = '';
let pcMediaWaiter = null;
let pcMediaCache = { ts: 0, data: { ok: false, mediaPlaying: false, mediaTitle: '', mediaArtist: '', mediaApp: '' } };

function ensurePcMediaDaemon() {
  if (pcMediaDaemon && !pcMediaDaemon.killed && pcMediaDaemon.exitCode === null) return pcMediaDaemon;
  const psScript = `
[Console]::InputEncoding = [System.Text.UTF8Encoding]::new($false)
[Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false)
Add-Type -AssemblyName System.Runtime.WindowsRuntime
$null = [Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager, Windows.Media.Control, ContentType=WindowsRuntime]
$asTask = ([System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object { $_.Name -eq 'AsTask' -and $_.GetParameters().Count -eq 1 -and $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation\`1' })[0]
function Await($op, $t) { $m = $asTask.MakeGenericMethod($t); $task = $m.Invoke($null, @($op)); $task.Wait(1500) | Out-Null; $task.Result }
$mgr = Await ([Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager]::RequestAsync()) ([Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager])
while ($true) {
  $line = [Console]::In.ReadLine()
  if ($null -eq $line) { break }
  try {
    $sess = $mgr.GetCurrentSession()
    if ($line.StartsWith('SEEK|')) {
      $secVal = [double]::Parse($line.Substring(5), [System.Globalization.CultureInfo]::InvariantCulture)
      if ($sess) {
        $ticks = [long]([Math]::Max(0, [Math]::Round($secVal * 10000000)))
        $null = $sess.TryChangePlaybackPositionAsync($ticks)
        [Console]::Out.WriteLine('{"ok":true}')
      } else {
        [Console]::Out.WriteLine('{"ok":false}')
      }
      [Console]::Out.Flush()
      continue
    }
    if ($sess) {
      $info = Await ($sess.TryGetMediaPropertiesAsync()) ([Windows.Media.Control.GlobalSystemMediaTransportControlsSessionMediaProperties])
      $pb = $sess.GetPlaybackInfo()
      $tl = $sess.GetTimelineProperties()
      $isPlaying = ($pb.PlaybackStatus -eq 'Playing')
      $durSec = [Math]::Max(0, [Math]::Round($tl.EndTime.TotalSeconds, 2))
      $posSec = [Math]::Max(0, $tl.Position.TotalSeconds)
      if ($isPlaying -and $tl.LastUpdatedTime.Year -gt 2000) {
        $drift = ([DateTimeOffset]::Now - $tl.LastUpdatedTime).TotalSeconds
        if ($drift -gt 0 -and $drift -lt 7200) { $posSec = $posSec + $drift }
      }
      if ($durSec -gt 0 -and $posSec -gt $durSec) { $posSec = $durSec }
      $posSec = [Math]::Round($posSec, 2)
      $rawApp = [string]$sess.SourceAppUserModelId
      $appName = if ($rawApp -match 'Chrome') { 'Chrome' } elseif ($rawApp -match 'Edge|msedge') { 'Edge' } elseif ($rawApp -match 'Brave') { 'Brave' } elseif ($rawApp -match 'Firefox') { 'Firefox' } elseif ($rawApp -match 'Spotify') { 'Spotify' } elseif ($rawApp -match 'vlc') { 'VLC' } else { ($rawApp -split '[\\\\.!]' | Where-Object { $_ } | Select-Object -First 1) }
      $out = @{ ok=$true; mediaPlaying=$isPlaying; mediaTitle=[string]$info.Title; mediaArtist=[string]$info.Artist; mediaApp=[string]$appName; posSec=$posSec; durSec=$durSec } | ConvertTo-Json -Compress
      [Console]::Out.WriteLine($out)
    } else {
      [Console]::Out.WriteLine('{"ok":true,"mediaPlaying":false,"mediaTitle":"","mediaArtist":"","mediaApp":"","posSec":0,"durSec":0}')
    }
  } catch {
    [Console]::Out.WriteLine('{"ok":false,"mediaPlaying":false,"mediaTitle":"","mediaArtist":"","mediaApp":"","posSec":0,"durSec":0}')
  }
  [Console]::Out.Flush()
}
`;
  const enc = Buffer.from(psScript, 'utf16le').toString('base64');
  pcMediaBuf = '';
  const proc = spawn('powershell.exe', ['-NoProfile', '-NonInteractive', '-EncodedCommand', enc], {
    stdio: ['pipe', 'pipe', 'ignore'],
    windowsHide: true
  });
  proc.stdout.on('data', (chunk) => {
    pcMediaBuf += chunk.toString('utf8');
    let nl;
    while ((nl = pcMediaBuf.indexOf('\n')) >= 0) {
      const ln = pcMediaBuf.slice(0, nl).trim();
      pcMediaBuf = pcMediaBuf.slice(nl + 1);
      if (ln && pcMediaWaiter) {
        const w = pcMediaWaiter;
        pcMediaWaiter = null;
        w(ln);
      }
    }
  });
  proc.on('exit', () => {
    if (pcMediaDaemon === proc) pcMediaDaemon = null;
    if (pcMediaWaiter) { const w = pcMediaWaiter; pcMediaWaiter = null; w(''); }
  });
  proc.on('error', () => {
    if (pcMediaDaemon === proc) pcMediaDaemon = null;
    if (pcMediaWaiter) { const w = pcMediaWaiter; pcMediaWaiter = null; w(''); }
  });
  pcMediaDaemon = proc;
  return proc;
}

function getPcNowPlayingMedia() {
  const now = Date.now();
  if (now - pcMediaCache.ts < 1200) return Promise.resolve(pcMediaCache.data);
  if (pcMediaWaiter) return Promise.resolve(pcMediaCache.data);
  return new Promise((resolve) => {
    const d = ensurePcMediaDaemon();
    if (!d || !d.stdin || !d.stdin.writable) return resolve(pcMediaCache.data);
    let done = false;
    const finish = (raw) => {
      if (done) return;
      done = true;
      try {
        if (raw) {
          const parsed = JSON.parse(raw);
          if (parsed && typeof parsed === 'object') {
            pcMediaCache = { ts: Date.now(), data: parsed };
          }
        }
      } catch (_) {}
      resolve(pcMediaCache.data);
    };
    const timer = setTimeout(() => {
      if (pcMediaWaiter) pcMediaWaiter = null;
      finish('');
    }, 2200);
    pcMediaWaiter = (ln) => { clearTimeout(timer); finish(ln); };
    try { d.stdin.write('GET\n', 'utf8'); }
    catch (_) { clearTimeout(timer); pcMediaWaiter = null; finish(''); }
  });
}

function seekPcNowPlayingMedia(sec) {
  return new Promise((resolve) => {
    const d = ensurePcMediaDaemon();
    if (!d || !d.stdin || !d.stdin.writable || pcMediaWaiter) return resolve(false);
    let done = false;
    const finish = (ok) => { if (done) return; done = true; pcMediaCache.ts = 0; resolve(ok); };
    const timer = setTimeout(() => { if (pcMediaWaiter) pcMediaWaiter = null; finish(false); }, 1500);
    pcMediaWaiter = () => { clearTimeout(timer); finish(true); };
    try { d.stdin.write(`SEEK|${Math.max(0, Number(sec) || 0).toFixed(2)}\n`, 'utf8'); }
    catch (_) { clearTimeout(timer); pcMediaWaiter = null; finish(false); }
  });
}

function ensureClipDaemon() {
  if (clipDaemon && !clipDaemon.killed && clipDaemon.exitCode === null) return clipDaemon;
  if (!fs.existsSync(CLIP_IMG_EXE)) return null;
  clipBuf = Buffer.alloc(0);
  const proc = spawn(CLIP_IMG_EXE, [], { stdio: ['pipe', 'pipe', 'ignore'], windowsHide: true });
  proc.stdout.on('data', (chunk) => {
    clipBuf = Buffer.concat([clipBuf, chunk]);
    let nl;
    while ((nl = clipBuf.indexOf(10)) >= 0) {
      const line = clipBuf.subarray(0, nl).toString('utf8').trim();
      clipBuf = clipBuf.subarray(nl + 1);
      if (!line) continue;
      if (line === 'EVENT|CLIP_CHANGED') {
        scheduleClipSync(100);
        scheduleClipSyncFollowup(650);
        continue;
      }
      if (clipPendingWaiter) {
        const w = clipPendingWaiter;
        clipPendingWaiter = null;
        w(line);
      }
    }
  });
  proc.on('error', () => {
    if (clipDaemon !== proc) return;
    clipDaemon = null;
    if (clipPendingWaiter) { const w = clipPendingWaiter; clipPendingWaiter = null; w(''); }
  });
  proc.on('exit', () => {
    if (clipDaemon !== proc) return;
    clipDaemon = null;
    if (clipPendingWaiter) { const w = clipPendingWaiter; clipPendingWaiter = null; w(''); }
  });
  clipDaemon = proc;
  return clipDaemon;
}

function ensureThumbDaemon() {
  if (thumbDaemon && !thumbDaemon.killed && thumbDaemon.exitCode === null) return thumbDaemon;
  if (!fs.existsSync(CLIP_IMG_EXE)) return null;
  thumbBuf = Buffer.alloc(0);
  const proc = spawn(CLIP_IMG_EXE, ['--resize-only'], { stdio: ['pipe', 'pipe', 'ignore'], windowsHide: true });
  proc.stdout.on('data', (chunk) => {
    thumbBuf = Buffer.concat([thumbBuf, chunk]);
    let nl;
    while ((nl = thumbBuf.indexOf(10)) >= 0) {
      const line = thumbBuf.subarray(0, nl).toString('utf8').trim();
      thumbBuf = thumbBuf.subarray(nl + 1);
      if (line && thumbPendingWaiter) {
        const w = thumbPendingWaiter;
        thumbPendingWaiter = null;
        w(line);
      }
    }
  });
  proc.on('error', () => {
    if (thumbDaemon !== proc) return;
    thumbDaemon = null;
    if (thumbPendingWaiter) { const w = thumbPendingWaiter; thumbPendingWaiter = null; w(''); }
  });
  proc.on('exit', () => {
    if (thumbDaemon !== proc) return;
    thumbDaemon = null;
    if (thumbPendingWaiter) { const w = thumbPendingWaiter; thumbPendingWaiter = null; w(''); }
  });
  thumbDaemon = proc;
  return thumbDaemon;
}

let clipQueue = Promise.resolve();

function sendClipCmdRaw(cmdLine) {
  const run = () => new Promise((resolve) => {
    const d = ensureClipDaemon();
    if (!d || !d.stdin || !d.stdin.writable) return resolve('');
    let done = false;
    const finish = (val) => { if (!done) { done = true; resolve(val); } };
    const timer = setTimeout(() => {
      if (clipPendingWaiter) clipPendingWaiter = null;
      try { d.kill(); } catch (_) {}
      clipDaemon = null;
      finish('');
    }, 3500);
    clipPendingWaiter = (line) => { clearTimeout(timer); finish(line); };
    try { d.stdin.write(cmdLine + '\n', 'utf8'); }
    catch (_) { clearTimeout(timer); clipPendingWaiter = null; finish(''); }
  });
  const p = clipQueue.then(run, run);
  clipQueue = p.catch(() => {});
  return p;
}

function sendThumbCmd(cmdLine) {
  const run = () => new Promise((resolve) => {
    const d = ensureThumbDaemon();
    if (!d || !d.stdin || !d.stdin.writable) return resolve(false);
    let done = false;
    const finish = (ok) => { if (!done) { done = true; resolve(ok); } };
    const timer = setTimeout(() => {
      if (thumbPendingWaiter) thumbPendingWaiter = null;
      try { d.kill(); } catch (_) {}
      thumbDaemon = null;
      finish(false);
    }, 5000);
    thumbPendingWaiter = (line) => { clearTimeout(timer); finish(line.includes('OK')); };
    try { d.stdin.write(cmdLine + '\n', 'utf8'); }
    catch (_) { clearTimeout(timer); thumbPendingWaiter = null; finish(false); }
  });
  const p = thumbQueue.then(run, run);
  thumbQueue = p.catch(() => {});
  return p;
}

function sendClipCmd(cmdLine) {
  return sendClipCmdRaw(cmdLine).then(out => out.includes('OK'));
}

function makeSmallThumb(srcPath, dstPath) {
  return sendThumbCmd(`THUMB|${sanitizePipeArg(srcPath)}|${sanitizePipeArg(dstPath)}`);
}

function copyImageToClipboard(localPath) {
  return sendClipCmd(sanitizePipeArg(localPath));
}

function copyFilesToClipboard(localPaths) {
  if (!localPaths || !localPaths.length) return Promise.resolve(false);
  return sendClipCmd('FILES|' + localPaths.map(sanitizePipeArg).join('|'));
}

function getPcClipboardText() {
  return sendClipCmdRaw('GET_TEXT').then(out => {
    if (!out || !out.startsWith('TEXT|')) return '';
    try { return Buffer.from(out.slice(5), 'base64').toString('utf8'); } catch (_) { return ''; }
  });
}

function setPcClipboardText(text) {
  if (!text) return Promise.resolve(false);
  const b64 = Buffer.from(String(text), 'utf8').toString('base64');
  return sendClipCmd('SET_TEXT|' + b64);
}

// Universal PC <-> Phone Text & Image Clipboard Sync (Wi-Fi Companion + ADB fallback!)
let lastSyncedClipText = '';
let lastSyncedImgHash = '';
const LAST_CLIP_STATE_FILE = path.join(CACHE_DIR, 'last_clip.json');
try {
  if (fs.existsSync(LAST_CLIP_STATE_FILE)) {
    const st = JSON.parse(fs.readFileSync(LAST_CLIP_STATE_FILE, 'utf8'));
    if (st && typeof st.text === 'string') lastSyncedClipText = st.text;
    if (st && typeof st.imgHash === 'string') lastSyncedImgHash = st.imgHash;
  }
} catch (_) {}
function saveLastClipState() {
  try { fs.writeFileSync(LAST_CLIP_STATE_FILE, JSON.stringify({ text: lastSyncedClipText, imgHash: lastSyncedImgHash })); } catch (_) {}
}
let pcClipSyncBusy = false;
let pcClipSyncTimer = null;
let pcClipFollowupTimer = null;
const PC_CLIP_IMG_FILE = path.join(CACHE_DIR, 'pc_clip_sync.jpg');

function scheduleClipSync(delayMs = 50) {
  if (pcClipSyncTimer) clearTimeout(pcClipSyncTimer);
  pcClipSyncTimer = setTimeout(() => {
    pcClipSyncTimer = null;
    runPcClipSyncCycle();
  }, delayMs);
}

function scheduleClipSyncFollowup(delayMs = 650) {
  if (pcClipFollowupTimer) clearTimeout(pcClipFollowupTimer);
  pcClipFollowupTimer = setTimeout(() => {
    pcClipFollowupTimer = null;
    runPcClipSyncCycle();
  }, delayMs);
}

let suppressPcClipEchoUntil = 0;

async function runPcClipSyncCycle() {
  if (pcClipSyncBusy) return;
  if (Date.now() < suppressPcClipEchoUntil) return;
  const hasComp = conn.isCompanionAlive();
  const serial = hasComp ? null : (conn.getCachedSerial() || null);
  if (!hasComp && !serial) return;
  pcClipSyncBusy = true;
  try {
    const txt = await getPcClipboardText();
    if (txt && !txt.startsWith('content://') && txt !== lastSyncedClipText && txt.length <= 65536) {
      let textOk = false;
      if (hasComp) {
        const tr = await companionJson('POST', '/clip-text', { text: txt }, 3500);
        textOk = !!(tr && tr.ok);
      } else if (serial) {
        const b64 = Buffer.from(txt, 'utf8').toString('base64');
        const ar = await runAdb(['-s', serial, 'shell', 'am', 'start', '-n', 'com.talqaphone.app/.ClipTrampolineActivity', '--es', 'mode', 'set_text', '--es', 'text_b64', b64], 4000);
        textOk = !!(ar && ar.ok);
      }
      if (textOk) {
        lastSyncedClipText = txt;
        lastSyncedImgHash = '';
        saveLastClipState();
        recordClipHistory(txt, 'pc');
      }
    }
    // Always also check clipboard image (supports Win+Shift+S, Snipping Tool, Copy Image even if HTML/text also existed!)
    const imgOut = await sendClipCmdRaw('GET_IMG|' + PC_CLIP_IMG_FILE);
    if (imgOut && (imgOut.startsWith('IMG|') || imgOut.startsWith('SAME|'))) {
      const hash = imgOut.split('|')[1] ? imgOut.split('|')[1].trim() : '';
      if (hash && hash !== lastSyncedImgHash && fs.existsSync(PC_CLIP_IMG_FILE)) {
        const imgBuf = await fsp.readFile(PC_CLIP_IMG_FILE).catch(() => null);
        let sentOk = false;
        if (imgBuf && imgBuf.length > 500 && imgBuf.length <= 15 * 1024 * 1024) {
          if (hasComp) {
            const cr = await companionReq('POST', '/clip-image', imgBuf, { 'Content-Type': 'image/jpeg' }, 10000);
            sentOk = !!(cr && cr.ok);
          } else if (serial) {
            const rDir = '/sdcard/Pictures/TalqaPhone';
            const rPath = `${rDir}/PC_Shot_${Date.now()}.jpg`;
            await runAdb(['-s', serial, 'shell', `mkdir -p ${shQuote(rDir)}`], 3000);
            const pr = await runAdb(['-s', serial, 'push', PC_CLIP_IMG_FILE, rPath], 12000);
            if (pr.ok) {
              await new Promise(r => setTimeout(r, 200));
              const pb64 = Buffer.from(rPath, 'utf8').toString('base64');
              const ar = await runAdb(['-s', serial, 'shell', 'am', 'start', '-n', 'com.talqaphone.app/.ClipTrampolineActivity', '--es', 'paths_b64', pb64], 4000);
              sentOk = !!(ar && ar.ok);
            }
          }
        }
        if (sentOk) {
          lastSyncedImgHash = hash;
          lastSyncedClipText = '';
          saveLastClipState();
        }
      }
    }
  } catch (_) {
  } finally {
    pcClipSyncBusy = false;
  }
}
// Event-driven via AddClipboardFormatListener (EVENT|CLIP_CHANGED), plus fast 2s safety poll
setInterval(() => { runPcClipSyncCycle(); }, 2000);

// ==================== CLIPBOARD HISTORY, AUTO-BACKUP, NOTIFS & FFMPEG ====================
const CLIP_HIST_FILE = path.join(__dirname, 'clip_history.json');
let clipHistory = [];
try {
  if (fs.existsSync(CLIP_HIST_FILE)) {
    const parsed = JSON.parse(fs.readFileSync(CLIP_HIST_FILE, 'utf8'));
    if (Array.isArray(parsed)) clipHistory = parsed.slice(0, 30);
  }
} catch (_) {}

function saveClipHistory() {
  try { fs.writeFileSync(CLIP_HIST_FILE, JSON.stringify(clipHistory.slice(0, 30))); } catch (_) {}
}

function isUrlText(s) {
  return /^https?:\/\/\S+$/i.test(String(s || '').trim());
}

function recordClipHistory(text, source) {
  const clean = String(text || '').trim();
  if (!clean || clean.length > 16000) return;
  const idx = clipHistory.findIndex(x => x.text === clean);
  if (idx >= 0) clipHistory.splice(idx, 1);
  const entry = {
    id: 'c_' + Date.now() + '_' + Math.random().toString(36).slice(2, 6),
    type: isUrlText(clean) ? 'url' : 'text',
    text: clean,
    source: source || 'pc',
    ts: Date.now()
  };
  clipHistory.unshift(entry);
  if (clipHistory.length > 30) clipHistory.length = 30;
  saveClipHistory();
  broadcastSse('clip', entry);
}

const liveNotifMap = new Map();

// Smart Camera Auto-Backup
const AUTOBACKUP_FILE = path.join(__dirname, 'autobackup_prefs.json');
let autoBackupPrefs = {
  enabled: false,
  folder: '',
  includeVideos: false,
  newOnly: true,
  sinceTs: 0,
  totalBackedUp: 0,
  lastSyncAt: 0,
  backedUp: {}
};
try {
  if (fs.existsSync(AUTOBACKUP_FILE)) {
    const parsed = JSON.parse(fs.readFileSync(AUTOBACKUP_FILE, 'utf8'));
    if (parsed && typeof parsed === 'object') {
      autoBackupPrefs = Object.assign(autoBackupPrefs, parsed);
      if (!autoBackupPrefs.backedUp || typeof autoBackupPrefs.backedUp !== 'object') autoBackupPrefs.backedUp = {};
    }
  }
} catch (_) {}

function saveAutoBackupPrefs() {
  try { fs.writeFileSync(AUTOBACKUP_FILE, JSON.stringify(autoBackupPrefs)); } catch (_) {}
}

let autoBackupState = { running: false, current: 0, total: 0, currentFile: '', lastError: '' };

function getAutoBackupSnapshot() {
  return {
    ok: true,
    enabled: !!autoBackupPrefs.enabled,
    folder: autoBackupPrefs.folder || '',
    includeVideos: !!autoBackupPrefs.includeVideos,
    newOnly: autoBackupPrefs.newOnly !== false,
    sinceTs: Number(autoBackupPrefs.sinceTs) || 0,
    totalBackedUp: Number(autoBackupPrefs.totalBackedUp) || 0,
    lastSyncAt: Number(autoBackupPrefs.lastSyncAt) || 0,
    trackedCount: Object.keys(autoBackupPrefs.backedUp || {}).length,
    running: autoBackupState.running,
    current: autoBackupState.current,
    total: autoBackupState.total,
    currentFile: autoBackupState.currentFile,
    lastError: autoBackupState.lastError
  };
}

async function runAutoBackupCycle(forceManual, includeOld) {
  if (autoBackupState.running) return;
  if (!forceManual && !autoBackupPrefs.enabled) return;
  if (!autoBackupPrefs.folder || !fs.existsSync(autoBackupPrefs.folder)) {
    if (forceManual) autoBackupState.lastError = 'اختر فولدر الحفظ أولاً';
    return;
  }
  const comp = await getCompanion();
  if (!comp) return;
  autoBackupState = { running: true, current: 0, total: 0, currentFile: '', lastError: '' };
  broadcastSse('autobackup', getAutoBackupSnapshot());
  try {
    const r = await companionJson('GET', '/list?dir=' + encodeURIComponent('/sdcard/DCIM/Camera'), null, 12000);
    const items = (r && r.ok && Array.isArray(r.items)) ? r.items : [];
    const onlyNew = !includeOld && (autoBackupPrefs.newOnly !== false);
    const cutoffMs = Number(autoBackupPrefs.sinceTs) || 0;
    const pending = [];
    for (const it of items) {
      if (!it || it.isDir || !it.path) continue;
      const isImg = it.kind === 'image';
      const isVid = it.kind === 'video';
      if (!isImg && !(autoBackupPrefs.includeVideos && isVid)) continue;
      const mtimeMs = it.mtime ? (Number(it.mtime) > 1e12 ? Number(it.mtime) : Number(it.mtime) * 1000) : 0;
      if (onlyNew && cutoffMs > 0 && mtimeMs > 0 && mtimeMs < (cutoffMs - 5000)) continue;
      const sig = `${it.size || 0}_${it.mtime || 0}`;
      if (autoBackupPrefs.backedUp[it.path] === sig) continue;
      pending.push({ item: it, sig });
    }
    // Sort newest first; cap background cycle to 25 files so phone stays snappy
    pending.sort((a, b) => (Number(b.item.mtime) || 0) - (Number(a.item.mtime) || 0));
    const batch = forceManual ? pending.slice(0, 60) : pending.slice(0, 20);
    autoBackupState.total = batch.length;
    if (batch.length > 0) {
      broadcastSse('autobackup', getAutoBackupSnapshot());
      let idx = 0;
      let copiedNow = 0;
      const worker = async () => {
        while (idx < batch.length) {
          if (!forceManual && !autoBackupPrefs.enabled) break;
          const job = batch[idx++];
          const it = job.item;
          const safeName = sanitizeWinName(it.name || path.posix.basename(it.path));
          try { await fsp.mkdir(autoBackupPrefs.folder, { recursive: true }); } catch (_) {}
          const dstPath = path.join(autoBackupPrefs.folder, safeName);
          autoBackupState.currentFile = safeName;
          broadcastSse('autobackup', getAutoBackupSnapshot());
          try {
            if (fs.existsSync(dstPath) && fs.statSync(dstPath).size === Number(it.size)) {
              autoBackupPrefs.backedUp[it.path] = job.sig;
            } else {
              const ok = await companionDownloadToFile(it.path, dstPath);
              if (ok && fs.existsSync(dstPath) && fs.statSync(dstPath).size > 0) {
                autoBackupPrefs.backedUp[it.path] = job.sig;
                autoBackupPrefs.totalBackedUp = (Number(autoBackupPrefs.totalBackedUp) || 0) + 1;
                copiedNow++;
                broadcastSse('autobackup_file', { name: safeName, folder: autoBackupPrefs.folder });
              }
            }
          } catch (_) {}
          autoBackupState.current++;
          broadcastSse('autobackup', getAutoBackupSnapshot());
        }
      };
      await Promise.all([worker(), worker()]);
      autoBackupPrefs.lastSyncAt = Date.now();
      saveAutoBackupPrefs();
    } else if (forceManual) {
      autoBackupPrefs.lastSyncAt = Date.now();
      saveAutoBackupPrefs();
    }
  } catch (e) {
    autoBackupState.lastError = e.message || 'Backup error';
  } finally {
    autoBackupState.running = false;
    autoBackupState.currentFile = '';
    broadcastSse('autobackup', getAutoBackupSnapshot());
  }
}
setInterval(() => { runAutoBackupCycle(false); }, 6000);

// FFmpeg Auto-Detection for Video Trim / Compress / GIF Studio
let cachedFfmpegPath = undefined;
function findFfmpegExe() {
  if (cachedFfmpegPath !== undefined) return cachedFfmpegPath;
  const candidates = [
    path.join(__dirname, 'ffmpeg.exe'),
    'C:\\ffmpeg\\bin\\ffmpeg.exe',
    'C:\\Program Files\\ffmpeg\\bin\\ffmpeg.exe',
    'C:\\Program Files\\Tenorshare\\Tenorshare 4DDiG\\ffmpeg.exe',
    'C:\\Program Files\\Wondershare\\Recoverit - Data Recovery\\ffmpeg.exe',
    path.join(process.env.LOCALAPPDATA || '', 'Microsoft\\WinGet\\Links\\ffmpeg.exe'),
    'C:\\ProgramData\\chocolatey\\bin\\ffmpeg.exe'
  ];
  for (const c of candidates) {
    if (c && fs.existsSync(c)) {
      cachedFfmpegPath = c;
      return cachedFfmpegPath;
    }
  }
  try {
    const r = require('child_process').spawnSync('where', ['ffmpeg'], { encoding: 'utf8', timeout: 3000, windowsHide: true });
    if (r.status === 0 && r.stdout) {
      const first = r.stdout.split(/\r?\n/).map(s => s.trim()).find(s => s && fs.existsSync(s));
      if (first) {
        cachedFfmpegPath = first;
        return cachedFfmpegPath;
      }
    }
  } catch (_) {}
  cachedFfmpegPath = '';
  return '';
}

function runFfmpeg(args, timeoutMs = 300000) {
  return new Promise((resolve) => {
    const exe = findFfmpegExe();
    if (!exe) return resolve({ ok: false, error: 'FFmpeg not found on this PC' });
    const proc = spawn(exe, args, { windowsHide: true });
    let stderr = '';
    const timer = setTimeout(() => {
      try { proc.kill('SIGKILL'); } catch (_) {}
      resolve({ ok: false, error: 'FFmpeg timeout' });
    }, timeoutMs);
    proc.stderr.on('data', (d) => {
      stderr += d.toString();
      if (stderr.length > 8000) stderr = stderr.slice(-4000);
    });
    proc.on('error', (e) => { clearTimeout(timer); resolve({ ok: false, error: e.message }); });
    proc.on('close', (code) => {
      clearTimeout(timer);
      resolve({ ok: code === 0, code, stderr });
    });
  });
}

const TALQA_CLIP_APK = path.join(__dirname, 'TalqaClip.apk');
const installedClipSerials = new Set();

async function ensureTalqaClipInstalled(serial) {
  if (!serial || installedClipSerials.has(serial)) return true;
  const chk = await runAdb(['-s', serial, 'shell', 'pm path com.talqaphone.clip'], 5000);
  if (chk.out && chk.out.includes('package:')) {
    installedClipSerials.add(serial);
    return true;
  }
  if (!fs.existsSync(TALQA_CLIP_APK)) return false;
  const inst = await runAdb(['-s', serial, 'install', '-r', TALQA_CLIP_APK], 30000);
  if (inst.ok || (inst.out && inst.out.includes('Success'))) {
    await runAdb(['-s', serial, 'shell', 'pm grant com.talqaphone.clip android.permission.READ_MEDIA_IMAGES'], 5000);
    await runAdb(['-s', serial, 'shell', 'pm grant com.talqaphone.clip android.permission.READ_MEDIA_VIDEO'], 5000);
    await runAdb(['-s', serial, 'shell', 'pm grant com.talqaphone.clip android.permission.READ_EXTERNAL_STORAGE'], 5000);
    installedClipSerials.add(serial);
    return true;
  }
  return false;
}

function fastPullFile(serial, remotePath, localPath) {
  return new Promise((resolve) => {
    const partPath = localPath + '.part_' + crypto.randomBytes(4).toString('hex');
    const child = spawn(ADB_EXE, ['-s', serial, 'exec-out', `cat ${shQuote(remotePath)}`], { windowsHide: true });
    const ws = fs.createWriteStream(partPath, { highWaterMark: 262144 });
    let timedOut = false;
    let settled = false;
    let bytes = 0;
    const cleanup = () => { try { fs.unlinkSync(partPath); } catch (_) {} };
    const finish = (ok) => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      if (!ok) cleanup();
      resolve(ok);
    };
    const timer = setTimeout(() => {
      timedOut = true;
      try { child.kill(); } catch (_) {}
      try { ws.destroy(); } catch (_) {}
      finish(false);
    }, 12000);
    child.stdout.on('data', (c) => { bytes += c.length; });
    child.stdout.pipe(ws);
    let procCode = -1;
    let procClosed = false;
    let wsFinished = false;
    const tryComplete = () => {
      if (!procClosed || !wsFinished) return;
      if (!timedOut && procCode === 0 && bytes > 500) {
        try {
          if (fs.existsSync(localPath)) fs.unlinkSync(localPath);
          fs.renameSync(partPath, localPath);
          finish(true);
          return;
        } catch (_) {}
      }
      finish(false);
    };
    child.on('close', (code) => { procCode = code; procClosed = true; tryComplete(); });
    child.on('error', () => { finish(false); });
    ws.on('finish', () => { wsFinished = true; tryComplete(); });
    ws.on('error', () => { finish(false); });
  });
}

const recentShots = new Map();
const recentShotHashes = new Map();
function markRecentShot(name, buf) {
  const now = Date.now();
  if (name) recentShots.set(name, now);
  if (buf && buf.length) {
    const h = crypto.createHash('md5').update(buf).digest('hex');
    recentShotHashes.set(h, now);
  }
  for (const [k, ts] of recentShots) if (now - ts > 15000) recentShots.delete(k);
  for (const [k, ts] of recentShotHashes) if (now - ts > 15000) recentShotHashes.delete(k);
}
function isRecentShot(name, buf) {
  const now = Date.now();
  if (name) {
    const ts = recentShots.get(name);
    if (ts && now - ts < 15000) return true;
  }
  if (buf && buf.length) {
    const h = crypto.createHash('md5').update(buf).digest('hex');
    const ts = recentShotHashes.get(h);
    if (ts && now - ts < 15000) return true;
  }
  return false;
}

async function handleNewScreenshot(serial, dirPath, filename) {
  if (!filename || filename.startsWith('.') || filename === lastSeenScreenshot || isRecentShot(filename, null)) return;
  const ext = path.extname(filename).toLowerCase();
  if (!['.jpg', '.jpeg', '.png', '.webp'].includes(ext)) return;
  lastSeenScreenshot = filename;
  markRecentShot(filename, null);

  const baseDir = (dirPath || '/sdcard/Pictures/Screenshots').replace(/\/+$/, '');
  const remote = `${baseDir}/${filename}`;
  const local = path.join(DOWNLOAD_DIR, sanitizeWinName(filename));
  const ok = serial ? await fastPullFile(serial, remote, local) : await conn.companionDownloadToFile(remote, local);
  if (ok && fs.existsSync(local)) {
    const buf = await fsp.readFile(local).catch(() => null);
    if (!buf || isRecentShot(null, buf)) return;
    markRecentShot(filename, buf);
    suppressPcClipEchoUntil = Date.now() + 2500;
    await copyImageToClipboard(local);
    const hOut = await sendClipCmdRaw('GET_IMG|');
    if (hOut && (hOut.startsWith('IMG|') || hOut.startsWith('SAME|'))) {
      lastSyncedImgHash = hOut.split('|')[1] || lastSyncedImgHash;
      saveLastClipState();
    }
    invalidateDirCache(baseDir);
    broadcastSse('screenshot', { name: filename, local });
    console.log('[AutoShot TURBO] Copied to PC clipboard:', filename);
  }
}

// Pre-warm clipboard + thumb daemons immediately at startup
ensureClipDaemon();
ensureThumbDaemon();

// INSTANT kernel-level inotifyd watcher (<0.2s latency, 0% CPU polling!)
let lastWatcherCheckAt = 0;
let lastWatcherFailAt = 0;
let watcherBackoffMs = 3000;
async function ensureScreenshotWatcher() {
  if (!autoSyncScreenshots) {
    if (inotifyProc) { try { inotifyProc.kill(); } catch (_) {} inotifyProc = null; }
    return;
  }
  const now = Date.now();
  // When Wi-Fi Companion is active, skip spawning adb.exe every 3s (only check every 15s)
  if (conn.isCompanionAlive() && (now - lastWatcherCheckAt < 15000)) return;
  if (now - lastWatcherFailAt < watcherBackoffMs) return;
  lastWatcherCheckAt = now;

  const serial = await getActiveSerial();
  if (!serial) {
    if (inotifyProc) { try { inotifyProc.kill(); } catch (_) {} inotifyProc = null; }
    inotifySerial = null;
    return;
  }
  if (inotifyProc && !inotifyProc.killed && inotifyProc.exitCode === null && inotifySerial === serial) {
    return;
  }
  if (inotifyProc) { try { inotifyProc.kill(); } catch (_) {} }
  inotifySerial = serial;

  const watchCmd = 'dirs=""; for d in /sdcard/Pictures/Screenshots /sdcard/DCIM/Screenshots /sdcard/Screenshots; do [ -d "$d" ] && dirs="$dirs $d:wy"; done; [ -n "$dirs" ] && exec inotifyd - $dirs';
  const proc = spawn(ADB_EXE, ['-s', serial, 'shell', watchCmd], {
    stdio: ['ignore', 'pipe', 'ignore'],
    windowsHide: true
  });
  inotifyProc = proc;

  let lineBuf = '';
  proc.stdout.on('data', (chunk) => {
    if (!autoSyncScreenshots) return;
    lineBuf += chunk.toString('utf8');
    const lines = lineBuf.split(/\r?\n/);
    lineBuf = lines.pop();
    for (const line of lines) {
      const parts = line.trim().split('\t');
      const dirPath = parts.length >= 3 ? parts[1].trim() : '/sdcard/Pictures/Screenshots';
      const fname = parts.length >= 3 ? parts[2].trim() : '';
      if (fname && !fname.startsWith('.pending') && !fname.startsWith('.')) {
        handleNewScreenshot(serial, dirPath, fname);
      }
    }
  });
  const procStartedAt = Date.now();
  proc.on('error', () => {
    if (inotifyProc === proc) inotifyProc = null;
    lastWatcherFailAt = Date.now();
    watcherBackoffMs = Math.min(60000, watcherBackoffMs * 2);
  });
  proc.on('exit', () => {
    if (inotifyProc === proc) inotifyProc = null;
    if (Date.now() - procStartedAt < 4000) {
      lastWatcherFailAt = Date.now();
      watcherBackoffMs = Math.min(60000, watcherBackoffMs * 2);
    } else {
      watcherBackoffMs = 3000;
    }
  });
}

// Companion Fallback Screenshot Watcher (guaranteed delivery even if OEM freezes Android FileObserver!)
let lastCompMediaSig = '';
let compShotPollBusy = false;
setInterval(async () => {
  if (!autoSyncScreenshots || compShotPollBusy) return;
  if (inotifyProc && !inotifyProc.killed && inotifyProc.exitCode === null) return;
  if (!conn.isCompanionAlive()) return;
  compShotPollBusy = true;
  try {
    const mv = await companionJson('GET', '/media-version', null, 2500);
    const sig = mv && mv.sig ? String(mv.sig) : '';
    if (!sig || sig === lastCompMediaSig) return;
    const isFirst = !lastCompMediaSig;
    lastCompMediaSig = sig;
    if (isFirst) return;
    const nowSec = Math.floor(Date.now() / 1000);
    for (const dir of ['/sdcard/Pictures/Screenshots', '/sdcard/DCIM/Screenshots']) {
      const lr = await companionJson('GET', `/list?dir=${encodeURIComponent(dir)}`, null, 3500);
      if (!lr || !Array.isArray(lr.items)) continue;
      for (const it of lr.items) {
        if (!it || it.isDir || !it.name || it.name.startsWith('.')) continue;
        const ext = path.extname(it.name).toLowerCase();
        if (!['.png', '.jpg', '.jpeg', '.webp'].includes(ext)) continue;
        const mtime = Number(it.mtime) || 0;
        if (mtime > 0 && Math.abs(nowSec - mtime) <= 25 && !isRecentShot(it.name, null)) {
          await handleNewScreenshot(null, dir, it.name);
        }
      }
    }
  } catch (_) {}
  finally { compShotPollBusy = false; }
}, 4000);

setInterval(ensureScreenshotWatcher, 3000);
ensureScreenshotWatcher();

const inflightPulls = new Map();
const fileSizeCache = new Map();
const dirListCache = new Map(); // dir -> { ts, items }
const dirListInflight = new Map();
const thumbMemCache = new Map(); // cacheKey -> Buffer (RAM cache up to 4000 thumbs = ~45MB -> 0.05ms across ALL folders!)
const MAX_RAM_THUMBS = 4000;
const bulkSyncingDirs = new Set();
const viewInFlight = new Map(); // remotePath -> Promise<result>
const stagingInFlight = new Map(); // remotePath -> Promise<string|null>
const videoMetaCache = new Map(); // remotePath -> { totalSize, headBuf, tailStart, tailBuf, mime, ts }
const videoPrewarmInFlight = new Map();
const MAX_VIDEO_META_CACHE = 48;
const VIDEO_HEAD_BYTES = 256 * 1024;
const VIDEO_TAIL_BYTES = 512 * 1024;

function putVideoMeta(remotePath, patch) {
  let cur = videoMetaCache.get(remotePath);
  if (!cur) {
    if (videoMetaCache.size >= MAX_VIDEO_META_CACHE) {
      const oldest = videoMetaCache.keys().next().value;
      videoMetaCache.delete(oldest);
    }
    cur = { totalSize: 0, headBuf: null, tailStart: -1, tailBuf: null, mime: getMime(remotePath), ts: Date.now() };
  } else {
    videoMetaCache.delete(remotePath);
  }
  Object.assign(cur, patch, { ts: Date.now() });
  videoMetaCache.set(remotePath, cur);
  if (cur.totalSize > 0) fileSizeCache.set(remotePath, cur.totalSize);
  return cur;
}

async function prewarmVideoMeta(remotePath) {
  const existing = videoMetaCache.get(remotePath);
  if (existing && existing.headBuf && existing.tailBuf && existing.totalSize > 0) return existing;
  if (videoPrewarmInFlight.has(remotePath)) return videoPrewarmInFlight.get(remotePath);
  const p = (async () => {
    try {
    const comp = await getCompanion();
      if (!comp) return null;
      const headEnd = VIDEO_HEAD_BYTES - 1;
      const rHead = await companionReq('GET', `/file?path=${encodeURIComponent(remotePath)}`, null, { Range: `bytes=0-${headEnd}` }, 8000);
      if (!rHead.ok || !rHead.body || !rHead.body.length) return null;
      const cr = (rHead.headers && rHead.headers['content-range']) || '';
      const m = /bytes\s+(\d+)-(\d+)\/(\d+)/i.exec(cr);
      const totalSize = m ? parseInt(m[3], 10) : rHead.body.length;
      const mime = (rHead.headers && rHead.headers['content-type']) || getMime(remotePath);
      const entry = putVideoMeta(remotePath, { totalSize, headBuf: rHead.body, mime });
      if (totalSize > VIDEO_HEAD_BYTES) {
        const tailStart = Math.max(0, totalSize - VIDEO_TAIL_BYTES);
        const rTail = await companionReq('GET', `/file?path=${encodeURIComponent(remotePath)}`, null, { Range: `bytes=${tailStart}-${totalSize - 1}` }, 10000);
        if (rTail.ok && rTail.body && rTail.body.length) {
          putVideoMeta(remotePath, { tailStart, tailBuf: rTail.body });
        }
      } else {
        putVideoMeta(remotePath, { tailStart: 0, tailBuf: rHead.body });
      }
      return entry;
    } catch (_) {
      return null;
    } finally {
      videoPrewarmInFlight.delete(remotePath);
    }
  })();
  videoPrewarmInFlight.set(remotePath, p);
  return p;
}

function tryServeVideoRangeFromRam(req, res, remotePath, fallbackMime) {
  const meta = videoMetaCache.get(remotePath);
  if (!meta || !meta.totalSize) return false;
  const rangeHdr = req.headers.range;
  if (!rangeHdr) return false;
  const m = /^bytes=(\d*)-(\d*)$/i.exec(rangeHdr.trim());
  if (!m) return false;
  const total = meta.totalSize;
  let start = m[1] !== '' ? parseInt(m[1], 10) : NaN;
  let end = m[2] !== '' ? parseInt(m[2], 10) : NaN;
  const isOpen = m[2] === '';
  if (isNaN(start) && !isNaN(end)) {
    start = Math.max(0, total - end);
    end = total - 1;
  }
  if (isNaN(start) || start < 0 || start >= total) return false;

  // Serve initial probe bytes=0- or explicit range inside headBuf (0..256KB) in <1ms!
  if (meta.headBuf && start < meta.headBuf.length) {
    const reqEnd = isOpen ? (meta.headBuf.length - 1) : Math.min(end, total - 1);
    if (reqEnd < meta.headBuf.length && reqEnd >= start) {
      const slice = meta.headBuf.subarray(start, reqEnd + 1);
      res.writeHead(206, {
        'Content-Type': meta.mime || fallbackMime,
        'Content-Length': slice.length,
        'Content-Range': `bytes ${start}-${reqEnd}/${total}`,
        'Accept-Ranges': 'bytes',
        'Cache-Control': 'public, max-age=3600'
      });
      res.end(slice);
      return true;
    }
  }
  // Serve tail moov atom request completely inside tailBuf in <1ms!
  if (meta.tailBuf && meta.tailStart >= 0 && start >= meta.tailStart) {
    const tailEnd = meta.tailStart + meta.tailBuf.length - 1;
    const reqEnd = isOpen ? tailEnd : Math.min(end, total - 1);
    if (reqEnd <= tailEnd && reqEnd >= start) {
      const off = start - meta.tailStart;
      const slice = meta.tailBuf.subarray(off, off + (reqEnd - start) + 1);
      res.writeHead(206, {
        'Content-Type': meta.mime || fallbackMime,
        'Content-Length': slice.length,
        'Content-Range': `bytes ${start}-${reqEnd}/${total}`,
        'Accept-Ranges': 'bytes',
        'Cache-Control': 'public, max-age=3600'
      });
      res.end(slice);
      return true;
    }
  }
  return false;
}

function putRamThumb(key, buf) {
  if (!buf || buf.length < 200) return;
  if (thumbMemCache.size >= MAX_RAM_THUMBS) {
    const oldest = thumbMemCache.keys().next().value;
    thumbMemCache.delete(oldest);
  }
  thumbMemCache.set(key, buf);
}

function sendJpegBuf(res, buf) {
  res.writeHead(200, {
    'Content-Type': 'image/jpeg',
    'Content-Length': buf.length,
    'Cache-Control': 'public, max-age=31536000, immutable'
  });
  res.end(buf);
}

async function readCachedThumbAsync(cacheKey, diskPath) {
  const mem = thumbMemCache.get(cacheKey);
  if (mem) return mem;
  try {
    const buf = await fsp.readFile(diskPath);
    if (buf && buf.length > 200) {
      putRamThumb(cacheKey, buf);
      return buf;
    }
  } catch (_) {}
  return null;
}

function readCachedThumb(cacheKey, diskPath) {
  const mem = thumbMemCache.get(cacheKey);
  if (mem) return mem;
  try {
    if (fs.existsSync(diskPath)) {
      const buf = fs.readFileSync(diskPath);
      if (buf.length > 200) {
        putRamThumb(cacheKey, buf);
        return buf;
      }
    }
  } catch (_) {}
  return null;
}

// Pure-JS zero-dependency POSIX USTAR tar unpacker -> extracts dozens of thumbnails from ONE single adb exec-out stream!
function streamTarThumbs(serial, remoteThumbDir, idToTargets) {
  return new Promise((resolve) => {
    const ids = Array.from(idToTargets.keys());
    if (!ids.length) { resolve(0); return; }
    const filesArg = ids.map(id => `${id}.jpg`).join(' ');
    const cmd = `cd "${remoteThumbDir}" && tar -cf - ${filesArg} 2>/dev/null`;
    const child = spawn(ADB_EXE, ['-s', serial, 'exec-out', cmd], { windowsHide: true });
    const chunks = [];
    const timer = setTimeout(() => { try { child.kill(); } catch (_) {} }, 20000);
    child.stdout.on('data', c => chunks.push(c));
    child.on('close', () => {
      clearTimeout(timer);
      const buf = Buffer.concat(chunks);
      let off = 0;
      let count = 0;
      while (off + 512 <= buf.length) {
        const hdr = buf.subarray(off, off + 512);
        if (hdr[0] === 0) break;
        let nameEnd = hdr.indexOf(0, 0);
        if (nameEnd < 0 || nameEnd > 100) nameEnd = 100;
        const name = hdr.subarray(0, nameEnd).toString('utf8').replace(/^\.\//, '').trim();
        const sizeStr = hdr.subarray(124, 136).toString('ascii').replace(/\0.*$/, '').trim();
        const size = parseInt(sizeStr, 8) || 0;
        off += 512;
        if (size > 0 && off + size <= buf.length) {
          const data = Buffer.from(buf.subarray(off, off + size));
          const id = name.replace(/\.jpg$/i, '');
          const targets = idToTargets.get(id);
          if (targets && data.length > 500) {
            for (const tgt of targets) {
              try { fs.writeFileSync(tgt.diskPath, data); } catch (_) {}
              putRamThumb(tgt.cacheKey, data);
              count++;
            }
          }
        }
        off += Math.ceil(size / 512) * 512;
      }
      resolve(count);
    });
    child.on('error', () => { clearTimeout(timer); resolve(0); });
  });
}

// ONE-SHOT BACKGROUND BULK SYNC: pulls ALL missing thumbnails for a folder in 1-2 tar streams instead of 100+ adb spawns!
async function bulkSyncDirThumbs(serial, dir, items) {
  if (!serial || !items || !items.length || bulkSyncingDirs.has(dir)) return;
  const imgItems = items.filter(it => it.kind === 'image');
  const vidItems = items.filter(it => it.kind === 'video');
  if (!imgItems.length && !vidItems.length) return;
  bulkSyncingDirs.add(dir);
  try {
    if (imgItems.length) {
      await getImageId(serial, '_warm_');
      const missingImgs = new Map(); // id -> [{ cacheKey, diskPath }]
      for (const it of imgItems) {
        const cacheKey = 'th_' + Buffer.from(it.path).toString('base64url');
        const diskPath = path.join(CACHE_DIR, cacheKey + '.jpg');
        if (thumbMemCache.has(cacheKey) || fs.existsSync(diskPath)) {
          // Warm RAM cache from SSD silently so scroll hits 0.05ms RAM!
          if (!thumbMemCache.has(cacheKey)) readCachedThumb(cacheKey, diskPath);
          continue;
        }
        const id = imageIdMap.get(it.name);
        if (id) {
          if (!missingImgs.has(id)) missingImgs.set(id, []);
          missingImgs.get(id).push({ cacheKey, diskPath });
        }
      }
      const entries = Array.from(missingImgs.entries());
      for (let i = 0; i < entries.length; i += 80) {
        await streamTarThumbs(serial, '/sdcard/Pictures/.thumbnails', new Map(entries.slice(i, i + 80)));
      }
    }
    if (vidItems.length) {
      await ensureVideoMap(serial);
      const missingVids = new Map();
      for (const it of vidItems) {
        const cacheKey = 'vth_' + Buffer.from(it.path || it.name).toString('base64url');
        const diskPath = path.join(CACHE_DIR, cacheKey + '.jpg');
        if (thumbMemCache.has(cacheKey) || fs.existsSync(diskPath)) {
          if (!thumbMemCache.has(cacheKey)) readCachedThumb(cacheKey, diskPath);
          continue;
        }
        const id = videoIdMap.get(it.name);
        if (id) {
          if (!missingVids.has(id)) missingVids.set(id, []);
          missingVids.get(id).push({ cacheKey, diskPath });
        }
      }
      const entries = Array.from(missingVids.entries());
      for (let i = 0; i < entries.length; i += 80) {
        await streamTarThumbs(serial, '/sdcard/Movies/.thumbnails', new Map(entries.slice(i, i + 80)));
      }
    }
  } catch (_) {}
  finally {
    bulkSyncingDirs.delete(dir);
  }
}
let videoIdMap = new Map();
let videoDurMap = new Map();
let videoIdMapTs = 0;
let videoIdInflight = null;
let imageIdMap = new Map();
let imageIdMapTs = 0;
let imageIdInflight = null;

const folderMetaCache = new Map();

function computeDirStatsFromItems(items) {
  let total = 0, files = 0, dirs = 0, photos = 0, videos = 0, audio = 0;
  if (Array.isArray(items)) {
    for (const it of items) {
      if (!it) continue;
      total++;
      if (it.isDir) {
        dirs++;
      } else {
        files++;
        const k = it.kind || '';
        const low = String(it.name || '').toLowerCase();
        if (k === 'image' || /\.(jpg|jpeg|png|webp|gif|bmp|heic|heif)$/i.test(low)) photos++;
        else if (k === 'video' || /\.(mp4|mkv|mov|webm|avi|3gp|m4v)$/i.test(low)) videos++;
        else if (k === 'audio' || /\.(mp3|m4a|wav|ogg|flac|aac|opus|amr|wma|aiff)$/i.test(low)) audio++;
      }
    }
  }
  return { total, files, dirs, photos, videos, audio };
}

function attachCachedDirStats(items) {
  if (!Array.isArray(items)) return items;
  const now = Date.now();
  for (const it of items) {
    if (!it || !it.isDir || it.isAlbum) continue;
    if (it.dirStats && typeof it.dirStats.total === 'number') {
      folderMetaCache.set(it.path, { ts: now, ...it.dirStats });
      continue;
    }
    const fm = folderMetaCache.get(it.path);
    if (fm && (now - fm.ts < 300000)) {
      it.dirStats = { total: fm.total, files: fm.files, dirs: fm.dirs, photos: fm.photos, videos: fm.videos, audio: fm.audio };
      continue;
    }
    const dl = dirListCache.get(it.path);
    if (dl && Array.isArray(dl.items) && (now - dl.ts < 300000)) {
      const st = computeDirStatsFromItems(dl.items);
      folderMetaCache.set(it.path, { ts: dl.ts, ...st });
      it.dirStats = st;
    }
  }
  return items;
}

function invalidateDirCache(dirPath) {
  global._albumsCache = null;
  global._bigFilesCache = null;
  try { fs.unlinkSync(path.join(CACHE_DIR, 'albums_cache.json')); } catch (_) {}
  if (!dirPath) { dirListCache.clear(); folderMetaCache.clear(); return; }
  dirListCache.delete('__all_media__');
  dirListCache.delete('__all_videos__');
  const clean = dirPath.replace(/\/+$/, '') || '/sdcard';
  dirListCache.delete(clean);
  folderMetaCache.delete(clean);
  const parent = clean.slice(0, clean.lastIndexOf('/')) || '/sdcard';
  dirListCache.delete(parent);
  folderMetaCache.delete(parent);
}

async function fetchDirList(serial, dir) {
  if (dirListInflight.has(dir)) return dirListInflight.get(dir);
  const p = (async () => {
    const r = await runAdb(['-s', serial, 'shell', `ls -lpt ${shQuote(dir + '/')}`], 12000);
    const dirs = [];
    const files = [];
    let orderIdx = 0;

    for (const raw of r.out.split(/\r?\n/)) {
      const line = raw.trim();
      if (!line || line.startsWith('total ') || line.startsWith('ls:')) continue;
      const m = line.match(/^([\-dlcbps][rwxstST\-+@.]{8,})\s+\d+\s+\S+\s+\S+\s+(\d+)\s+(\d{4}-\d{2}-\d{2}\s+\d{2}:\d{2})\s+(.+)$/);
      if (!m) continue;

      const perms = m[1];
      const rawSize = parseInt(m[2], 10) || 0;
      const dateStr = m[3];
      let rawName = m[4].trim();
      if (perms.startsWith('l') && rawName.includes(' -> ')) {
        rawName = rawName.split(' -> ')[0].trim();
      }
      if (!rawName || rawName === './' || rawName === '../' || rawName === '.' || rawName === '..') continue;

      const isDir = perms.startsWith('d') || rawName.endsWith('/');
      const cleanName = rawName.endsWith('/') ? rawName.slice(0, -1) : rawName;
      if (!cleanName || cleanName.startsWith('.')) continue;

      const ext = isDir ? '' : path.extname(cleanName).toLowerCase();
      let kind = isDir ? 'dir' : 'file';
      if (['.jpg', '.jpeg', '.png', '.webp', '.gif', '.bmp', '.heic'].includes(ext)) kind = 'image';
      else if (['.mp4', '.mkv', '.mov', '.webm', '.3gp'].includes(ext)) kind = 'video';
      else if (ext === '.pdf') kind = 'pdf';
      else if (['.mp3', '.wav', '.m4a', '.ogg', '.flac', '.aac'].includes(ext)) kind = 'audio';
      else if (ext === '.apk') kind = 'apk';

      const fullPath = `${dir}/${cleanName}`;
      const size = isDir ? 0 : rawSize;
      const mtime = Date.parse(dateStr.replace(' ', 'T')) || 0;
      if (!isDir && size > 0) fileSizeCache.set(fullPath, size);

      const entry = { name: cleanName, path: fullPath, isDir, kind, ext, size, date: dateStr, mtime, order: orderIdx++ };
      if (isDir) dirs.push(entry);
      else files.push(entry);
    }

    dirs.sort((a, b) => a.name.localeCompare(b.name, undefined, { numeric: true, sensitivity: 'base' }));
    if (files.some(f => f.kind === 'video')) {
      await ensureVideoMap(serial);
      for (const f of files) {
        if (f.kind === 'video') {
          const durMs = videoDurMap.get(f.name);
          if (durMs > 0) f.duration = Math.max(1, Math.round(durMs / 1000));
        }
      }
    }
    const items = dirs.concat(files);
    dirListCache.set(dir, { ts: Date.now(), items });
    // Kick off silent 1-shot bulk tar thumbnail sync + RAM warm-up for this directory!
    bulkSyncDirThumbs(serial, dir, items).catch(() => {});
    return items;
  })().finally(() => { dirListInflight.delete(dir); });
  dirListInflight.set(dir, p);
  return p;
}

async function getImageId(serial, displayName) {
  const now = Date.now();
  if (now - imageIdMapTs > 120000 || imageIdMap.size === 0) {
    if (!imageIdInflight) {
      imageIdInflight = (async () => {
        const r = await runAdb(['-s', serial, 'shell', 'content query --uri content://media/external/images/media --projection _id:_display_name 2>/dev/null'], 10000);
        const next = new Map();
        for (const line of r.out.split(/\r?\n/)) {
          const m = line.match(/_id=(\d+),\s*_display_name=(.+)$/);
          if (m) next.set(m[2].trim(), m[1].trim());
        }
        if (next.size > 0) {
          imageIdMap = next;
          imageIdMapTs = Date.now();
        }
      })().finally(() => { imageIdInflight = null; });
    }
    await imageIdInflight;
  }
  return imageIdMap.get(displayName) || null;
}

async function ensureVideoMap(serial) {
  const now = Date.now();
  if (now - videoIdMapTs > 120000 || videoIdMap.size === 0) {
    if (!videoIdInflight) {
      videoIdInflight = (async () => {
        const r = await runAdb(['-s', serial, 'shell', 'content query --uri content://media/external/video/media --projection _id:_display_name:duration 2>/dev/null'], 8000);
        const nextIds = new Map();
        const nextDurs = new Map();
        for (const line of r.out.split(/\r?\n/)) {
          const m = line.match(/_id=(\d+),\s*_display_name=(.+?),\s*duration=(\d+|NULL)$/);
          if (m) {
            const nm = m[2].trim();
            nextIds.set(nm, m[1].trim());
            const d = parseInt(m[3], 10);
            if (!isNaN(d) && d > 0) nextDurs.set(nm, d);
          } else {
            const m2 = line.match(/_id=(\d+),\s*_display_name=(.+)$/);
            if (m2) nextIds.set(m2[2].trim(), m2[1].trim());
          }
        }
        if (nextIds.size > 0) {
          videoIdMap = nextIds;
          videoDurMap = nextDurs;
          videoIdMapTs = Date.now();
        }
      })().finally(() => { videoIdInflight = null; });
    }
    await videoIdInflight;
  }
}

async function getVideoId(serial, displayName) {
  await ensureVideoMap(serial);
  return videoIdMap.get(displayName) || null;
}

function ensurePulled(serial, remotePath, localCache) {
  if (fs.existsSync(localCache)) return Promise.resolve(true);
  if (inflightPulls.has(localCache)) return inflightPulls.get(localCache);

  const partFile = localCache + '.part_' + Date.now();
  const promise = queuedPull(async () => {
    const r = await runAdb(['-s', serial, 'pull', remotePath, partFile], 180000);
    if (r.ok && fs.existsSync(partFile)) {
      try { fs.renameSync(partFile, localCache); } catch (_) {
        try { fs.copyFileSync(partFile, localCache); fs.unlinkSync(partFile); } catch (_) {}
      }
      return fs.existsSync(localCache);
    }
    try { fs.unlinkSync(partFile); } catch (_) {}
    return false;
  }).finally(() => {
    inflightPulls.delete(localCache);
  });

  inflightPulls.set(localCache, promise);
  return promise;
}

// ==================== 1-CLICK AUTO-UPDATER (GITHUB RELEASES) ====================
const VERSION_FILE = path.join(__dirname, 'version.json');
let updateState = { stage: 'idle', pct: 0, error: '' };
let cachedUpdateCheck = null;
let cachedUpdateCheckAt = 0;

function getVersionInfo() {
  try {
    if (fs.existsSync(VERSION_FILE)) {
      const raw = fs.readFileSync(VERSION_FILE, 'utf8').replace(/^\uFEFF/, '');
      const v = JSON.parse(raw);
      return {
        version: String(v.version || '1.0.0').replace(/^v/i, ''),
        repo: String(v.repo || 'hmaki1993/TalqaPhone')
      };
    }
  } catch (_) {}
  return { version: '1.0.0', repo: 'hmaki1993/TalqaPhone' };
}

function compareSemver(a, b) {
  const pa = String(a || '0').replace(/^v/i, '').split('.').map(n => parseInt(n, 10) || 0);
  const pb = String(b || '0').replace(/^v/i, '').split('.').map(n => parseInt(n, 10) || 0);
  const len = Math.max(pa.length, pb.length);
  for (let i = 0; i < len; i++) {
    const x = pa[i] || 0, y = pb[i] || 0;
    if (x > y) return 1;
    if (x < y) return -1;
  }
  return 0;
}

function httpsFetchJson(urlStr, timeoutMs = 6000, redirects = 0) {
  return new Promise((resolve) => {
    if (redirects > 5) return resolve(null);
    try {
      const req = https.get(urlStr, {
        headers: { 'User-Agent': 'TalqaPhone-Updater/1.0', 'Accept': 'application/vnd.github+json' },
        timeout: timeoutMs
      }, (res) => {
        if (res.statusCode >= 300 && res.statusCode < 400 && res.headers.location) {
          res.resume();
          return resolve(httpsFetchJson(res.headers.location, timeoutMs, redirects + 1));
        }
        const chunks = [];
        res.on('data', c => chunks.push(c));
        res.on('end', () => {
          if (res.statusCode !== 200 || !res.complete) return resolve(null);
          try { resolve(JSON.parse(Buffer.concat(chunks).toString('utf8'))); }
          catch (_) { resolve(null); }
        });
        res.on('error', () => resolve(null));
      });
      req.on('timeout', () => { req.destroy(); resolve(null); });
      req.on('error', () => resolve(null));
    } catch (_) { resolve(null); }
  });
}

function httpsDownloadFile(urlStr, dstPath, onProgress, redirects = 0) {
  return new Promise((resolve, reject) => {
    if (redirects > 6) return reject(new Error('Too many redirects'));
    const req = https.get(urlStr, {
      headers: { 'User-Agent': 'TalqaPhone-Updater/1.0' },
      timeout: 30000
    }, (res) => {
      if (res.statusCode >= 300 && res.statusCode < 400 && res.headers.location) {
        res.resume();
        return resolve(httpsDownloadFile(res.headers.location, dstPath, onProgress, redirects + 1));
      }
      if (res.statusCode !== 200) {
        res.resume();
        return reject(new Error('HTTP ' + res.statusCode));
      }
      const total = parseInt(res.headers['content-length'] || '0', 10);
      let got = 0;
      const out = fs.createWriteStream(dstPath);
      res.on('data', chunk => {
        got += chunk.length;
        if (onProgress && total > 0) onProgress(Math.min(99, Math.round((got * 100) / total)));
      });
      res.on('error', (e) => { try { out.destroy(); } catch (_) {} reject(e); });
      res.on('aborted', () => { try { out.destroy(); } catch (_) {} reject(new Error('Download aborted')); });
      res.pipe(out);
      out.on('finish', () => {
        if (!res.complete || (total > 0 && got !== total)) {
          out.close(() => reject(new Error('Incomplete download')));
          return;
        }
        out.close(() => resolve());
      });
      out.on('error', (e) => reject(e));
    });
    req.on('timeout', () => { req.destroy(); reject(new Error('Download timeout')); });
    req.on('error', (e) => reject(e));
  });
}

const LAN_PHONE_ROUTES = new Set([
  '/remote',
  '/remote.html',
  '/api/lan-ping',
  '/qrcode.min.js',
  '/logo_talqaphone.png',
  '/download/TalqaPhone.apk',
  '/api/install-phone-app',
  '/api/qr-info',
  '/api/companion-pair',
  '/api/companion-unpair',
  '/api/phone-heartbeat',
  '/api/phone-clip-text',
  '/api/phone-screenshot',
  '/api/phone-notif',
  '/api/scan-upload',
  '/api/scan-state',
  '/api/pc-remote/info',
  '/api/pc-remote/frame',
  '/api/pc-remote/input',
  '/api/pc-remote/power',
  '/api/pc-remote/privacy',
  '/api/pc-remote/input-lock',
  '/api/pc-remote/open',
  '/api/web-session/create',
  '/api/web-session/list',
  '/api/web-session/revoke',
  '/api/pc-files/roots',
  '/api/pc-files/list',
  '/api/pc-files/download',
  '/api/pc-files/thumb',
  '/api/pc-files/upload',
  '/api/pc-files/upload-chunk',
  '/api/pc-files/upload-commit',
  '/api/pc-files/upload-abort',
  '/api/pc-files/delete',
  '/api/pc-files/mkdir',
  '/api/pc-files/open',
  '/api/pc-files/windows',
  '/api/pc-files/win-icon',
  '/api/pc-files/window-action',
  '/api/pc-files/apps',
  '/api/pc-agy/conversations',
  '/api/pc-agy/messages',
  '/api/pc-agy/send',
  '/api/pc-agy/send-image',
  '/api/pc-agy/action',
  '/api/pc-agy/model-popup',
  '/api/pc-agy/model-tap',
  '/api/pc-agy/model-scroll',
  '/api/pc-agy/model-close'
]);

function findFfmpegForPcStream() {
  if (global.__cachedPcFfmpegInfo !== undefined) return global.__cachedPcFfmpegInfo;
  const candidates = [
    path.join(__dirname, 'ffmpeg.exe'),
    path.join(process.env.LOCALAPPDATA || '', 'Microsoft', 'WinGet', 'Links', 'ffmpeg.exe'),
    'ffmpeg'
  ];
  try {
    const capApps = path.join(process.env.LOCALAPPDATA || '', 'CapCut', 'Apps');
    if (fs.existsSync(capApps)) {
      const dirs = fs.readdirSync(capApps).sort().reverse();
      for (const d of dirs) {
        const p = path.join(capApps, d, 'ffmpeg.exe');
        if (fs.existsSync(p)) candidates.push(p);
      }
    }
  } catch (_) {}
  candidates.push(
    'C:\\Program Files\\Wondershare\\Recoverit - Data Recovery\\ffmpeg.exe',
    'C:\\Program Files\\Tenorshare\\Tenorshare 4DDiG\\ffmpeg.exe'
  );

  let fallbackInfo = null;
  for (const exe of candidates) {
    if (exe !== 'ffmpeg' && !fs.existsSync(exe)) continue;
    const cwd = exe === 'ffmpeg' ? __dirname : path.dirname(exe);
    try {
      const encOut = execFileSync(exe, ['-hide_banner', '-encoders'], { cwd, timeout: 6000, encoding: 'utf8', windowsHide: true });
      const fltOut = execFileSync(exe, ['-hide_banner', '-filters'], { cwd, timeout: 6000, encoding: 'utf8', windowsHide: true });
      const probeEnc = (enc) => {
        try {
          execFileSync(exe, [
            '-hide_banner', '-loglevel', 'error',
            '-f', 'lavfi', '-i', 'color=c=black:s=256x256:d=0.04',
            '-frames:v', '1', '-c:v', enc, '-f', 'null', '-'
          ], { cwd, timeout: 6000, encoding: 'utf8', windowsHide: true });
          return true;
        } catch (_) { return false; }
      };
      const hasNvenc = encOut.includes('h264_nvenc') && probeEnc('h264_nvenc');
      const hasX264 = encOut.includes('libx264') && probeEnc('libx264');
      const hasMf = (!hasNvenc && !hasX264 && encOut.includes('h264_mf')) && probeEnc('h264_mf');
      const hasDda = fltOut.includes('ddagrab');
      let hasDdaDup = false;
      if (hasDda) {
        try {
          const ddaHelp = execFileSync(exe, ['-hide_banner', '-h', 'filter=ddagrab'], { cwd, timeout: 4000, encoding: 'utf8', windowsHide: true });
          hasDdaDup = ddaHelp.includes('dup_frames');
        } catch (_) {}
      }
      if (!hasNvenc && !hasMf && !hasX264) continue;
      const info = { exe, cwd, hasNvenc, hasMf, hasX264, hasDda, hasDdaDup };
      if (hasDda && hasNvenc) {
        global.__cachedPcFfmpegInfo = info;
        return info;
      }
      if (hasDda && hasX264) {
        global.__cachedPcFfmpegInfo = info;
        return info;
      }
      if (!fallbackInfo) fallbackInfo = info;
    } catch (_) {}
  }
  global.__cachedPcFfmpegInfo = fallbackInfo;
  return fallbackInfo;
}
setTimeout(() => {
  try {
    setImmediate(() => { try { findFfmpegForPcStream(); } catch (_) {} });
  } catch (_) {}
}, 1500);

const server = http.createServer((req, res) => {
  handleHttpRequest(req, res).catch((err) => {
    try {
      if (!res.headersSent) {
        const code = (err && err.message === 'Payload too large') ? 413
          : (err instanceof SyntaxError ? 400 : 500);
        json(res, { ok: false, error: (err && err.message) || 'Internal server error' }, code);
      } else if (!res.writableEnded) {
        res.end();
      }
    } catch (_) {}
  });
});

async function handleHttpRequest(req, res) {
  const urlObj = new URL(req.url, `http://127.0.0.1:${PORT}`);
  const p = urlObj.pathname;

  if (!isLocalRequest(req) && !LAN_PHONE_ROUTES.has(p)) {
    res.writeHead(403, { 'Content-Type': 'text/plain' });
    res.end('Forbidden');
    return;
  }
  if (isLocalRequest(req) && (!isAllowedOrigin(req) || !isAllowedHost(req))) {
    res.writeHead(403, { 'Content-Type': 'text/plain' });
    res.end('Forbidden Origin');
    return;
  }

  if (p === '/api/lan-ping') {
    res.writeHead(200, {
      'Content-Type': 'image/gif',
      'Cache-Control': 'no-store',
      'Access-Control-Allow-Origin': '*'
    });
    res.end(Buffer.from('R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7', 'base64'));
    return;
  }

  if (p === '/remote' || p === '/remote.html') {
    const r1 = path.join(__dirname, 'remote.html');
    const r2 = path.join(__dirname, 'docs', 'remote.html');
    const rPath = fs.existsSync(r1) ? r1 : (fs.existsSync(r2) ? r2 : '');
    if (rPath) {
      res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8', 'Cache-Control': 'no-store' });
      safeStreamFile(res, rPath);
      return;
    }
  }

  if (p === '/' || p === '/index.html') {
    const uiPath = path.join(__dirname, 'ui.html');
    const ae = String(req.headers['accept-encoding'] || '');
    if (/\bgzip\b/i.test(ae)) {
      res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8', 'Content-Encoding': 'gzip', 'Vary': 'Accept-Encoding', 'Cache-Control': 'no-store' });
      const rs = fs.createReadStream(uiPath);
      const gz = zlib.createGzip({ level: 4 });
      rs.on('error', () => { if (!res.writableEnded) res.end(); });
      res.on('close', () => { try { rs.destroy(); gz.destroy(); } catch (_) {} });
      rs.pipe(gz).pipe(res);
    } else {
      res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8', 'Cache-Control': 'no-store' });
      safeStreamFile(res, uiPath);
    }
    return;
  }

  if (p === '/api/events') {
    res.writeHead(200, {
      'Content-Type': 'text/event-stream; charset=utf-8',
      'Cache-Control': 'no-cache, no-transform',
      'Connection': 'keep-alive',
      'X-Accel-Buffering': 'no'
    });
    res.write(': ok\n\n');
    sseClients.add(res);
    const initPayload = conn.getStatusSnapshot({ autoSyncScreenshots, lastSeenScreenshot });
    try { res.write(`event: status\ndata: ${JSON.stringify(initPayload)}\n\n`); } catch (_) {}
    req.on('close', () => { sseClients.delete(res); });
    return;
  }

  if (p === '/favicon.ico') {
    res.writeHead(200, { 'Content-Type': 'image/x-icon', 'Cache-Control': 'public, max-age=86400' });
    safeStreamFile(res, path.join(__dirname, 'TalqaPhone.ico'));
    return;
  }

  if (p === '/qrcode.min.js' || p === '/pdf.min.js' || p === '/pdf.worker.min.js' || p === '/pdf-lib.min.js') {
    const f = path.join(__dirname, p.slice(1));
    if (!fs.existsSync(f)) { res.writeHead(404); res.end('Not found'); return; }
    const ae = String(req.headers['accept-encoding'] || '');
    if (/\bgzip\b/i.test(ae)) {
      res.writeHead(200, { 'Content-Type': 'application/javascript; charset=utf-8', 'Content-Encoding': 'gzip', 'Vary': 'Accept-Encoding', 'Cache-Control': 'public, max-age=86400' });
      const rs = fs.createReadStream(f);
      const gz = zlib.createGzip({ level: 4 });
      rs.on('error', () => { if (!res.writableEnded) res.end(); });
      res.on('close', () => { try { rs.destroy(); gz.destroy(); } catch (_) {} });
      rs.pipe(gz).pipe(res);
    } else {
      res.writeHead(200, { 'Content-Type': 'application/javascript; charset=utf-8', 'Cache-Control': 'public, max-age=86400' });
      safeStreamFile(res, f);
    }
    return;
  }

  if (p === '/download/TalqaPhone.apk') {
    const apkPath = path.join(__dirname, 'TalqaPhone.apk');
    if (!fs.existsSync(apkPath)) { res.writeHead(404); res.end('APK not found'); return; }
    const stat = fs.statSync(apkPath);
    res.writeHead(200, {
      'Content-Type': 'application/vnd.android.package-archive',
      'Content-Disposition': 'attachment; filename="TalqaPhone.apk"',
      'Content-Length': stat.size
    });
    safeStreamFile(res, apkPath);
    return;
  }

  if (p === '/api/install-phone-app' && req.method === 'POST') {
    const tok = req.headers['x-talqa-token'] || '';
    if (!isLocalRequest(req) && !safeTokenEqual(tok, companionState.token)) {
      return json(res, { ok: false, error: 'Unauthorized' }, 401);
    }
    const apkPath = path.join(__dirname, 'TalqaPhone.apk');
    if (!fs.existsSync(apkPath)) return json(res, { ok: false, error: 'TalqaPhone.apk not found' });
    const serial = await getActiveSerial(true);
    if (!serial) return json(res, { ok: false, error: 'Connect phone via USB/Wi-Fi ADB first' });
    const r = await runAdb(['-s', serial, 'install', '-r', apkPath], 45000);
    if (r.ok || (r.out && r.out.includes('Success'))) {
      await runAdb(['-s', serial, 'shell', 'appops set com.talqaphone.app MANAGE_EXTERNAL_STORAGE allow'], 5000);
      await runAdb(['-s', serial, 'shell', 'pm grant com.talqaphone.app android.permission.CAMERA'], 5000);
      await runAdb(['-s', serial, 'shell', 'pm grant com.talqaphone.app android.permission.POST_NOTIFICATIONS'], 5000);
      await runAdb(['-s', serial, 'shell', 'am start -n com.talqaphone.app/.MainActivity'], 5000);
      return json(res, { ok: true, mode: 'adb', serial });
    }
    return json(res, { ok: false, error: r.err || 'Install failed' });
  }

  if (p === '/api/qr-info') {
    const pcIp = getPcLanIp();
    const local = isLocalRequest(req) && isAllowedHost(req) && isAllowedOrigin(req);
    const verInfo = getVersionInfo();
    let apkVer = 2;
    let remoteApkUrl = 'https://github.com/hmaki1993/TalqaPhone/releases/latest/download/TalqaPhone.apk';
    try {
      const vj = JSON.parse(fs.readFileSync(path.join(__dirname, 'version.json'), 'utf8').replace(/^\uFEFF/, ''));
      apkVer = Number(vj.versionCode || vj.apkVersion || 2);
      if (vj && typeof vj.downloadUrl === 'string' && vj.downloadUrl.startsWith('https://')) {
        remoteApkUrl = vj.downloadUrl;
      }
    } catch (_) {}
    const out = {
      ok: true,
      pcIp,
      pcName: pcDisplayName,
      port: PORT,
      apkUrl: remoteApkUrl,
      lanApkUrl: `http://${pcIp}:${PORT}/download/TalqaPhone.apk`,
      apkVersion: apkVer,
      appVersion: verInfo.version,
      paired: !!conn.isCompanionAlive(),
      pairCount: conn.getPairCount(),
      phoneName: companionState.phoneName || '',
      phoneIp: companionState.phoneIp || ''
    };
    if (local) {
      out.token = companionState.token;
      const rUrl = remoteTunnel.getRemoteUrl();
      let rParam = '';
      if (rUrl) {
        try { rParam = '&r=' + encodeURIComponent(new URL(rUrl).host); } catch (_) {}
      }
      out.remoteUrl = rUrl || '';
      out.qrText = `talqa://${pcIp}:${PORT}/${companionState.token}?pc=${encodeURIComponent(pcDisplayName)}${rParam}`;
    }
    json(res, out);
    return;
  }

  if (p === '/api/phone-heartbeat' && req.method === 'POST') {
    await conn.handleHeartbeat(req, res, readJsonBody, {
      remoteUrl: remoteTunnel.getRemoteUrl() || '',
      remoteEdgeIp: (typeof remoteTunnel.getRemoteEdgeIp === 'function' ? remoteTunnel.getRemoteEdgeIp() : '') || ''
    });
    return;
  }

  if (p.startsWith('/api/web-session/')) {
    const tok = req.headers['x-talqa-token'] || urlObj.searchParams.get('token') || '';
    if (!isLocalRequest(req) && !safeTokenEqual(tok, companionState.token)) {
      res.writeHead(401, { 'Content-Type': 'application/json' });
      res.end('{"ok":false,"error":"Unauthorized"}');
      return;
    }
    if (p === '/api/web-session/create' && req.method === 'POST') {
      pruneWebSessions();
      while (webSessions.size >= 8) {
        const oldestKey = webSessions.keys().next().value;
        if (!oldestKey) break;
        const oldSess = webSessions.get(oldestKey);
        revokeWebSession(oldSess ? oldSess.id : oldestKey);
      }
      const id = 'ws_' + crypto.randomBytes(6).toString('hex');
      const webToken = 'wt_' + crypto.randomBytes(32).toString('hex');
      const now = Date.now();
      const expiresAt = now + WEB_SESSION_TTL_MS;
      webSessions.set(webToken, { id, createdAt: now, expiresAt, sockets: new Set() });
      const remoteUrl = (remoteTunnel && typeof remoteTunnel.getRemoteUrl === 'function')
        ? (remoteTunnel.getRemoteUrl() || '')
        : '';
      return json(res, {
        ok: true,
        id,
        webToken,
        remoteUrl,
        pcName: pcDisplayName,
        expiresAt
      });
    }
    if (p === '/api/web-session/list' && req.method === 'GET') {
      pruneWebSessions();
      const sessions = [];
      for (const sess of webSessions.values()) {
        sessions.push({
          id: sess.id,
          createdAt: sess.createdAt,
          expiresAt: sess.expiresAt,
          connectedCount: sess.sockets ? sess.sockets.size : 0
        });
      }
      return json(res, { ok: true, sessions });
    }
    if (p === '/api/web-session/revoke' && req.method === 'POST') {
      let body = {};
      try { body = await readJsonBody(req); } catch (_) {}
      const target = body && body.all ? true : String((body && body.id) || '').trim();
      const revoked = target ? revokeWebSession(target) : 0;
      return json(res, { ok: true, revoked });
    }
    return json(res, { ok: false, error: 'Not found' }, 404);
  }

  // ==================== REMOTE PC CONTROL (PHONE -> PC OVER WI-FI OR INTERNET!) ====================
  if (p.startsWith('/api/pc-remote/')) {
    const tok = req.headers['x-talqa-token'] || urlObj.searchParams.get('token') || '';
    if (!isLocalRequest(req) && !safeTokenEqual(tok, companionState.token)) {
      res.writeHead(401, { 'Content-Type': 'application/json' });
      res.end('{"ok":false,"error":"Unauthorized"}');
      return;
    }

    if (p === '/api/pc-remote/info') {
      const infoRaw = await sendPcRemoteCmd('INFO', 3000);
      let sw = 1920, sh = 1080, privacy = false, inputLock = false;
      if (infoRaw && infoRaw.startsWith('OK|')) {
        const ps = infoRaw.split('|');
        sw = parseInt(ps[1], 10) || 1920;
        sh = parseInt(ps[2], 10) || 1080;
        privacy = ps[3] === '1';
        inputLock = ps[4] === '1';
      }
      return json(res, {
        ok: true,
        pcName: pcDisplayName,
        pcIp: getPcLanIp(),
        mac: getPrimaryPcMac(),
        screenW: sw,
        screenH: sh,
        privacy,
        inputLock,
        remoteUrl: remoteTunnel.getRemoteUrl() || '',
        remoteEdgeIp: (typeof remoteTunnel.getRemoteEdgeIp === 'function' ? remoteTunnel.getRemoteEdgeIp() : '') || ''
      });
    }

    if (p === '/api/pc-remote/privacy' && req.method === 'POST') {
      const body = await readJsonBody(req);
      let arg = 'status';
      if (body.toggle) arg = 'toggle';
      else if (typeof body.enabled === 'boolean') arg = body.enabled ? 'on' : 'off';
      const out = await sendPcRemoteCmd('PRIVACY|' + arg, 3500);
      const ok = !!(out && out.startsWith('OK|'));
      const enabled = ok ? out.split('|')[1] === '1' : false;
      return json(res, { ok, enabled });
    }

    if (p === '/api/pc-remote/input-lock' && req.method === 'POST') {
      const body = await readJsonBody(req);
      let arg = 'status';
      if (body.toggle) arg = 'toggle';
      else if (typeof body.enabled === 'boolean') arg = body.enabled ? 'on' : 'off';
      const out = await sendPcRemoteCmd('INPUTLOCK|' + arg, 3500);
      const ok = !!(out && out.startsWith('OK|'));
      const enabled = ok ? out.split('|')[1] === '1' : false;
      return json(res, { ok, enabled });
    }

    if (p === '/api/pc-remote/frame') {
      const w = Math.max(360, Math.min(1920, parseInt(urlObj.searchParams.get('w') || '880', 10) || 880));
      const q = Math.max(28, Math.min(94, parseInt(urlObj.searchParams.get('q') || '50', 10) || 50));
      const prev = sanitizePipeArg(urlObj.searchParams.get('prev') || '');
      const frameFile = path.join(CACHE_DIR, 'pc_remote_frame.jpg');
      const r = await sendPcRemoteCmd(`SCREEN|${sanitizePipeArg(frameFile)}|${w}|${q}|${prev}`, 4500);
      if (r && r.startsWith('SAME|')) {
        const ps = r.split('|');
        res.writeHead(204, {
          'X-Screen-W': String(parseInt(ps[1], 10) || 1920),
          'X-Screen-H': String(parseInt(ps[2], 10) || 1080),
          'X-Frame-Hash': ps[3] || prev,
          'Cache-Control': 'no-store'
        });
        res.end();
        return;
      }
      if (!r || !r.startsWith('OK|') || !fs.existsSync(frameFile)) {
        res.writeHead(503); res.end(); return;
      }
      const ps = r.split('|');
      const sw = parseInt(ps[1], 10) || 1920;
      const sh = parseInt(ps[2], 10) || 1080;
      const hash = ps[4] || '';
      const buf = await fsp.readFile(frameFile).catch(() => null);
      if (!buf || !buf.length) { res.writeHead(503); res.end(); return; }
      res.writeHead(200, {
        'Content-Type': 'image/jpeg',
        'Content-Length': buf.length,
        'X-Screen-W': String(sw),
        'X-Screen-H': String(sh),
        'X-Frame-Hash': hash,
        'Cache-Control': 'no-store'
      });
      res.end(buf);
      return;
    }

    if (p === '/api/pc-remote/input' && req.method === 'POST') {
      const body = await readJsonBody(req);
      return json(res, await execPcRemoteInputObj(body));
    }

    if (p === '/api/pc-remote/power' && req.method === 'POST') {
      const body = await readJsonBody(req);
      const mode = String(body.mode || '');
      const allowed = new Set(['lock', 'display_off', 'wake_screen', 'sleep', 'restart', 'shutdown']);
      if (!allowed.has(mode)) return json(res, { ok: false, error: 'Invalid power mode' }, 400);
      const out = await sendPcRemoteCmd('POWER|' + mode, 3000);
      return json(res, { ok: !!(out && out.startsWith('OK')) });
    }

    if (p === '/api/pc-remote/open' && req.method === 'POST') {
      const body = await readJsonBody(req);
      let target = String(body.target || '').trim();
      const presets = {
        chrome: 'chrome.exe',
        edge: 'msedge.exe',
        explorer: 'explorer.exe',
        notepad: 'notepad.exe',
        calc: 'calc.exe',
        taskmgr: 'taskmgr.exe',
        youtube: 'https://www.youtube.com',
        whatsapp: 'https://web.whatsapp.com'
      };
      if (presets[target.toLowerCase()]) target = presets[target.toLowerCase()];
      else if (target && !/^https?:\/\//i.test(target) && /\.[a-z]{2,}/i.test(target) && !target.includes(' ')) target = 'https://' + target;
      if (!target) return json(res, { ok: false, error: 'Missing target' }, 400);
      const out = await sendPcRemoteCmd('OPEN|' + Buffer.from(target, 'utf8').toString('base64'), 3000);
      return json(res, { ok: !!(out && out.startsWith('OK')) });
    }

    return json(res, { ok: false, error: 'Not found' }, 404);
  }

  // ==================== NATIVE ANTIGRAVITY MOBILE CHAT APIs (Local Brain Transcripts + UI Send) ====================
  if (p.startsWith('/api/pc-agy/')) {
    const tok = req.headers['x-talqa-token'] || urlObj.searchParams.get('token') || '';
    if (!isLocalRequest(req) && !safeTokenEqual(tok, companionState.token)) {
      return json(res, { ok: false, error: 'Unauthorized' }, 401);
    }

    if (p === '/api/pc-agy/conversations') {
      const convs = await agyListBrainConvs();
      let activeWinTitle = '';
      try {
        const wOut = await sendPcRemoteCmd('WINDOWS', 1500);
        if (wOut && wOut.startsWith('WINS|')) {
          for (const entry of wOut.slice(5).split(';')) {
            const ps = entry.split(',');
            if (ps.length >= 4) {
              const proc = Buffer.from(ps[2], 'base64').toString('utf8');
              if (proc.toLowerCase() === 'antigravity') {
                activeWinTitle = Buffer.from(ps[3], 'base64').toString('utf8');
                break;
              }
            }
          }
        }
      } catch (_) {}

      const result = [];
      for (let idx = 0; idx < convs.length && result.length < 20; idx++) {
        const c = convs[idx];
        let preview = '';
        let firstUser = '';
        let nextUser = '';
        let hasUser = false;
        let blob = '';
        const chunks = [agyReadHeadText(c.compactPath, 65536), agyReadTailText(c.compactPath, 49152)];
        for (const chunk of chunks) {
          blob += '\n' + chunk.slice(0, 12000);
          for (const ln of chunk.split('\n')) {
            if (!ln.trim()) continue;
            try {
              const obj = JSON.parse(ln);
              if (obj.source === 'USER_EXPLICIT' && obj.type === 'USER_INPUT' && obj.content) {
                const u = agyExtractUserText(obj.content);
                if (u) {
                  hasUser = true;
                  if (!firstUser) firstUser = u;
                  else if (!nextUser && !u.startsWith('سياق محوّل')) nextUser = u;
                  preview = u;
                }
              } else if (obj.source === 'MODEL' && obj.type === 'PLANNER_RESPONSE' && obj.content) {
                preview = agyCleanModelMarkdown(obj.content);
              }
            } catch (_) {}
          }
        }
        if (!hasUser) continue; // Skip subagent-only brain folders!
        const convDir = path.join(AGY_BRAIN_DIR, c.id);
        const appTag = agyDetectAppTag(blob + '\n' + firstUser + '\n' + preview, convDir);
        let rawTitle = (firstUser.startsWith('سياق محوّل') && nextUser) ? nextUser : firstUser;
        let title = (result.length === 0 && activeWinTitle) ? activeWinTitle : rawTitle.replace(/\s+/g, ' ').trim();
        if (title.length > 46) title = title.slice(0, 46) + '…';
        preview = preview
          .replace(/```[\s\S]*?```/g, ' ')
          .replace(/[`*_#>\[\]]/g, '')
          .replace(/\s+/g, ' ')
          .trim();
        if (preview.length > 95) preview = preview.slice(0, 95) + '…';
        result.push({
          id: c.id,
          title,
          appTag,
          preview,
          updatedAt: c.updatedAt,
          active: result.length === 0
        });
      }
      return json(res, { ok: true, conversations: result });
    }

    if (p === '/api/pc-agy/messages') {
      const convId = String(urlObj.searchParams.get('id') || '').trim();
      const limit = Math.max(5, Math.min(120, parseInt(urlObj.searchParams.get('limit') || '50', 10) || 50));
      const r = await agyReadMessages(convId, limit);
      if (!r.ok) return json(res, { ok: false, error: r.error || 'No Antigravity conversation found' }, 404);
      return json(res, r);
    }

    if (p === '/api/pc-agy/send' && req.method === 'POST') {
      const body = await readJsonBody(req);
      const text = String(body.text || '').trim();
      if (!text) return json(res, { ok: false, error: 'Empty message' }, 400);
      const out = await sendPcRemoteCmd('AGY_SEND|' + Buffer.from(text, 'utf8').toString('base64'), 5000);
      return json(res, {
        ok: !!(out && out.startsWith('OK')),
        error: out && out.startsWith('ERR|') ? out.slice(4) : ''
      });
    }

    if (p === '/api/pc-agy/send-image' && req.method === 'POST') {
      const buf = await readBody(req, 20 * 1024 * 1024);
      if (!buf || buf.length < 100) return json(res, { ok: false, error: 'Empty image' }, 400);
      const rawName = String(urlObj.searchParams.get('name') || 'photo.jpg').trim();
      const caption = String(urlObj.searchParams.get('caption') || '').trim();
      let ext = path.extname(rawName).toLowerCase();
      if (!['.jpg', '.jpeg', '.png', '.webp', '.bmp'].includes(ext)) ext = '.jpg';
      const imgDir = path.join(CACHE_DIR, 'agy_imgs');
      await fsp.mkdir(imgDir, { recursive: true });
      try {
        const old = await fsp.readdir(imgDir).catch(() => []);
        const cutoff = Date.now() - 30 * 60 * 1000;
        for (const f of old) {
          const fp = path.join(imgDir, f);
          const fst = await fsp.stat(fp).catch(() => null);
          if (fst && fst.mtimeMs < cutoff) fsp.unlink(fp).catch(() => {});
        }
      } catch (_) {}
      const imgPath = path.join(imgDir, 'img_' + Date.now() + ext);
      await fsp.writeFile(imgPath, buf);
      const cmd = 'AGY_SEND_IMG|' + Buffer.from(imgPath, 'utf8').toString('base64')
        + '|' + Buffer.from(caption, 'utf8').toString('base64');
      const out = await sendPcRemoteCmd(cmd, 8000);
      return json(res, {
        ok: !!(out && out.startsWith('OK')),
        error: out && out.startsWith('ERR|') ? out.slice(4) : ''
      });
    }

    if (p === '/api/pc-agy/action' && req.method === 'POST') {
      const body = await readJsonBody(req);
      const action = String(body.action || '').trim().toLowerCase();
      if (!['stop'].includes(action)) return json(res, { ok: false, error: 'Unknown action' }, 400);
      const out = await sendPcRemoteCmd('AGY_ACTION|' + action, 3000);
      return json(res, {
        ok: !!(out && out.startsWith('OK')),
        error: out && out.startsWith('ERR|') ? out.slice(4) : ''
      });
    }

    if (p === '/api/pc-agy/model-popup' && req.method === 'POST') {
      const out = await sendPcRemoteCmd('AGY_MODEL_POPUP', 6000);
      if (out && out.startsWith('POPUP|')) {
        const ps = out.split('|');
        if (ps.length >= 6) {
          return json(res, {
            ok: true,
            x: parseInt(ps[1], 10) || 0,
            y: parseInt(ps[2], 10) || 0,
            w: parseInt(ps[3], 10) || 460,
            h: parseInt(ps[4], 10) || 540,
            image: ps[5] || ''
          });
        }
      }
      return json(res, { ok: false, error: (out && out.startsWith('ERR|')) ? out.slice(4) : 'Popup capture failed' });
    }

    if (p === '/api/pc-agy/model-tap' && req.method === 'POST') {
      const body = await readJsonBody(req);
      const x = Math.round(Number(body.x) || 0);
      const y = Math.round(Number(body.y) || 0);
      const out = await sendPcRemoteCmd(`AGY_MODEL_TAP|${x}|${y}`, 6000);
      if (out && out.startsWith('POPUP|')) {
        const ps = out.split('|');
        if (ps.length >= 6) {
          return json(res, {
            ok: true,
            x: parseInt(ps[1], 10) || 0,
            y: parseInt(ps[2], 10) || 0,
            w: parseInt(ps[3], 10) || 460,
            h: parseInt(ps[4], 10) || 540,
            image: ps[5] || ''
          });
        }
      }
      return json(res, { ok: !!(out && out.startsWith('OK')), error: (out && out.startsWith('ERR|')) ? out.slice(4) : '' });
    }

    if (p === '/api/pc-agy/model-scroll' && req.method === 'POST') {
      const body = await readJsonBody(req);
      const x = Math.round(Number(body.x) || 0);
      const y = Math.round(Number(body.y) || 0);
      const delta = Math.round(Number(body.delta) || 0);
      const out = await sendPcRemoteCmd(`AGY_MODEL_SCROLL|${x}|${y}|${delta}`, 5000);
      if (out && out.startsWith('POPUP|')) {
        const ps = out.split('|');
        if (ps.length >= 6) {
          return json(res, {
            ok: true,
            x: parseInt(ps[1], 10) || 0,
            y: parseInt(ps[2], 10) || 0,
            w: parseInt(ps[3], 10) || 460,
            h: parseInt(ps[4], 10) || 540,
            image: ps[5] || ''
          });
        }
      }
      return json(res, { ok: false });
    }

    if (p === '/api/pc-agy/model-close' && req.method === 'POST') {
      const out = await sendPcRemoteCmd('AGY_MODEL_CLOSE', 3000);
      return json(res, { ok: !!(out && out.startsWith('OK')) });
    }

    return json(res, { ok: false, error: 'Not found' }, 404);
  }

  // ==================== PC FILE BROWSER APIs (Mobile "My PC" Twin over LAN & 4G Cloud) ====================
  if (p.startsWith('/api/pc-files/')) {
    const tok = req.headers['x-talqa-token'] || urlObj.searchParams.get('token') || '';
    if (!isLocalRequest(req) && !safeTokenEqual(tok, companionState.token)) {
      return json(res, { ok: false, error: 'Unauthorized' }, 401);
    }

    const isSkippedPcEntry = (name) => !name || name === '$RECYCLE.BIN' || name === 'System Volume Information' || name === 'pagefile.sys' || name === 'hiberfil.sys' || name === 'swapfile.sys';

    const safeCountDirAsync = async (dirPath) => {
      try {
        const names = await fsp.readdir(dirPath);
        let cnt = 0;
        for (const nm of names) {
          if (!isSkippedPcEntry(nm)) cnt++;
        }
        return cnt;
      } catch (_) { return -1; }
    };

    const getMimeForExt = (ext) => {
      const m = {
        '.jpg': 'image/jpeg', '.jpeg': 'image/jpeg', '.png': 'image/png', '.webp': 'image/webp', '.gif': 'image/gif', '.bmp': 'image/bmp',
        '.mp4': 'video/mp4', '.mkv': 'video/x-matroska', '.mov': 'video/quicktime', '.webm': 'video/webm', '.avi': 'video/x-msvideo',
        '.mp3': 'audio/mpeg', '.wav': 'audio/wav', '.m4a': 'audio/mp4', '.ogg': 'audio/ogg', '.flac': 'audio/flac',
        '.pdf': 'application/pdf', '.txt': 'text/plain; charset=utf-8', '.json': 'application/json', '.xml': 'application/xml',
        '.zip': 'application/zip', '.apk': 'application/vnd.android.package-archive'
      };
      return m[ext.toLowerCase()] || 'application/octet-stream';
    };

    if (p === '/api/pc-files/roots') {
      const home = os.homedir();
      const quickDefs = [
        { id: 'desktop', name: 'Desktop', icon: 'display', path: path.join(home, 'Desktop') },
        { id: 'downloads', name: 'Downloads', icon: 'download', path: path.join(home, 'Downloads') },
        { id: 'documents', name: 'Documents', icon: 'doc', path: path.join(home, 'Documents') },
        { id: 'pictures', name: 'Pictures', icon: 'image', path: path.join(home, 'Pictures') },
        { id: 'videos', name: 'Videos', icon: 'video', path: path.join(home, 'Videos') },
        { id: 'music', name: 'Music', icon: 'music', path: path.join(home, 'Music') }
      ];
      const quick = [];
      for (const q of quickDefs) {
        if (fs.existsSync(q.path)) {
          quick.push({ id: q.id, name: q.name, icon: q.icon, path: q.path, count: await safeCountDirAsync(q.path) });
        }
      }
      const drives = [];
      for (let c = 67; c <= 90; c++) {
        const letter = String.fromCharCode(c);
        const rootPath = `${letter}:\\`;
        try {
          if (!fs.existsSync(rootPath)) continue;
          let total = 0, free = 0;
          if (typeof fs.statfsSync === 'function') {
            const st = fs.statfsSync(rootPath);
            total = Number(st.blocks || 0) * Number(st.bsize || 0);
            free = Number(st.bavail || st.bfree || 0) * Number(st.bsize || 0);
          }
          drives.push({
            letter,
            name: letter === 'C' ? `Local Disk (${letter}:)` : `Drive (${letter}:)`,
            path: rootPath,
            total,
            free,
            used: Math.max(0, total - free)
          });
        } catch (_) {}
      }
      return json(res, { ok: true, pcName: os.hostname(), home, quick, drives });
    }

    if (p === '/api/pc-files/list') {
      let dirPath = String(urlObj.searchParams.get('path') || '').trim();
      if (!dirPath) dirPath = path.join(os.homedir(), 'Desktop');
      const resolved = path.resolve(dirPath);
      try {
        const stat = await fsp.stat(resolved);
        if (!stat.isDirectory()) return json(res, { ok: false, error: 'Not a directory' }, 400);
        const raw = await fsp.readdir(resolved, { withFileTypes: true });
        const items = [];
        const maxItems = 600;
        let idx = 0;
        const dirToCount = [];
        for (const ent of raw) {
          if (idx >= maxItems) break;
          const name = ent.name;
          if (isSkippedPcEntry(name)) continue;
          const full = path.join(resolved, name);
          let st = null;
          try { st = await fsp.stat(full); } catch (_) { continue; }
          const isDir = st.isDirectory();
          const ext = isDir ? '' : path.extname(name).toLowerCase();
          const item = {
            name,
            path: full,
            isDir,
            size: isDir ? 0 : (st.size || 0),
            mtime: Math.round(st.mtimeMs || 0),
            ext,
            itemCount: -1
          };
          if (isDir && idx < 300) dirToCount.push(item);
          items.push(item);
          idx++;
        }
        if (dirToCount.length > 0) {
          let cIdx = 0;
          const countWorkers = Array.from({ length: Math.min(12, dirToCount.length) }, async () => {
            while (cIdx < dirToCount.length) {
              const it = dirToCount[cIdx++];
              it.itemCount = await safeCountDirAsync(it.path);
            }
          });
          await Promise.all(countWorkers);
        }
        items.sort((a, b) => {
          if (a.isDir !== b.isDir) return a.isDir ? -1 : 1;
          return a.name.localeCompare(b.name, undefined, { numeric: true, sensitivity: 'base' });
        });
        const parent = path.dirname(resolved);
        return json(res, {
          ok: true,
          path: resolved,
          parent: parent !== resolved ? parent : '',
          totalCount: items.length,
          items
        });
      } catch (err) {
        return json(res, { ok: false, error: (err && err.message) || 'Cannot read folder' }, 400);
      }
    }

    if (p === '/api/pc-files/download' || p === '/api/pc-files/thumb') {
      const filePath = String(urlObj.searchParams.get('path') || '').trim();
      if (!filePath) return json(res, { ok: false, error: 'Missing path' }, 400);
      const resolved = path.resolve(filePath);
      try {
        const st = await fsp.stat(resolved);
        if (!st.isFile()) return json(res, { ok: false, error: 'Not a file' }, 404);
        const ext = path.extname(resolved).toLowerCase();
        if (p === '/api/pc-files/thumb' && ['.jpg', '.jpeg', '.png', '.bmp', '.gif', '.webp'].includes(ext)) {
          const maxPx = Math.max(64, Math.min(1280, parseInt(urlObj.searchParams.get('w') || '220', 10) || 220));
          const thumbResp = await sendPcRemoteCmd('PC_THUMB|' + Buffer.from(resolved, 'utf8').toString('base64') + '|' + maxPx, 5000);
          if (thumbResp && thumbResp.startsWith('THUMB|')) {
            const jpgBuf = Buffer.from(thumbResp.slice(6), 'base64');
            if (jpgBuf.length > 0) {
              res.writeHead(200, {
                'Content-Type': 'image/jpeg',
                'Content-Length': jpgBuf.length,
                'Cache-Control': 'public, max-age=600'
              });
              res.end(jpgBuf);
              return;
            }
          }
        }
        if (p === '/api/pc-files/thumb' && st.size > 6 * 1024 * 1024) {
          return json(res, { ok: false, error: 'Image too large for direct thumb' }, 413);
        }
        const mime = getMimeForExt(ext);
        const disp = contentDispositionHeader(path.basename(resolved)).replace(/^attachment;/, 'inline;');
        const cacheHdr = p === '/api/pc-files/thumb' ? 'public, max-age=300' : 'no-store';
        if (req.method === 'HEAD') {
          res.writeHead(200, {
            'Content-Type': mime,
            'Content-Length': st.size,
            'Accept-Ranges': 'bytes',
            'Content-Disposition': disp,
            'Cache-Control': cacheHdr
          });
          res.end();
          return;
        }
        const rangeHdr = String(req.headers.range || '').trim();
        if (p === '/api/pc-files/download' && rangeHdr.startsWith('bytes=') && st.size > 0) {
          const spec = rangeHdr.slice(6).split(',')[0].trim();
          const dash = spec.indexOf('-');
          if (dash >= 0) {
            const left = spec.slice(0, dash).trim();
            const right = spec.slice(dash + 1).trim();
            let start = 0;
            let end = st.size - 1;
            let valid = false;
            if (!left && right) {
              const suf = parseInt(right, 10);
              if (suf > 0) { start = Math.max(0, st.size - suf); valid = true; }
            } else if (left) {
              start = parseInt(left, 10);
              end = right ? Math.min(st.size - 1, parseInt(right, 10)) : (st.size - 1);
              if (!Number.isNaN(start) && !Number.isNaN(end) && start >= 0 && start < st.size && end >= start) {
                valid = true;
              }
            }
            if (!valid) {
              res.writeHead(416, { 'Content-Range': `bytes */${st.size}`, 'Content-Length': 0 });
              res.end();
              return;
            }
            const chunkLen = (end - start) + 1;
            res.writeHead(206, {
              'Content-Type': mime,
              'Content-Length': chunkLen,
              'Content-Range': `bytes ${start}-${end}/${st.size}`,
              'Accept-Ranges': 'bytes',
              'Content-Disposition': disp,
              'Cache-Control': 'no-store'
            });
            const rs = fs.createReadStream(resolved, { start, end, highWaterMark: 256 * 1024 });
            rs.on('error', () => { try { if (!res.writableEnded) res.end(); } catch (_) {} });
            res.on('close', () => { try { rs.destroy(); } catch (_) {} });
            rs.pipe(res);
            return;
          }
        }
        res.writeHead(200, {
          'Content-Type': mime,
          'Content-Length': st.size,
          'Accept-Ranges': 'bytes',
          'Content-Disposition': disp,
          'Cache-Control': cacheHdr
        });
        safeStreamFile(res, resolved);
        return;
      } catch (err) {
        return json(res, { ok: false, error: 'File not found' }, 404);
      }
    }

    if (p === '/api/pc-files/upload' && req.method === 'POST') {
      let targetDir = String(urlObj.searchParams.get('dir') || '').trim();
      if (!targetDir) targetDir = path.join(os.homedir(), 'Desktop', 'TalqaPhone');
      let rawName = String(urlObj.searchParams.get('name') || 'file_' + Date.now()).trim();
      rawName = path.basename(rawName).replace(/[<>:"/\\|?*\x00-\x1f]/g, '_');
      if (!rawName) rawName = 'file_' + Date.now();
      const resolvedDir = path.resolve(targetDir);
      await fsp.mkdir(resolvedDir, { recursive: true });
      let dest = path.join(resolvedDir, rawName);
      if (fs.existsSync(dest)) {
        const ext = path.extname(rawName);
        const stem = path.basename(rawName, ext);
        dest = path.join(resolvedDir, `${stem}_${Date.now()}${ext}`);
      }
      let abortedUp = false;
      await new Promise((resolve, reject) => {
        const ws = fs.createWriteStream(dest);
        req.on('aborted', () => { abortedUp = true; try { ws.destroy(); } catch (_) {} reject(new Error('Upload aborted')); });
        req.on('close', () => { if (!req.complete && !abortedUp) { abortedUp = true; try { ws.destroy(); } catch (_) {} reject(new Error('Upload closed')); } });
        req.pipe(ws);
        ws.on('finish', resolve);
        ws.on('error', reject);
        req.on('error', reject);
      }).catch((err) => { try { fs.unlinkSync(dest); } catch (_) {} throw err; });
      const st = await fsp.stat(dest).catch(() => null);
      return json(res, { ok: true, path: dest, name: path.basename(dest), size: st ? st.size : 0 });
    }

    if (p === '/api/pc-files/upload-chunk' && req.method === 'POST') {
      const upId = String(urlObj.searchParams.get('id') || '').trim();
      if (!/^[a-zA-Z0-9_-]{4,64}$/.test(upId)) return json(res, { ok: false, error: 'Invalid upload id' }, 400);
      let targetDir = String(urlObj.searchParams.get('dir') || '').trim();
      if (!targetDir) targetDir = path.join(os.homedir(), 'Desktop', 'TalqaPhone');
      const offset = parseInt(urlObj.searchParams.get('offset') || '0', 10);
      if (Number.isNaN(offset) || offset < 0 || offset > 16 * 1024 * 1024 * 1024) return json(res, { ok: false, error: 'Invalid offset' }, 400);
      const resolvedDir = path.resolve(targetDir);
      await fsp.mkdir(resolvedDir, { recursive: true });
      const partPath = path.join(resolvedDir, `.talqa_pc_up_${upId}.part`);
      if (!global.__talqaPcUpInit) global.__talqaPcUpInit = new Map();
      let initP = global.__talqaPcUpInit.get(partPath);
      if (!initP) {
        initP = (async () => {
          if (!fs.existsSync(partPath)) {
            const fhInit = await fsp.open(partPath, 'a');
            await fhInit.close();
          }
        })();
        global.__talqaPcUpInit.set(partPath, initP);
      }
      await initP;
      const bodyBuf = await readBody(req, 8 * 1024 * 1024);
      const fh = await fsp.open(partPath, 'r+');
      try {
        if (bodyBuf.length > 0) {
          await fh.write(bodyBuf, 0, bodyBuf.length, offset);
        }
      } finally {
        await fh.close();
      }
      return json(res, { ok: true, offset, written: bodyBuf.length });
    }

    if (p === '/api/pc-files/upload-commit' && req.method === 'POST') {
      const upId = String(urlObj.searchParams.get('id') || '').trim();
      if (!/^[a-zA-Z0-9_-]{4,64}$/.test(upId)) return json(res, { ok: false, error: 'Invalid upload id' }, 400);
      let targetDir = String(urlObj.searchParams.get('dir') || '').trim();
      if (!targetDir) targetDir = path.join(os.homedir(), 'Desktop', 'TalqaPhone');
      let rawName = String(urlObj.searchParams.get('name') || 'file_' + Date.now()).trim();
      rawName = path.basename(rawName).replace(/[<>:"/\\|?*\x00-\x1f]/g, '_');
      if (!rawName) rawName = 'file_' + Date.now();
      const total = parseInt(urlObj.searchParams.get('total') || '0', 10) || 0;
      const resolvedDir = path.resolve(targetDir);
      const partPath = path.join(resolvedDir, `.talqa_pc_up_${upId}.part`);
      if (global.__talqaPcUpInit) global.__talqaPcUpInit.delete(partPath);
      const st = await fsp.stat(partPath).catch(() => null);
      if (!st || (total > 0 && st.size !== total)) {
        return json(res, { ok: false, error: 'Incomplete upload' }, 400);
      }
      let dest = path.join(resolvedDir, rawName);
      if (fs.existsSync(dest)) {
        const ext = path.extname(rawName);
        const stem = path.basename(rawName, ext);
        dest = path.join(resolvedDir, `${stem}_${Date.now()}${ext}`);
      }
      await fsp.rename(partPath, dest);
      return json(res, { ok: true, path: dest, name: path.basename(dest), size: st.size });
    }

    if (p === '/api/pc-files/upload-abort' && req.method === 'POST') {
      const upId = String(urlObj.searchParams.get('id') || '').trim();
      if (/^[a-zA-Z0-9_-]{4,64}$/.test(upId)) {
        let targetDir = String(urlObj.searchParams.get('dir') || '').trim();
        if (!targetDir) targetDir = path.join(os.homedir(), 'Desktop', 'TalqaPhone');
        const partPath = path.join(path.resolve(targetDir), `.talqa_pc_up_${upId}.part`);
        if (global.__talqaPcUpInit) global.__talqaPcUpInit.delete(partPath);
        try { await fsp.unlink(partPath); } catch (_) {}
      }
      return json(res, { ok: true });
    }

    if (p === '/api/pc-files/mkdir' && req.method === 'POST') {
      const body = await readJsonBody(req);
      const dir = String(body.dir || '').trim();
      const name = String(body.name || '').trim().replace(/[<>:"/\\|?*\x00-\x1f]/g, '_');
      if (!dir || !name) return json(res, { ok: false, error: 'Missing dir/name' }, 400);
      const target = path.join(path.resolve(dir), name);
      await fsp.mkdir(target, { recursive: true });
      return json(res, { ok: true, path: target });
    }

    if (p === '/api/pc-files/delete' && req.method === 'POST') {
      const body = await readJsonBody(req);
      const target = String(body.path || '').trim();
      if (!target) return json(res, { ok: false, error: 'Missing path' }, 400);
      const resolved = path.resolve(target);
      if (isProtectedPcDeletePath(resolved)) {
        return json(res, { ok: false, error: 'Protected system path' }, 403);
      }
      await fsp.rm(resolved, { recursive: true, force: true });
      return json(res, { ok: true });
    }

    if (p === '/api/pc-files/open' && req.method === 'POST') {
      const body = await readJsonBody(req);
      const target = String(body.path || '').trim();
      if (!target) return json(res, { ok: false, error: 'Missing path' }, 400);
      const out = await sendPcRemoteCmd('OPEN|' + Buffer.from(path.resolve(target), 'utf8').toString('base64'), 3000);
      return json(res, { ok: !!(out && out.startsWith('OK')) });
    }

    const pcWinIconCache = global.__talqaPcWinIconCache || (global.__talqaPcWinIconCache = new Map());

    if (p === '/api/pc-files/windows') {
      const out = await sendPcRemoteCmd('WINDOWS', 4000);
      const windows = [];
      if (out && out.startsWith('WINS|')) {
        const raw = out.slice(5);
        if (raw) {
          for (const entry of raw.split(';')) {
            const ps = entry.split(',');
            if (ps.length < 6) continue;
            const hwnd = ps[0];
            const pid = parseInt(ps[1], 10) || 0;
            const proc = ps[2] ? Buffer.from(ps[2], 'base64').toString('utf8') : '';
            const title = ps[3] ? Buffer.from(ps[3], 'base64').toString('utf8') : '';
            const active = ps[4] === '1';
            const minimized = ps[5] === '1';
            const tabIdx = (ps.length >= 7 && ps[6] !== '') ? parseInt(ps[6], 10) : -1;
            if (title) windows.push({ hwnd, pid, proc, title, active, minimized, tabIdx: isNaN(tabIdx) ? -1 : tabIdx });
          }
        }
      }
      return json(res, { ok: true, windows });
    }

    if (p === '/api/pc-files/win-icon') {
      const pid = parseInt(urlObj.searchParams.get('pid') || '0', 10) || 0;
      const proc = String(urlObj.searchParams.get('proc') || '').replace(/[^a-zA-Z0-9._ -]/g, '').trim().slice(0, 80);
      const key = (proc || String(pid)).toLowerCase();
      if (!key) {
        res.writeHead(404);
        return res.end();
      }
      const cached = pcWinIconCache.get(key);
      if (cached) {
        if (cached.buf) {
          res.writeHead(200, { 'Content-Type': 'image/png', 'Cache-Control': 'public, max-age=3600' });
          return res.end(cached.buf);
        }
        if (Date.now() - cached.ts < 5 * 60 * 1000) {
          res.writeHead(404);
          return res.end();
        }
      }
      const safeProc = proc.replace(/'/g, "''");
      const psScript = [
        `$exe = $null`,
        pid > 0 ? `try { $exe = (Get-Process -Id ${pid} -ErrorAction SilentlyContinue).Path } catch {}` : '',
        pid > 0 ? `if (-not $exe) { try { $exe = (Get-CimInstance Win32_Process -Filter "ProcessId=${pid}" -ErrorAction SilentlyContinue).ExecutablePath } catch {} }` : '',
        safeProc ? `if (-not $exe) { try { $exe = (Get-Process -Name '${safeProc}' -ErrorAction SilentlyContinue | Select-Object -First 1).Path } catch {} }` : '',
        `if ($exe -and (Test-Path -LiteralPath $exe)) {`,
        `  Add-Type -AssemblyName System.Drawing`,
        `  $cs = @'`,
        `using System;`,
        `using System.Drawing;`,
        `using System.Runtime.InteropServices;`,
        `public class HiIcon {`,
        `  [DllImport("user32.dll", CharSet = CharSet.Unicode)]`,
        `  public static extern uint PrivateExtractIcons(string f, int idx, int cx, int cy, IntPtr[] ph, uint[] pid, uint n, uint fl);`,
        `  [DllImport("user32.dll")]`,
        `  public static extern bool DestroyIcon(IntPtr h);`,
        `  public static Bitmap Get(string path, int sz) {`,
        `    IntPtr[] ph = new IntPtr[1]; uint[] pid = new uint[1];`,
        `    uint n = PrivateExtractIcons(path, 0, sz, sz, ph, pid, 1, 0);`,
        `    if (n > 0 && ph[0] != IntPtr.Zero) {`,
        `      try { using (var ic = Icon.FromHandle(ph[0])) { return ic.ToBitmap(); } }`,
        `      finally { DestroyIcon(ph[0]); }`,
        `    }`,
        `    return null;`,
        `  }`,
        `}`,
        `'@`,
        `  try { Add-Type -TypeDefinition $cs -ReferencedAssemblies System.Drawing } catch {}`,
        `  $bmp = $null`,
        `  try { $bmp = [HiIcon]::Get($exe, 128) } catch {}`,
        `  if (-not $bmp) {`,
        `    $ic = [System.Drawing.Icon]::ExtractAssociatedIcon($exe)`,
        `    if ($ic) { $bmp = $ic.ToBitmap(); $ic.Dispose() }`,
        `  }`,
        `  if ($bmp) {`,
        `    $ms = New-Object System.IO.MemoryStream`,
        `    $bmp.Save($ms, [System.Drawing.Imaging.ImageFormat]::Png)`,
        `    [Convert]::ToBase64String($ms.ToArray())`,
        `    $ms.Dispose(); $bmp.Dispose()`,
        `  }`,
        `}`
      ].filter(Boolean).join('\n');
      if ((global.__talqaWinIconActive || 0) >= 2) {
        res.writeHead(429);
        return res.end();
      }
      global.__talqaWinIconActive = (global.__talqaWinIconActive || 0) + 1;
      const enc = Buffer.from(psScript, 'utf16le').toString('base64');
      const b64 = await new Promise(resolve => {
        execFile('powershell.exe', ['-NoProfile', '-NonInteractive', '-EncodedCommand', enc],
          { timeout: 6000, windowsHide: true, maxBuffer: 2 * 1024 * 1024 },
          (err, stdout) => resolve(err ? '' : String(stdout || '').trim()));
      }).finally(() => {
        global.__talqaWinIconActive = Math.max(0, (global.__talqaWinIconActive || 1) - 1);
      });
      const setIconCache = (val) => {
        if (pcWinIconCache.size >= 128) {
          const oldest = pcWinIconCache.keys().next().value;
          if (oldest !== undefined) pcWinIconCache.delete(oldest);
        }
        pcWinIconCache.set(key, val);
      };
      const buf = b64 ? Buffer.from(b64, 'base64') : null;
      if (buf && buf.length > 32) {
        setIconCache({ buf, ts: Date.now() });
        res.writeHead(200, { 'Content-Type': 'image/png', 'Cache-Control': 'public, max-age=3600' });
        return res.end(buf);
      }
      setIconCache({ buf: null, ts: Date.now() });
      res.writeHead(404);
      return res.end();
    }

    if (p === '/api/pc-files/window-action' && req.method === 'POST') {
      const body = await readJsonBody(req);
      const hwnd = String(body.hwnd || '').trim();
      const action = String(body.action || '').trim().toLowerCase();
      const tabIdx = (typeof body.tabIdx === 'number' && Number.isInteger(body.tabIdx) && body.tabIdx >= 0) ? body.tabIdx : -1;
      if (!/^-?\d+$/.test(hwnd) || !['focus', 'close', 'min', 'max'].includes(action)) {
        return json(res, { ok: false, error: 'Invalid hwnd or action' }, 400);
      }
      const cmd = tabIdx >= 0 ? `WIN_ACT|${hwnd}|${action}|${tabIdx}` : `WIN_ACT|${hwnd}|${action}`;
      const out = await sendPcRemoteCmd(cmd, 3500);
      return json(res, { ok: !!(out && out.startsWith('OK')) });
    }

    if (p === '/api/pc-files/apps') {
      const apps = [
        { id: 'antigravity', name: 'Antigravity', target: 'antigravity', icon: 'cpu', isShortcut: false },
        { id: 'chrome', name: 'Chrome', target: 'chrome', icon: 'globe', isShortcut: false },
        { id: 'youtube', name: 'YouTube', target: 'youtube', icon: 'play_rect', isShortcut: false },
        { id: 'whatsapp', name: 'WhatsApp', target: 'whatsapp', icon: 'chat', isShortcut: false },
        { id: 'explorer', name: 'Files', target: 'explorer', icon: 'folder', isShortcut: false },
        { id: 'notepad', name: 'Notepad', target: 'notepad', icon: 'doc', isShortcut: false },
        { id: 'taskmgr', name: 'Tasks', target: 'taskmgr', icon: 'cpu', isShortcut: false },
        { id: 'calc', name: 'Calc', target: 'calc', icon: 'calc', isShortcut: false }
      ];
      const seen = new Set(apps.map(a => a.name.toLowerCase()));
      const desktopDirs = [path.join(os.homedir(), 'Desktop'), 'C:\\Users\\Public\\Desktop'];
      let added = 0;
      for (const dir of desktopDirs) {
        if (!fs.existsSync(dir)) continue;
        let ents = [];
        try { ents = await fsp.readdir(dir, { withFileTypes: true }); } catch (_) { continue; }
        for (const ent of ents) {
          if (added >= 24) break;
          if (!ent.isFile()) continue;
          const nm = ent.name;
          if (!nm || nm.toLowerCase() === 'desktop.ini') continue;
          const ext = path.extname(nm).toLowerCase();
          if (ext !== '.lnk' && ext !== '.url') continue;
          const stem = path.basename(nm, ext).trim();
          if (!stem || seen.has(stem.toLowerCase())) continue;
          seen.add(stem.toLowerCase());
          apps.push({
            id: 'lnk_' + added,
            name: stem,
            target: path.join(dir, nm),
            icon: 'apps',
            isShortcut: true
          });
          added++;
        }
      }
      return json(res, { ok: true, apps });
    }

    return json(res, { ok: false, error: 'Not found' }, 404);
  }

  if (p === '/api/companion-pair' && req.method === 'POST') {
    await conn.handlePair(req, res, readJsonBody);
    return;
  }

  if (p === '/api/companion-unpair' && req.method === 'POST') {
    lastSyncedClipText = '';
    await conn.handleUnpair(req, res, isLocalRequest(req));
    return;
  }

  if (p === '/api/reconnect' && req.method === 'POST') {
    const st = await conn.forceReconnect();
    json(res, Object.assign({ ok: true }, st, { autoSyncScreenshots, lastSeenScreenshot }));
    return;
  }

  if (p === '/api/phone-clip-text' && req.method === 'POST') {
    const tok = req.headers['x-talqa-token'] || '';
    if (!safeTokenEqual(tok, companionState.token)) {
      res.writeHead(401); res.end(); return;
    }
    try {
      const body = await readJsonBody(req);
      const txt = typeof body.text === 'string' ? body.text : '';
      if (txt && txt.length <= 65536) {
        lastSyncedClipText = txt;
        lastSyncedImgHash = '';
        saveLastClipState();
        recordClipHistory(txt, 'phone');
        await setPcClipboardText(txt);
      }
      json(res, { ok: true });
    } catch (e) {
      json(res, { ok: false, error: e.message });
    }
    return;
  }

  if (p === '/api/phone-notif' && req.method === 'POST') {
    const tok = req.headers['x-talqa-token'] || '';
    if (!safeTokenEqual(tok, companionState.token)) {
      res.writeHead(401); res.end(); return;
    }
    try {
      const body = await readJsonBody(req);
      const ev = body.event || 'posted';
      const n = body.notif || {};
      if (ev === 'removed' && n.key) {
        liveNotifMap.delete(n.key);
        broadcastSse('notification', { event: 'removed', key: n.key });
      } else if (n.key) {
        liveNotifMap.set(n.key, n);
        if (liveNotifMap.size > 60) {
          const firstKey = liveNotifMap.keys().next().value;
          if (firstKey) liveNotifMap.delete(firstKey);
        }
        broadcastSse('notification', { event: 'posted', notif: n });
      }
      json(res, { ok: true });
    } catch (e) {
      json(res, { ok: false, error: e.message });
    }
    return;
  }

  if (p === '/api/notifications') {
    const comp = await getCompanion();
    if (!comp) return json(res, { ok: false, enabled: false, items: Array.from(liveNotifMap.values()) });
    const r = await companionJson('GET', '/notifications', null, 5000);
    if (r && r.ok) {
      const items = Array.isArray(r.items) ? r.items : [];
      liveNotifMap.clear();
      for (const it of items) { if (it && it.key) liveNotifMap.set(it.key, it); }
      items.sort((a, b) => (Number(b.time) || 0) - (Number(a.time) || 0));
      return json(res, { ok: true, enabled: !!r.enabled, items });
    }
    return json(res, { ok: false, enabled: false, items: Array.from(liveNotifMap.values()) });
  }

  if (p === '/api/notif-reply' && req.method === 'POST') {
    const body = await readJsonBody(req);
    const comp = await getCompanion();
    if (!comp) return json(res, { ok: false, error: 'Phone offline' });
    const r = await companionJson('POST', '/notif-reply', { key: body.key || '', text: body.text || '' }, 8000);
    return json(res, r || { ok: false, error: 'Reply failed' });
  }

  if (p === '/api/notif-dismiss' && req.method === 'POST') {
    const body = await readJsonBody(req);
    if (body.key) liveNotifMap.delete(body.key);
    const comp = await getCompanion();
    if (!comp) return json(res, { ok: true });
    const r = await companionJson('POST', '/notif-dismiss', { key: body.key || '' }, 5000);
    return json(res, r || { ok: true });
  }

  if (p === '/api/notif-clear-all' && req.method === 'POST') {
    liveNotifMap.clear();
    const comp = await getCompanion();
    if (!comp) return json(res, { ok: true });
    const r = await companionJson('POST', '/notif-clear-all', {}, 5000);
    return json(res, r || { ok: true });
  }

  if (p === '/api/notif-open-settings' && req.method === 'POST') {
    const comp = await getCompanion();
    if (!comp) return json(res, { ok: false, error: 'Phone offline' });
    const r = await companionJson('POST', '/notif-open-settings', {}, 5000);
    return json(res, r || { ok: false });
  }

  if (p === '/api/phone-control' && req.method === 'POST') {
    const body = await readJsonBody(req);
    const action = String(body.action || '');
    const comp = await getCompanion();
    if (comp) {
      const r = await companionJson('POST', '/phone-control', { action }, 5000);
      if (r && r.ok) {
        if (global._devInfoCache && global._devInfoCache.data) {
          global._devInfoCache.data.ringing = !!r.ringing;
          if (typeof r.mediaPlaying === 'boolean') global._devInfoCache.data.mediaPlaying = r.mediaPlaying;
          if (typeof r.mediaTitle === 'string') global._devInfoCache.data.mediaTitle = r.mediaTitle;
          if (typeof r.mediaArtist === 'string') global._devInfoCache.data.mediaArtist = r.mediaArtist;
          if (typeof r.mediaApp === 'string') global._devInfoCache.data.mediaApp = r.mediaApp;
          if (typeof r.volumePct === 'number') global._devInfoCache.data.volumePct = r.volumePct;
        }
        return json(res, r);
      }
    }
    const serial = await getActiveSerial();
    if (serial) {
      const keyMap = { media_play_pause: 85, media_next: 87, media_prev: 88, vol_up: 24, vol_down: 25, vol_mute: 164 };
      if (keyMap[action]) {
        await runAdb(['-s', serial, 'shell', 'input', 'keyevent', String(keyMap[action])], 4000);
        return json(res, { ok: true });
      }
    }
    return json(res, { ok: false, error: 'Phone offline' });
  }

  if (p === '/api/clip-history') {
    return json(res, { ok: true, items: clipHistory });
  }

  if (p === '/api/clip-send' && req.method === 'POST') {
    const body = await readJsonBody(req);
    const text = String(body.text || '').trim();
    const target = body.target || 'both';
    if (!text) return json(res, { ok: false, error: 'Empty text' });
    if (target === 'pc' || target === 'both') {
      lastSyncedClipText = text;
      await setPcClipboardText(text);
    }
    if (target === 'phone' || target === 'both') {
    const comp = await getCompanion();
      if (comp) {
        await companionJson('POST', '/clip-text', { text }, 4000);
      }
    }
    recordClipHistory(text, 'pc');
    return json(res, { ok: true });
  }

  if (p === '/api/clip-clear' && req.method === 'POST') {
    const body = await readJsonBody(req);
    if (body.id) {
      clipHistory = clipHistory.filter(x => x.id !== body.id);
    } else {
      clipHistory = [];
    }
    saveClipHistory();
    return json(res, { ok: true, items: clipHistory });
  }

  if (p === '/api/open-url' && req.method === 'POST') {
    const body = await readJsonBody(req);
    let url = String(body.url || '').trim();
    if (!url) return json(res, { ok: false, error: 'Missing URL' });
    if (!/^https?:\/\/|^tel:|^mailto:/i.test(url)) url = 'https://' + url;
    recordClipHistory(url, 'pc');
    const comp = await getCompanion();
    if (comp) {
      const r = await companionJson('POST', '/open-url', { url }, 5000);
      if (r && r.ok) return json(res, { ok: true });
    }
    const serial = await getActiveSerial();
    if (serial) {
      const ar = await runAdb(['-s', serial, 'shell', 'am', 'start', '-a', 'android.intent.action.VIEW', '-d', shQuote(url)], 5000);
      if (ar && ar.ok) return json(res, { ok: true });
    }
    return json(res, { ok: false, error: 'Phone offline' });
  }

  if (p === '/api/autobackup' && req.method === 'GET') {
    return json(res, getAutoBackupSnapshot());
  }

  if (p === '/api/autobackup' && req.method === 'POST') {
    const body = await readJsonBody(req);
    const wasEnabled = !!autoBackupPrefs.enabled;
    if (typeof body.enabled === 'boolean') {
      autoBackupPrefs.enabled = body.enabled;
      if (body.enabled && !wasEnabled && (!autoBackupPrefs.sinceTs || body.resetSince)) {
        autoBackupPrefs.sinceTs = Date.now();
      }
    }
    if (typeof body.includeVideos === 'boolean') autoBackupPrefs.includeVideos = body.includeVideos;
    if (typeof body.newOnly === 'boolean') {
      autoBackupPrefs.newOnly = body.newOnly;
      if (body.newOnly && !autoBackupPrefs.sinceTs) autoBackupPrefs.sinceTs = Date.now();
    }
    if (typeof body.folder === 'string') {
      const nextFolder = body.folder.trim();
      if (nextFolder && nextFolder !== autoBackupPrefs.folder) {
        autoBackupPrefs.sinceTs = Date.now();
      }
      autoBackupPrefs.folder = nextFolder;
    }
    if (body.resetHistory) {
      autoBackupPrefs.backedUp = {};
      autoBackupPrefs.totalBackedUp = 0;
      autoBackupPrefs.sinceTs = Date.now();
    }
    saveAutoBackupPrefs();
    if (body.runNow || (body.enabled && autoBackupPrefs.folder)) {
      runAutoBackupCycle(!!body.runNow, !!body.includeOld).catch(() => {});
    }
    return json(res, getAutoBackupSnapshot());
  }

  if (p === '/api/ffmpeg-status') {
    const exe = findFfmpegExe();
    return json(res, { ok: true, available: !!exe, path: exe || '' });
  }

  if (p === '/api/video-process' && req.method === 'POST') {
    const body = await readJsonBody(req);
    const remotePath = normalizeSdPath(body.path || '');
    if (!remotePath) return json(res, { ok: false, error: 'Invalid video path' });
    const exe = findFfmpegExe();
    if (!exe) return json(res, { ok: false, error: 'FFmpeg غير مثبت على هذا الجهاز' });

    const preset = String(body.preset || 'whatsapp');
    const startSec = Math.max(0, Number(body.startSec) || 0);
    const endSec = Math.max(0, Number(body.endSec) || 0);
    const mute = !!body.mute;
    const dest = String(body.dest || 'pc');

    const comp = await getCompanion();
    const serial = !comp ? await getActiveSerial() : null;
    if (!comp && !serial) return json(res, { ok: false, error: 'الموبايل غير متصل' });

    const ext = path.extname(remotePath).toLowerCase() || '.mp4';
    const baseStem = sanitizeWinName(path.posix.basename(remotePath, ext));
    const srcCache = path.join(CACHE_DIR, 'vp_src_' + Buffer.from(remotePath).toString('base64url') + ext);

    try {
      if (!fs.existsSync(srcCache) || fs.statSync(srcCache).size < 1024) {
        if (comp) {
          const ok = await companionDownloadToFile(remotePath, srcCache);
          if (!ok || !fs.existsSync(srcCache)) return json(res, { ok: false, error: 'تعذر تحميل الفيديو من الموبايل' });
        } else {
          const pr = await runAdb(['-s', serial, 'pull', remotePath, srcCache], 180000);
          if (!pr.ok) return json(res, { ok: false, error: 'تعذر سحب الفيديو من الموبايل' });
        }
      }

      const origSize = fs.statSync(srcCache).size;
      const isGif = preset === 'gif';
      const suffix = preset === 'whatsapp' ? '_WA' : (preset === 'gif' ? '' : (preset === 'hd' ? '_Trim' : '_HD'));
      const outExt = isGif ? '.gif' : '.mp4';
      const outName = `${baseStem}${suffix}_${Date.now().toString().slice(-4)}${outExt}`;
      const outTmp = path.join(CACHE_DIR, 'vp_out_' + Date.now() + outExt);

      const args = ['-y'];
      if (startSec > 0.05) args.push('-ss', startSec.toFixed(3));
      args.push('-i', srcCache);
      if (endSec > startSec + 0.1) args.push('-t', (endSec - startSec).toFixed(3));

      if (isGif) {
        args.push('-vf', 'fps=12,scale=480:-1:flags=lanczos,split[s0][s1];[s0]palettegen=stats_mode=diff[p];[s1][p]paletteuse=dither=bayer');
        args.push('-loop', '0');
      } else if (preset === 'hd' && !mute) {
        args.push('-c', 'copy', '-movflags', '+faststart');
      } else if (preset === 'hd' && mute) {
        args.push('-c:v', 'copy', '-an', '-movflags', '+faststart');
      } else if (preset === 'whatsapp') {
        args.push('-vf', "scale='min(1280,iw)':-2:force_original_aspect_ratio=decrease", '-c:v', 'libx264', '-preset', 'veryfast', '-crf', '27', '-pix_fmt', 'yuv420p', '-movflags', '+faststart');
        if (mute) args.push('-an'); else args.push('-c:a', 'aac', '-b:a', '96k');
      } else {
        args.push('-vf', "scale='min(1920,iw)':-2:force_original_aspect_ratio=decrease", '-c:v', 'libx264', '-preset', 'veryfast', '-crf', '22', '-pix_fmt', 'yuv420p', '-movflags', '+faststart');
        if (mute) args.push('-an'); else args.push('-c:a', 'aac', '-b:a', '128k');
      }
      args.push(outTmp);

      const ff = await runFfmpeg(args, 300000);
      if (!ff.ok || !fs.existsSync(outTmp)) {
        return json(res, { ok: false, error: 'فشلت معالجة الفيديو: ' + (ff.stderr || ff.error || '').slice(-160) });
      }
      const outSize = fs.statSync(outTmp).size;
      const savedPct = origSize > 0 ? Math.round((1 - (outSize / origSize)) * 100) : 0;

      if (dest === 'pc') {
        const targetDir = (body.pcDir && fs.existsSync(body.pcDir)) ? body.pcDir : DOWNLOAD_DIR;
        const pcFile = path.join(targetDir, outName);
        await fsp.copyFile(outTmp, pcFile);
        try { await fsp.unlink(outTmp); } catch (_) {}
        return json(res, { ok: true, origSize, outSize, savedPct, outName, savedTo: pcFile });
      } else {
        const parentDir = path.posix.dirname(remotePath) || '/sdcard/Movies';
        const uploadName = (dest === 'replace' && !isGif) ? path.posix.basename(remotePath) : outName;
        let upOk = false;
        try {
          if (comp) {
            upOk = await companionUploadFile(outTmp, parentDir, uploadName);
          } else if (serial) {
            const pr = await runAdb(['-s', serial, 'push', outTmp, `${parentDir}/${uploadName}`], 180000);
            upOk = pr.ok;
          }
        } finally {
          try { await fsp.unlink(outTmp); } catch (_) {}
        }
        if (!upOk) return json(res, { ok: false, error: 'تعذر رفع الفيديو المعدّل للموبايل' });
        const finalRemote = `${parentDir}/${uploadName}`;
        evictFileCaches([remotePath, finalRemote]);
        invalidateDirCache(parentDir);
        return json(res, { ok: true, origSize, outSize, savedPct, outName: uploadName, remotePath: finalRemote });
      }
    } catch (e) {
      return json(res, { ok: false, error: e.message || 'Video process error' });
    }
  }

  if (p === '/api/apps') {
    const comp = await getCompanion();
    if (!comp) return json(res, { ok: false, error: 'الموبايل غير متصل', apps: [] });
    const sys = urlObj.searchParams.get('system') === '1' ? '1' : '0';
    const r = await companionJson('GET', `/apps?system=${sys}`, null, 15000);
    return json(res, r || { ok: false, apps: [] });
  }

  if (p === '/api/app-icon') {
    const pkg = urlObj.searchParams.get('pkg') || '';
    if (!pkg) { res.writeHead(404); res.end(); return; }
    const comp = await getCompanion();
    if (!comp) { res.writeHead(404); res.end(); return; }
    const r = await companionReq('GET', `/app-icon?pkg=${encodeURIComponent(pkg)}`, null, {}, 8000);
    if (r && r.ok && r.body && r.body.length > 50) {
      res.writeHead(200, { 'Content-Type': 'image/png', 'Content-Length': r.body.length, 'Cache-Control': 'public, max-age=86400' });
      res.end(r.body);
      return;
    }
    res.writeHead(404); res.end();
    return;
  }

  if (p === '/api/app-apk') {
    const pkg = urlObj.searchParams.get('pkg') || '';
    const label = sanitizeWinName(urlObj.searchParams.get('label') || pkg || 'app');
    const savePc = urlObj.searchParams.get('save') === '1';
    if (!pkg) return json(res, { ok: false, error: 'Missing package' }, 400);
    const comp = await getCompanion();
    if (!comp) return json(res, { ok: false, error: 'الموبايل غير متصل' }, 503);
    const fileName = `${label}.apk`;
    const dstPath = path.join(DOWNLOAD_DIR, fileName);
    const dlOk = await new Promise((resolve) => {
      const partPath = dstPath + '.part';
      let settled = false;
      const done = (v) => { if (!settled) { settled = true; resolve(v); } };
      const handle = conn.openCompanionStream(`/app-apk?pkg=${encodeURIComponent(pkg)}`, {}, (phoneRes) => {
        if (phoneRes.statusCode !== 200) { phoneRes.resume(); return done(false); }
        const ws = fs.createWriteStream(partPath);
        phoneRes.pipe(ws);
        ws.on('finish', () => {
          try {
            if (fs.existsSync(dstPath)) fs.unlinkSync(dstPath);
            fs.renameSync(partPath, dstPath);
            done(true);
          } catch (_) { done(false); }
        });
        ws.on('error', () => { try { fs.unlinkSync(partPath); } catch (_) {} done(false); });
        phoneRes.on('error', () => { try { ws.destroy(); fs.unlinkSync(partPath); } catch (_) {} done(false); });
      }, () => done(false));
      setTimeout(() => { if (!settled) { try { handle.abort(); } catch (_) {} done(false); } }, 180000).unref();
    });
    if (!dlOk || !fs.existsSync(dstPath) || fs.statSync(dstPath).size < 1024) {
      return json(res, { ok: false, error: 'تعذر سحب ملف APK من الموبايل' }, 500);
    }
    if (savePc) {
      return json(res, { ok: true, fileName, savedTo: dstPath, size: fs.statSync(dstPath).size });
    }
    res.writeHead(200, {
      'Content-Type': 'application/vnd.android.package-archive',
      'Content-Disposition': contentDispositionHeader(fileName),
      'Content-Length': fs.statSync(dstPath).size
    });
    safeStreamFile(res, dstPath);
    return;
  }

  if (p === '/api/stage-apps' && req.method === 'POST') {
    const body = await readJsonBody(req);
    const apps = Array.isArray(body.apps) ? body.apps.slice(0, 12) : [];
    if (!apps.length) return json(res, { ok: false, files: [] });
    const comp = await getCompanion();
    if (!comp) return json(res, { ok: false, error: 'الموبايل غير متصل', files: [] });
    const stageDir = path.join(CACHE_DIR, 'apk_stage');
    try { await fsp.mkdir(stageDir, { recursive: true }); } catch (_) {}
    const files = [];
    for (const a of apps) {
      const pkg = String(a && a.pkg || '').trim();
      if (!pkg) continue;
      const base = sanitizeWinName((a && a.label ? a.label : pkg)) + '.apk';
      const dst = path.join(stageDir, base);
      try {
        if (!fs.existsSync(dst) || fs.statSync(dst).size < 1024) {
          const dl = await companionReq('GET', `/app-apk?pkg=${encodeURIComponent(pkg)}`, null, {}, 180000);
          if (dl && dl.ok && dl.body && dl.body.length > 1024) {
            await fsp.writeFile(dst, dl.body);
          }
        }
        if (fs.existsSync(dst) && fs.statSync(dst).size > 1024) files.push(dst);
      } catch (_) {}
    }
    return json(res, { ok: files.length > 0, files });
  }

  if (p === '/api/drop-apps-outside' && req.method === 'POST') {
    const body = await readJsonBody(req);
    const apps = Array.isArray(body.apps) ? body.apps.slice(0, 30) : [];
    if (!apps.length) return json(res, { ok: false, error: 'No apps selected' });
    const targetRaw = await sendClipCmdRaw('DROP_TARGET');
    if (!targetRaw || targetRaw === 'NONE') return json(res, { ok: false, error: 'اسحب على سطح المكتب أو فولدر أو شات' });
    const comp = await getCompanion();
    if (!comp) return json(res, { ok: false, error: 'الموبايل غير متصل' });

    const sepIdx = targetRaw.indexOf('|');
    const kind = sepIdx > 0 ? targetRaw.slice(0, sepIdx) : targetRaw;
    const val = sepIdx > 0 ? targetRaw.slice(sepIdx + 1).trim() : '';

    async function extractAppsIntoDir(destDir) {
      const saved = [];
      for (const a of apps) {
        const pkg = String(a && a.pkg || '').trim();
        if (!pkg) continue;
        const stem = sanitizeWinName((a && a.label ? a.label : pkg));
        let dst = path.join(destDir, stem + '.apk');
        let n = 1;
        while (fs.existsSync(dst)) { dst = path.join(destDir, `${stem} (${n++}).apk`); }
        const stageCached = path.join(CACHE_DIR, 'apk_stage', stem + '.apk');
        try {
          if (fs.existsSync(stageCached) && fs.statSync(stageCached).size > 1024) {
            await fsp.copyFile(stageCached, dst);
          } else {
            const dl = await companionReq('GET', `/app-apk?pkg=${encodeURIComponent(pkg)}`, null, {}, 180000);
            if (dl && dl.ok && dl.body && dl.body.length > 1024) {
              await fsp.writeFile(dst, dl.body);
            }
          }
          if (fs.existsSync(dst) && fs.statSync(dst).size > 1024) saved.push(dst);
        } catch (_) {}
      }
      return saved;
    }

    if ((kind === 'DESKTOP' || kind === 'FOLDER') && val && fs.existsSync(val)) {
      const saved = await extractAppsIntoDir(val);
      return json(res, { ok: saved.length > 0, mode: kind.toLowerCase(), target: path.basename(val), count: saved.length });
    }
    if (kind === 'PASTE' && val) {
      const clipRoot = path.join(CACHE_DIR, 'clip_files');
      const batchDir = path.join(clipRoot, String(Date.now()));
      fs.mkdirSync(batchDir, { recursive: true });
      const staged = await extractAppsIntoDir(batchDir);
      if (!staged.length) return json(res, { ok: false, error: 'تعذر سحب ملفات APK' });
      const copied = await copyFilesToClipboard(staged);
      if (copied) await sendClipCmd('SEND_PASTE|' + val);
      return json(res, { ok: copied, mode: 'paste', target: 'Target App', count: staged.length });
    }
    return json(res, { ok: false, error: 'Unsupported drop target' });
  }

  if (p === '/api/install-apk' && req.method === 'POST') {
    const ct = String(req.headers['content-type'] || '');
    if (ct.includes('application/json')) {
      return json(res, { ok: false, error: 'تم استبدال التثبيت عن بُعد بالتثبيت المباشر عبر الكمبيوتر (ADB)' }, 410);
    }
    const buf = await readBody(req, 350 * 1024 * 1024);
    if (!buf || buf.length < 1024) return json(res, { ok: false, error: 'ملف APK فارغ أو غير صالح' });
    const serial = await getActiveSerial();
    if (serial) {
      const tmpApk = path.join(CACHE_DIR, 'inst_' + Date.now() + '.apk');
      await fsp.writeFile(tmpApk, buf);
      const ir = await runAdb(['-s', serial, 'install', '-r', tmpApk], 90000);
      try { await fsp.unlink(tmpApk); } catch (_) {}
      return json(res, { ok: !!(ir.ok || (ir.out && ir.out.includes('Success'))), mode: 'adb', error: ir.err || '' });
    }
    return json(res, { ok: false, error: 'وصّل الموبايل بـ USB أو Wi-Fi ADB أولاً' });
  }

  if (p === '/api/phone-screenshot' && req.method === 'POST') {
    const tok = req.headers['x-talqa-token'] || '';
    if (!safeTokenEqual(tok, companionState.token)) {
      res.writeHead(401); res.end(); return;
    }
    const buf = await readBody(req);
    const shotName = urlObj.searchParams.get('name') || '';
    if (autoSyncScreenshots && buf && buf.length > 1000) {
      if (!isRecentShot(shotName, buf)) {
        markRecentShot(shotName, buf);
        lastSeenScreenshot = shotName || ('shot_' + Date.now() + '.png');
        const safeName = sanitizeWinName(shotName || ('Screen_' + Date.now() + '.png'));
        const shotFile = path.join(DOWNLOAD_DIR, safeName);
        await fsp.mkdir(DOWNLOAD_DIR, { recursive: true });
        await fsp.writeFile(shotFile, buf);
        suppressPcClipEchoUntil = Date.now() + 2500;
        await copyImageToClipboard(shotFile);
        const hOut = await sendClipCmdRaw('GET_IMG|');
        if (hOut && (hOut.startsWith('IMG|') || hOut.startsWith('SAME|'))) {
          lastSyncedImgHash = hOut.split('|')[1] || lastSyncedImgHash;
          saveLastClipState();
        }
        invalidateDirCache('/sdcard/Pictures/Screenshots');
        broadcastSse('screenshot', { name: safeName, local: shotFile });
      }
    }
    json(res, { ok: true });
    return;
  }

  function roundAndroidStorageTotal(rawBytes) {
    if (!rawBytes || rawBytes <= 0) return 0;
    // Matches Android Settings (AOSP FileUtils.roundStorageSize): maps usable /data partition
    // up to the device's real physical flash capacity (32 / 64 / 128 / 256 / 512 GB / 1 TB, decimal 1e9)
    const tiersGb = [8, 16, 32, 64, 128, 256, 512, 1024, 2048];
    const gb = rawBytes / 1e9;
    for (const t of tiersGb) {
      if (gb <= t * 1.02 && gb >= t * 0.55) {
        return t * 1e9;
      }
    }
    return rawBytes;
  }

  if (p === '/api/device-info') {
    const now = Date.now();
    const fresh = urlObj.searchParams.get('fresh') === '1';
    const comp = await getCompanion(fresh);
    if (comp) {
      if (!fresh && global._devInfoCache && (now - global._devInfoCache.ts < 4500) && global._devInfoCache.key === comp.phoneIp) {
        return json(res, global._devInfoCache.data);
      }
      const r = await companionJson('GET', '/ping', null, 3000);
      if (r && r.ok) {
        const rawTotal = Number(r.totalBytes) || 0;
        const freeBytes = Number(r.freeBytes) || 0;
        const totalBytes = roundAndroidStorageTotal(rawTotal);
        const usedBytes = totalBytes > 0 ? Math.max(0, totalBytes - freeBytes) : (Number(r.usedBytes) || 0);
        const pct = totalBytes > 0 ? Math.min(100, Math.round((usedBytes / totalBytes) * 100)) : 0;
        const data = {
          ok: true,
          model: r.name || comp.phoneName || 'Android',
          totalBytes, usedBytes, freeBytes, rawTotalBytes: rawTotal, pct,
          batteryPct: typeof r.batteryPct === 'number' ? r.batteryPct : -1,
          charging: !!r.charging,
          mediaPlaying: !!r.mediaPlaying,
          mediaTitle: typeof r.mediaTitle === 'string' ? r.mediaTitle : '',
          mediaArtist: typeof r.mediaArtist === 'string' ? r.mediaArtist : '',
          mediaApp: typeof r.mediaApp === 'string' ? r.mediaApp : '',
          volumePct: typeof r.volumePct === 'number' ? r.volumePct : -1,
          ringing: !!r.ringing,
          notifEnabled: !!r.notifEnabled
        };
        global._devInfoCache = { ts: now, key: comp.phoneIp, data };
        return json(res, data);
      }
    }
    const serial = await getActiveSerial(fresh);
    if (!fresh && serial && global._devInfoCache && (now - global._devInfoCache.ts < 30000) && global._devInfoCache.key === serial) {
      return json(res, global._devInfoCache.data);
    }
    const mtp = !serial ? await getMtpDevice(fresh) : null;
    if (!serial && mtp) {
      return json(res, { ok: true, model: mtp.name || 'Android (USB)', totalBytes: 0, usedBytes: 0, freeBytes: 0, pct: 0 });
    }
    if (!serial) return json(res, { ok: false });
    const [mRes, dfRes] = await Promise.all([
      runAdb(['-s', serial, 'shell', 'm=$(getprop ro.product.marketname); [ -z "$m" ] && m=$(getprop ro.product.model); echo "$m"'], 5000),
      runAdb(['-s', serial, 'shell', 'df -Pk /sdcard 2>/dev/null | tail -n 1'], 5000)
    ]);
    const model = (mRes.out || '').trim() || 'Android Phone';
    let rawTotal = 0, freeBytes = 0;
    const cols = (dfRes.out || '').trim().split(/\s+/);
    if (cols.length >= 4 && /^\d+$/.test(cols[1])) {
      rawTotal = parseInt(cols[1], 10) * 1024;
      freeBytes = parseInt(cols[3], 10) * 1024;
    }
    const totalBytes = roundAndroidStorageTotal(rawTotal);
    const usedBytes = totalBytes > 0 ? Math.max(0, totalBytes - freeBytes) : 0;
    const pct = totalBytes > 0 ? Math.min(100, Math.round((usedBytes / totalBytes) * 100)) : 0;
    const data = { ok: true, model, totalBytes, usedBytes, freeBytes, rawTotalBytes: rawTotal, pct };
    global._devInfoCache = { ts: now, key: serial, data };
    return json(res, data);
  }

  if (p === '/api/update/check') {
    const info = getVersionInfo();
    const force = urlObj.searchParams.get('force') === '1';
    if (!force && cachedUpdateCheck && (Date.now() - cachedUpdateCheckAt) < 60000) {
      return json(res, cachedUpdateCheck);
    }
    const rel = await httpsFetchJson(`https://api.github.com/repos/${info.repo}/releases/latest`, 6000);
    if (!rel || !rel.tag_name) {
      const out = { ok: true, currentVersion: info.version, latestVersion: info.version, hasUpdate: false };
      cachedUpdateCheck = out; cachedUpdateCheckAt = Date.now();
      return json(res, out);
    }
    const latestVer = String(rel.tag_name).replace(/^v/i, '');
    const assets = Array.isArray(rel.assets) ? rel.assets : [];
    const zipAsset = assets.find(a => /talqaphone_update\.zip$/i.test(a.name))
      || assets.find(a => /\.zip$/i.test(a.name));
    const hasUpdate = compareSemver(latestVer, info.version) > 0 && !!zipAsset;
    const out = {
      ok: true,
      currentVersion: info.version,
      latestVersion: latestVer,
      hasUpdate,
      title: rel.name || ('v' + latestVer),
      notes: (rel.body || '').trim(),
      downloadUrl: zipAsset ? zipAsset.browser_download_url : '',
      size: zipAsset ? zipAsset.size : 0,
      releaseUrl: rel.html_url || ''
    };
    cachedUpdateCheck = out; cachedUpdateCheckAt = Date.now();
    return json(res, out);
  }

  if (p === '/api/update/progress') {
    return json(res, updateState);
  }

  if (p === '/api/update/apply' && req.method === 'POST') {
    const body = await readJsonBody(req);
    const downloadUrl = String(body.downloadUrl || '').trim();
    const expectedRepo = getVersionInfo().repo;
    let urlValid = false;
    try {
      const u = new URL(downloadUrl);
      urlValid = u.protocol === 'https:' && u.hostname.toLowerCase() === 'github.com'
        && !u.pathname.includes('..')
        && u.pathname.toLowerCase().startsWith(`/${expectedRepo.toLowerCase()}/releases/download/`);
    } catch (_) {}
    if (!urlValid) {
      return json(res, { ok: false, error: 'Invalid update URL' }, 400);
    }
    if (updateState.stage === 'downloading' || updateState.stage === 'extracting' || updateState.stage === 'installing') {
      return json(res, { ok: true, alreadyRunning: true });
    }
    updateState = { stage: 'downloading', pct: 2, error: '' };
    json(res, { ok: true });

    (async () => {
      try {
        const tmpZip = path.join(os.tmpdir(), 'TalqaPhone_Update_' + Date.now() + '.zip');
        const tmpDir = path.join(os.tmpdir(), 'TalqaPhone_Update_Dir_' + Date.now());
        await httpsDownloadFile(downloadUrl, tmpZip, (pct) => {
          updateState = { stage: 'downloading', pct, error: '' };
        });
        updateState = { stage: 'extracting', pct: 100, error: '' };
        await new Promise((resolve, reject) => {
          execFile('powershell.exe', [
            '-NoProfile', '-Command',
            `Expand-Archive -Path '${tmpZip.replace(/'/g, "''")}' -DestinationPath '${tmpDir.replace(/'/g, "''")}' -Force`
          ], { windowsHide: true, timeout: 60000 }, (err) => err ? reject(err) : resolve());
        });
        updateState = { stage: 'installing', pct: 100, error: '' };

        const appDir = __dirname;
        const appExe = path.join(appDir, 'TalqaPhone.exe');
        const stamp = Date.now();
        const psPath = path.join(os.tmpdir(), 'talqaphone_apply_' + stamp + '.ps1');
        const vbsPath = path.join(os.tmpdir(), 'talqaphone_apply_' + stamp + '.vbs');
        const escPs = s => s.replace(/'/g, "''");
        const psScript = [
          'Start-Sleep -Milliseconds 1000',
          'Get-Process TalqaPhone,clip_img,pc_remote_agent,wpd_usb,mtp_bridge,wasapi_capture,scrcpy,cloudflared,adb -ErrorAction SilentlyContinue | Stop-Process -Force -ErrorAction SilentlyContinue',
          'Start-Sleep -Milliseconds 800',
          `Copy-Item -Path '${escPs(tmpDir)}\\*' -Destination '${escPs(appDir)}' -Recurse -Force -ErrorAction SilentlyContinue`,
          'Start-Sleep -Milliseconds 300',
          `if (Test-Path '${escPs(appExe)}') { Start-Process -FilePath '${escPs(appExe)}' }`,
          `Remove-Item -Recurse -Force '${escPs(tmpDir)}' -ErrorAction SilentlyContinue`,
          `Remove-Item -Force '${escPs(tmpZip)}' -ErrorAction SilentlyContinue`,
          `Remove-Item -Force '${escPs(vbsPath)}' -ErrorAction SilentlyContinue`,
          `Remove-Item -Force '${escPs(psPath)}' -ErrorAction SilentlyContinue`
        ].join('\r\n');
        fs.writeFileSync(psPath, '\uFEFF' + psScript, 'utf8');
        const vbsScript = `CreateObject("WScript.Shell").Run "powershell.exe -NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File ""${psPath}""", 0, False`;
        fs.writeFileSync(vbsPath, vbsScript, 'utf16le');
        const child = spawn('wscript.exe', [vbsPath], {
          detached: true,
          stdio: 'ignore',
          windowsHide: true
        });
        child.on('error', () => {});
        child.unref();
        setTimeout(() => process.exit(0), 400);
      } catch (e) {
        updateState = { stage: 'error', pct: 0, error: e.message || 'Update failed' };
      }
    })();
    return;
  }

  if (p === '/api/search') {
    const q = (urlObj.searchParams.get('q') || '').trim();
    if (!q) return json(res, { ok: true, items: [] });
    const comp = await getCompanion();
    if (comp) {
      const r = await companionJson('GET', '/search?q=' + encodeURIComponent(q), null, 6000);
      if (r && r.ok && Array.isArray(r.items)) {
        return sendGzipJson(req, res, { ok: true, items: r.items });
      }
    }
    const serial = await getActiveSerial();
    if (!serial) return json(res, { ok: true, items: [] });
    const safeQ = q.replace(/["'`$\\;*?[\]()<>|&\r\n{}]/g, '');
    if (!safeQ) return json(res, { ok: true, items: [] });
    const cmd = `{ find /sdcard -maxdepth 5 -type d -not -path '/sdcard/Android/data*' -not -path '/sdcard/Android/obb*' -not -name '.*' -iname "*${safeQ}*" 2>/dev/null | sed 's/^/D\t/'; find /sdcard -maxdepth 5 -type f -not -path '/sdcard/Android/data*' -not -path '/sdcard/Android/obb*' -not -name '.*' -iname "*${safeQ}*" 2>/dev/null | sed 's/^/F\t/'; } | head -n 100`;
    const fr = await runAdb(['-s', serial, 'shell', cmd], 8000);
    const lines = (fr.out || '').split(/\r?\n/).map(s => s.trim()).filter(Boolean);
    const items = [];
    for (const rawLine of lines) {
      const isDir = rawLine.startsWith('D\t');
      const full = rawLine.slice(2).trim();
      if (!full) continue;
      const name = path.posix.basename(full);
      const dir = path.posix.dirname(full);
      const dot = name.lastIndexOf('.');
      const ext = (!isDir && dot > 0) ? name.slice(dot).toLowerCase() : '';
      const isImg = /\.(jpg|jpeg|png|webp|gif|heic|bmp)$/i.test(ext);
      const isVid = /\.(mp4|mkv|mov|webm|avi|3gp)$/i.test(ext);
      const isAud = /\.(mp3|m4a|wav|ogg|flac|aac|opus|amr)$/i.test(ext);
      const kind = isDir ? 'dir' : (isImg ? 'image' : (isVid ? 'video' : (ext === '.pdf' ? 'pdf' : (isAud ? 'audio' : (ext === '.apk' ? 'apk' : 'file')))));
      items.push({ name, path: full, dir, isDir, kind, ext, size: 0, mtime: 0 });
    }
    return sendGzipJson(req, res, { ok: true, items });
  }

  if (p === '/api/status') {
    const now = Date.now();
    const fresh = urlObj.searchParams.get('fresh') === '1';
    if (fresh) {
      global._initialProbeDone = true;
      global._statusProbeRunning = true;
      global._lastStatusProbeAt = now;
      await Promise.race([
        conn.probeAll(true).catch(() => null),
        new Promise(r => setTimeout(r, 1800))
      ]).finally(() => { global._statusProbeRunning = false; });
      const snap = conn.getStatusSnapshot({ autoSyncScreenshots, lastSeenScreenshot });
      broadcastSse('status', snap);
      return json(res, snap);
    }
    if (!global._initialProbeDone) {
      global._initialProbeDone = true;
      global._statusProbeRunning = true;
      global._lastStatusProbeAt = now;
      await Promise.race([
        conn.probeAll(true).catch(() => null),
        new Promise(r => setTimeout(r, 1200))
      ]).finally(() => { global._statusProbeRunning = false; });
    } else if (!global._statusProbeRunning && (now - (global._lastStatusProbeAt || 0) > 1500)) {
      global._statusProbeRunning = true;
      global._lastStatusProbeAt = now;
      conn.probeAll(false).catch(() => null).finally(() => { global._statusProbeRunning = false; });
    }
    return json(res, conn.getStatusSnapshot({ autoSyncScreenshots, lastSeenScreenshot }));
  }

  if (p === '/api/autoshot' && req.method === 'POST') {
    const body = await readJsonBody(req);
    autoSyncScreenshots = !!body.enabled;
    json(res, { ok: true, autoSyncScreenshots });
    return;
  }

  if (p === '/api/connect' && req.method === 'POST') {
    const body = await readJsonBody(req);
    const mode = body.mode || 'wifi';
    let ip = (body.ip || '').trim();
    const opts = body.options || {};
    const statusSnap = conn.getStatusSnapshot({ autoSyncScreenshots, lastSeenScreenshot });

    const devs = (await runAdb(['devices'], 5000)).out;
    let targetSerial = null;
    let usingRemoteBridge = false;

    if (mode === 'usb') {
      const usbLine = devs.split(/\r?\n/).find(l => l.trim().endsWith('\tdevice') && !l.includes(':5555') && !l.includes(':15555') && !l.includes('_adb-tls'));
      if (!usbLine) return json(res, { ok: false, error: 'وصّل كابل الـ USB وفعّل USB Debugging الأول' });
      targetSerial = usbLine.split('\t')[0].trim();
      const wlan = (await runAdb(['-s', targetSerial, 'shell', 'ip -f inet addr show wlan0'], 4000)).out;
      const m = wlan.match(/inet\s+(\d+\.\d+\.\d+\.\d+)/);
      if (m) {
        ip = m[1];
        try { fs.writeFileSync(IP_FILE, ip); } catch (_) {}
      }
      armPhoneAdbTcp5555Silently(targetSerial).catch(() => {});
    } else {
      const devLines = devs.split(/\r?\n/).filter(l => l.trim().endsWith('\tdevice'));
      const tlsLine = devLines.find(l => l.includes('_adb-tls-connect._tcp'));
      const usbLine = devLines.find(l => !l.includes(':') && !l.includes('_adb-tls'));
      const lanTcpLine = devLines.find(l => l.includes(':5555') && !l.startsWith('127.0.0.1:'));

      // 1. Prefer ultra-fast direct local ADB (USB / Wireless Debugging / LAN 5555) when at home
      if (statusSnap.channel !== 'remote-cloud' && !body.forceRemoteBridge) {
        const verifyLocalLive = async (ser) => {
          if (!ser) return false;
          const st = await runAdb(['-s', ser, 'get-state'], 1200);
          return (st.out || '').trim() === 'device';
        };
        if (usbLine) {
          const s = usbLine.split('\t')[0].trim();
          if (await verifyLocalLive(s)) {
            targetSerial = s;
            armPhoneAdbTcp5555Silently(targetSerial).catch(() => {});
          }
        }
        if (!targetSerial && tlsLine) {
          const s = tlsLine.split('\t')[0].trim();
          if (await verifyLocalLive(s)) {
            targetSerial = s;
            armPhoneAdbTcp5555Silently(targetSerial).catch(() => {});
          }
        }
        if (!targetSerial && lanTcpLine) {
          const s = lanTcpLine.split('\t')[0].trim();
          if (await verifyLocalLive(s)) {
            targetSerial = s;
          } else {
            await runAdb(['disconnect', s], 1500);
          }
        }
        if (!targetSerial) {
          // Try direct LAN ip:5555 if known and on same LAN
          const tryIp = ip || (conn.companionState && conn.companionState.phoneIp && conn.companionState.phoneIp !== 'remote' ? conn.companionState.phoneIp : '') || readSavedIp();
          if (tryIp) {
            const targetAddr = tryIp.includes(':') ? tryIp : `${tryIp}:5555`;
            if (devs.includes(`${targetAddr}\toffline`)) {
              await runAdb(['disconnect', targetAddr], 1500);
            }
            const c = await runAdb(['connect', targetAddr], 2200);
            if (/^(connected to|already connected)/i.test((c.out || '').trim()) && await verifyLocalLive(targetAddr)) {
              writeSavedIp(tryIp.split(':')[0]);
              targetSerial = targetAddr;
            }
          }
        }
      }

      // 2. Outside home (4G / 5G / Any Remote Wi-Fi) OR local ADB unreachable -> REAL NATIVE SCRCPY OVER ENCRYPTED CLOUD BRIDGE (ZERO PHONE POPUP!)
      if (!targetSerial) {
        const comp = await conn.getCompanion(false);
        if (!comp && conn.getLiveTunnelCount() === 0) {
          return json(res, { ok: false, error: 'الموبايل غير متصل — تأكد من فتح الإنترنت على الموبايل' });
        }
        let chk = await conn.companionJson('GET', '/adb-check?port=5555', null, 7000);
        if (!chk || !chk.ok) {
          // Single quick retry over tunnel in case of network handover
          chk = await conn.companionJson('GET', '/adb-check?port=5555', null, 7000);
        }
        if (!chk || !chk.ok) {
          return json(res, { ok: false, error: 'جاري تثبيت اتصال الإنترنت مع الموبايل — اضغط الشاشة مرة أخرى بعد ثانية' });
        }
        if (!chk.adbTcpReady) {
          return json(res, {
            ok: false,
            code: 'ADB_TCP_OFF',
            fallbackCompanion: true,
            error: 'خدمة scrcpy غير مفعلة — جاري التحويل التلقائي للبث المباشر'
          });
        }
        const bridgeUp = await ensureRemoteAdbBridgeServer();
        if (!bridgeUp) {
          return json(res, { ok: false, error: 'تعذر تشغيل جسر الاتصال السحابي للشاشة' });
        }
        const bridgeAddr = `127.0.0.1:${REMOTE_ADB_BRIDGE_PORT}`;
        await runAdb(['disconnect', bridgeAddr], 2000);
        const cr = await runAdb(['connect', bridgeAddr], 6000);
        if (!/^(connected to|already connected)/i.test((cr.out || '').trim())) {
          return json(res, { ok: false, error: 'تعذر فتح قناة الشاشة السحابية — حاول مرة أخرى' });
        }
        let bridgeDeviceReady = false;
        for (let w = 0; w < 14; w++) {
          const checkDevs = (await runAdb(['devices'], 2000)).out;
          if (checkDevs.includes(`${bridgeAddr}\tdevice`)) { bridgeDeviceReady = true; break; }
          await new Promise(r => setTimeout(r, 250));
        }
        if (!bridgeDeviceReady) {
          return json(res, {
            ok: false,
            code: 'ADB_BRIDGE_OFFLINE',
            fallbackCompanion: true,
            error: 'تعذر إتمام مصادقة الشاشة السحابية — جاري التحويل التلقائي للبث المباشر'
          });
        }
        targetSerial = bridgeAddr;
        usingRemoteBridge = true;
      }
    }

    if (body.launchMirror !== false) {
      if (!fs.existsSync(SCRCPY_EXE)) {
        return json(res, {
          ok: false,
          code: 'SCRCPY_MISSING',
          fallbackCompanion: true,
          error: 'برنامج scrcpy غير موجود — جاري التحويل للبث المباشر'
        });
      }
      if (global.__talqaLastScrcpyPid) {
        await new Promise(r => execFile('taskkill', ['/F', '/PID', String(global.__talqaLastScrcpyPid)], { windowsHide: true }, () => r()));
        global.__talqaLastScrcpyPid = 0;
      }
      const scArgs = [
        '-s', targetSerial,
        '--window-title', usingRemoteBridge ? 'TalqaPhone Screen (Cloud)' : 'TalqaPhone Screen',
        '--stay-awake',
        '--video-buffer=0',
        '--render-driver=direct3d',
        '--video-codec=h264',
        '--video-codec-options=i-frame-interval=1'
      ];
      if (opts.screenOff !== false) scArgs.push('--turn-screen-off');
      if (opts.alwaysOnTop) scArgs.push('--always-on-top');
      if (!opts.audio) scArgs.push('--no-audio');
      if (usingRemoteBridge) {
        scArgs.push('--force-adb-forward');
        if (opts.highFps !== false) scArgs.push('--max-size=1280', '--max-fps=60', '--video-bit-rate=6M');
        else scArgs.push('--max-size=960', '--max-fps=60', '--video-bit-rate=3M');
      } else {
        if (opts.highFps !== false) scArgs.push('--max-fps=120', '--video-bit-rate=16M');
        else scArgs.push('--max-size=1080', '--max-fps=60', '--video-bit-rate=6M');
      }

      const vbsLauncher = path.join(SCRCPY_DIR, 'scrcpy-noconsole.vbs');
      const wsProc = fs.existsSync(vbsLauncher)
        ? spawn('wscript.exe', ['//B', vbsLauncher, ...scArgs], { cwd: SCRCPY_DIR, stdio: 'ignore', windowsHide: true, detached: true })
        : spawn(SCRCPY_EXE, scArgs, { cwd: SCRCPY_DIR, stdio: 'ignore', windowsHide: true, detached: true });
      if (!fs.existsSync(vbsLauncher) && wsProc.pid) global.__talqaLastScrcpyPid = wsProc.pid;
      wsProc.on('error', () => {});
      wsProc.unref();
    }

    json(res, {
      ok: true,
      serial: targetSerial,
      ip,
      remoteBridge: usingRemoteBridge,
      channel: usingRemoteBridge ? 'remote-cloud' : 'local-direct'
    });
    return;
  }

  if (p === '/api/pair' && req.method === 'POST') {
    const body = await readJsonBody(req);
    const pairAddr = (body.pairAddr || '').trim();
    const code = (body.code || '').trim();
    const connAddr = (body.connAddr || '').trim();
    if (!pairAddr || !code) return json(res, { ok: false, error: 'اكتب الـ IP:Port وكود الـ 6 أرقام' });

    const pr = await runAdb(['pair', pairAddr, code], 15000);
    if (!pr.out.toLowerCase().includes('successfully paired')) {
      return json(res, { ok: false, error: 'فشل الإقران: ' + (pr.out || pr.err || 'تأكد من الكود والبورت') });
    }
    if (connAddr) {
      const cr = await runAdb(['connect', connAddr], 8000);
      const ipOnly = connAddr.split(':')[0];
      if (ipOnly) writeSavedIp(ipOnly);
      return json(res, { ok: true, paired: true, connected: /^(connected to|already connected)/i.test((cr.out || '').trim()), connAddr });
    }
    return json(res, { ok: true, paired: true });
  }

  async function scanAllPhoneFiles(fresh) {
    const now = Date.now();
    if (!fresh && global._bigFilesCache && (now - global._bigFilesCache.ts < 60000)) {
      return { ok: true, files: global._bigFilesCache.files, fullScan: true, cached: true };
    }
    const comp = await getCompanion();
    if (comp) {
      const byPath = new Map();
      const addEntry = (it) => {
        if (!it || it.isDir || !it.path) return;
        const fp = String(it.path).replace(/^\/storage\/emulated\/0/, '/sdcard');
        const lowFp = fp.toLowerCase();
        if (lowFp.includes('/.') || lowFp.includes('/thumbnails/') || lowFp.includes('/cache/')) return;
        const sz = Number(it.size) || 0;
        if (sz <= 0) return;
        const name = it.name || path.posix.basename(fp);
        const low = name.toLowerCase();
        const prev = byPath.get(fp);
        if (prev && prev.size >= sz) return;
        byPath.set(fp, {
          name,
          path: fp,
          size: sz,
          mtime: Number(it.mtime) || 0,
          isVideo: !!(it.isVideo || it.kind === 'video' || /\.(mp4|mov|mkv|webm|avi|3gp|m4v|flv|wmv|ts)$/i.test(low)),
          isImage: !!(it.isImage || it.kind === 'image' || /\.(jpg|jpeg|png|webp|heic|heif|gif|bmp|dng|raw)$/i.test(low))
        });
      };

      const [rBig, rMedia, rRoot] = await Promise.all([
        companionJson('GET', '/big-files?all=1', null, 10000).catch(() => null),
        companionJson('GET', '/all-media?type=all', null, 12000).catch(() => null),
        companionJson('GET', '/list?dir=/sdcard', null, 6000).catch(() => null)
      ]);

      const nativeFull = !!(rBig && rBig.ok && rBig.fullScan && Array.isArray(rBig.files));
      if (rBig && rBig.ok && Array.isArray(rBig.files)) {
        for (const f of rBig.files) addEntry(f);
      }
      if (rMedia && rMedia.ok && Array.isArray(rMedia.items)) {
        for (const it of rMedia.items) addEntry(it);
      }

      if (!nativeFull && rRoot && rRoot.ok && Array.isArray(rRoot.items)) {
        const queue = [];
        const visited = new Set(['/sdcard']);
        const skipRe = /^\/sdcard\/(android\/(data|obb)|\.|lost\.dir)/i;
        for (const it of rRoot.items) {
          if (!it) continue;
          if (it.isDir) {
            const dp = String(it.path || '').replace(/^\/storage\/emulated\/0/, '/sdcard');
            if (dp && !skipRe.test(dp) && !visited.has(dp)) {
              visited.add(dp);
              queue.push({ dir: dp, depth: 1 });
            }
          } else {
            addEntry(it);
          }
        }
        let dirsScanned = 0;
        const MAX_DIRS = 140;
        const MAX_DEPTH = 4;
        let qIdx = 0;
        const workers = Array.from({ length: 8 }, async () => {
          while (true) {
            if (qIdx >= queue.length || dirsScanned >= MAX_DIRS) break;
            const cur = queue[qIdx++];
            if (!cur) break;
            dirsScanned++;
            try {
              const lr = await companionJson('GET', `/list?dir=${encodeURIComponent(cur.dir)}`, null, 5000);
              if (!lr || !lr.ok || !Array.isArray(lr.items)) continue;
              const tsNow = Date.now();
              folderMetaCache.set(cur.dir, { ts: tsNow, ...computeDirStatsFromItems(lr.items) });
              dirListCache.set(cur.dir, { ts: tsNow, items: lr.items });
              for (const child of lr.items) {
                if (!child) continue;
                if (child.isDir) {
                  if (cur.depth >= MAX_DEPTH) continue;
                  const cdp = String(child.path || '').replace(/^\/storage\/emulated\/0/, '/sdcard');
                  const lowCdp = cdp.toLowerCase();
                  if (!cdp || visited.has(cdp) || skipRe.test(cdp) || lowCdp.includes('/.') || lowCdp.includes('/cache') || lowCdp.includes('/thumbnails')) continue;
                  visited.add(cdp);
                  queue.push({ dir: cdp, depth: cur.depth + 1 });
                } else {
                  addEntry(child);
                }
              }
            } catch (_) {}
          }
        });
        await Promise.all(workers);
      }

      if (byPath.size > 0 || (rBig && rBig.ok)) {
        const files = Array.from(byPath.values());
        files.sort((a, b) => (b.size || 0) - (a.size || 0));
        global._bigFilesCache = { ts: Date.now(), files };
        return { ok: true, files, fullScan: true };
      }
    }
    const serial = await getActiveSerial();
    if (serial) {
      const sh = "find /sdcard/ -maxdepth 5 -type f -size +0c ! -path '*/Android/data/*' ! -path '*/Android/obb/*' ! -path '*/.*' ! -path '*/thumbnails/*' ! -path '*/cache/*' -exec stat -c '%s\t%Y\t%n' {} + 2>/dev/null";
      const out = await runAdb(['-s', serial, 'shell', sh], 18000);
      if (out.out) {
        const files = [];
        for (const line of out.out.split(/\r?\n/)) {
          const parts = line.trim().split('\t');
          if (parts.length < 3) continue;
          const sz = parseInt(parts[0], 10) || 0;
          if (sz <= 0) continue;
          const mt = (parseInt(parts[1], 10) || 0) * 1000;
          const fp = parts.slice(2).join('\t').replace(/^\/storage\/emulated\/0/, '/sdcard');
          const name = path.posix.basename(fp);
          const low = name.toLowerCase();
          files.push({
            name,
            path: fp,
            size: sz,
            mtime: mt,
            isVideo: /\.(mp4|mov|mkv|webm|avi|3gp|m4v|flv|wmv|ts)$/i.test(low),
            isImage: /\.(jpg|jpeg|png|webp|heic|heif|gif|bmp|dng|raw)$/i.test(low)
          });
        }
        files.sort((a, b) => b.size - a.size);
        global._bigFilesCache = { ts: Date.now(), files };
        return { ok: true, files, fullScan: true };
      }
    }
    return { ok: false, files: [], error: 'Phone not connected' };
  }

  if (p === '/api/big-files') {
    const fresh = urlObj.searchParams.get('fresh') === '1';
    const r = await scanAllPhoneFiles(fresh);
    if (!r.ok) return json(res, r);
    return sendGzipJson(req, res, r);
  }

  if (p === '/api/duplicates') {
    const comp = await getCompanion();
    if (!comp) return json(res, { ok: false, error: 'الموبايل غير متصل', groups: [] });
    const r = await companionJson('GET', '/duplicates', null, 45000);
    if (r && r.ok) return sendGzipJson(req, res, r);
    return json(res, r || { ok: false, error: 'تعذر فحص الملفات المكررة', groups: [] });
  }

  if (p === '/api/documents') {
    const fresh = urlObj.searchParams.get('fresh') === '1';
    const r = await scanAllPhoneFiles(fresh);
    if (!r.ok) return json(res, { ok: false, items: [], error: r.error || 'Phone not connected' });
    const classifyDocGroup = (ext) => {
      if (ext === '.pdf') return 'pdf';
      if (['.doc', '.docx', '.rtf', '.odt'].includes(ext)) return 'word';
      if (['.xls', '.xlsx', '.csv', '.ods'].includes(ext)) return 'excel';
      if (['.ppt', '.pptx', '.odp'].includes(ext)) return 'ppt';
      if (ext === '.xml') return 'xml';
      if (['.json', '.yaml', '.yml'].includes(ext)) return 'json';
      if (['.html', '.htm', '.css', '.js', '.ts', '.sql', '.py', '.java', '.kt', '.sh'].includes(ext)) return 'code';
      if (['.txt', '.md', '.log', '.ini', '.cfg'].includes(ext)) return 'text';
      if (['.epub', '.mobi'].includes(ext)) return 'book';
      return '';
    };
    const items = [];
    for (const f of r.files) {
      const ext = path.extname(f.name || '').toLowerCase();
      const docGroup = classifyDocGroup(ext);
      if (!docGroup) continue;
      items.push({
        name: f.name,
        path: f.path,
        isDir: false,
        kind: docGroup === 'pdf' ? 'pdf' : 'doc',
        ext,
        docGroup,
        size: f.size || 0,
        mtime: f.mtime || 0
      });
    }
    items.sort((a, b) => (b.mtime || 0) - (a.mtime || 0));
    return sendGzipJson(req, res, { ok: true, items, cached: !!r.cached });
  }

  if (p === '/api/pc-folders') {
    const home = os.homedir();
    const list = [
      { id: 'archive', name: 'Downloads / TalqaPhone_Archive', path: path.join(home, 'Downloads', 'TalqaPhone_Archive') },
      { id: 'desktop', name: 'Desktop', path: path.join(home, 'Desktop') },
      { id: 'downloads', name: 'Downloads', path: path.join(home, 'Downloads') },
      { id: 'documents', name: 'Documents', path: path.join(home, 'Documents') },
      { id: 'pictures', name: 'Pictures', path: path.join(home, 'Pictures') },
      { id: 'videos', name: 'Videos', path: path.join(home, 'Videos') }
    ];
    return json(res, { ok: true, folders: list });
  }

  const ARCHIVE_PREFS_FILE = path.join(__dirname, 'archive_prefs.json');
  function loadArchivePrefs() {
    try {
      if (fs.existsSync(ARCHIVE_PREFS_FILE)) {
        const j = JSON.parse(fs.readFileSync(ARCHIVE_PREFS_FILE, 'utf8'));
        if (j && typeof j === 'object') return j;
      }
    } catch (_) {}
    return { destDir: '', allowed: [] };
  }
  function saveArchivePrefs(destDir) {
    try {
      const cur = loadArchivePrefs();
      const set = new Set((cur.allowed || []).map(x => String(x).toLowerCase()));
      if (destDir) {
        const resPath = path.resolve(String(destDir).trim());
        cur.destDir = resPath;
        set.add(resPath.toLowerCase());
      }
      cur.allowed = Array.from(set).slice(-20);
      fs.writeFileSync(ARCHIVE_PREFS_FILE, JSON.stringify(cur, null, 2));
      global._allowedArchiveDirs = set;
      return cur;
    } catch (_) {
      return { destDir: destDir || '', allowed: [] };
    }
  }
  if (!global._allowedArchiveDirs) {
    const _initArch = loadArchivePrefs();
    global._allowedArchiveDirs = new Set((_initArch.allowed || []).map(x => String(x).toLowerCase()));
  }

  if (p === '/api/archive-pref' && req.method === 'GET') {
    const cur = loadArchivePrefs();
    return json(res, { ok: true, destDir: cur.destDir || '' });
  }

  if (p === '/api/archive-pref' && req.method === 'POST') {
    const body = await readJsonBody(req);
    const dest = (body && typeof body.destDir === 'string') ? body.destDir.trim() : '';
    if (!dest) return json(res, { ok: false, error: 'Missing destDir' }, 400);
    const allowed = resolveAllowedArchiveDest(dest);
    if (!allowed) return json(res, { ok: false, error: 'Invalid destination folder' }, 403);
    const saved = saveArchivePrefs(allowed);
    return json(res, { ok: true, destDir: saved.destDir });
  }

  if (p === '/api/pick-folder' && req.method === 'POST') {
    const savePref = urlObj.searchParams.get('savePref') !== '0';
    const ps = `
      [Console]::OutputEncoding = [System.Text.Encoding]::UTF8
      Add-Type -AssemblyName System.Windows.Forms
      $owner = New-Object System.Windows.Forms.Form
      $owner.TopMost = $true
      $owner.ShowInTaskbar = $false
      $owner.WindowState = 'Minimized'
      $d = New-Object System.Windows.Forms.OpenFileDialog
      $d.Title = 'Choose destination folder on PC'
      $d.ValidateNames = $false
      $d.CheckFileExists = $false
      $d.CheckPathExists = $true
      $d.FileName = 'Select Folder'
      $d.InitialDirectory = [Environment]::GetFolderPath('Desktop')
      if ($d.ShowDialog($owner) -eq [System.Windows.Forms.DialogResult]::OK) {
        [System.IO.Path]::GetDirectoryName($d.FileName)
      }
      $owner.Dispose()
    `;
    execFile('powershell.exe', ['-NoProfile', '-STA', '-Command', ps], { timeout: 60000, windowsHide: true }, (err, stdout) => {
      const picked = (stdout || '').trim();
      if (picked) {
        if (savePref) saveArchivePrefs(picked);
        else {
          if (!global._allowedArchiveDirs) global._allowedArchiveDirs = new Set();
          global._allowedArchiveDirs.add(path.resolve(picked).toLowerCase());
        }
      }
      json(res, { ok: !!picked, path: picked });
    });
    return;
  }

  if (p === '/api/save-pc-file' && req.method === 'POST') {
    const rawDir = (urlObj.searchParams.get('dir') || '').trim();
    const rawName = (urlObj.searchParams.get('name') || 'Document.pdf').trim();
    const safeName = path.basename(rawName).replace(/[<>:"/\\|?*\x00-\x1f]/g, '_') || 'Document.pdf';
    const destDir = rawDir ? resolveAllowedArchiveDest(rawDir) : path.join(os.homedir(), 'Desktop');
    if (!destDir) return json(res, { ok: false, error: 'Destination folder not allowed' }, 403);
    try {
      const buf = await readBody(req, 128 * 1024 * 1024);
      if (!buf || !buf.length) return json(res, { ok: false, error: 'Empty file' }, 400);
      fs.mkdirSync(destDir, { recursive: true });
      let dst = path.join(destDir, safeName);
      if (fs.existsSync(dst)) {
        const ext = path.extname(safeName);
        const stem = path.basename(safeName, ext);
        dst = path.join(destDir, `${stem}_${Date.now()}${ext}`);
      }
      fs.writeFileSync(dst, buf);
      return json(res, { ok: true, path: dst, name: path.basename(dst), dir: destDir });
    } catch (e) {
      return json(res, { ok: false, error: (e && e.message) || 'Save failed' }, 500);
    }
  }

  function resolveAllowedArchiveDest(customDest) {
    const def = path.join(os.homedir(), 'Downloads', 'TalqaPhone_Archive');
    if (!customDest || typeof customDest !== 'string' || !customDest.trim()) return def;
    const resolved = path.resolve(customDest.trim());
    const resolvedLow = resolved.toLowerCase();
    const homeLow = path.resolve(os.homedir()).toLowerCase();
    if (resolvedLow === homeLow || resolvedLow.startsWith(homeLow + path.sep)) return resolved;
    if (global._allowedArchiveDirs && global._allowedArchiveDirs.has(resolvedLow)) return resolved;
    const persisted = loadArchivePrefs();
    if ((persisted.allowed || []).some(a => String(a).toLowerCase() === resolvedLow)) {
      global._allowedArchiveDirs.add(resolvedLow);
      return resolved;
    }
    return null;
  }

  if (p === '/api/archive-files' && req.method === 'POST') {
    const body = await readJsonBody(req);
    const paths = (body.paths || []).map(normalizeSdPath).filter(rp => rp && rp !== '/sdcard');
    if (!paths.length) return json(res, { ok: false, error: 'No files selected' });
    const customDest = (body.destDir && typeof body.destDir === 'string' && body.destDir.trim()) ? body.destDir.trim() : '';
    const archiveBase = resolveAllowedArchiveDest(customDest);
    if (!archiveBase) return json(res, { ok: false, error: 'Invalid destination folder' }, 403);
    fs.mkdirSync(archiveBase, { recursive: true });
    // Silently clean up any leftover .part_* temp files from an earlier interrupted power-off/rebuild
    try {
      for (const entry of fs.readdirSync(archiveBase)) {
        if (/\.part_[0-9a-f]{8}$/i.test(entry)) {
          try { fs.unlinkSync(path.join(archiveBase, entry)); } catch (_) {}
        }
      }
    } catch (_) {}
    const comp = await getCompanion();
    const serial = comp ? null : await getActiveSerial();
    const mtp = (!comp && !serial) ? await getMtpDevice() : null;
    if (!comp && !serial && !mtp) return json(res, { ok: false, error: 'Phone not connected' });

    const archivedPaths = [];
    let freedBytes = 0;
    for (const rp of paths) {
      const dstDir = customDest
        ? archiveBase
        : path.join(archiveBase, (path.posix.basename(path.posix.dirname(rp)) || 'Misc').replace(/[<>:"/\\|?*]/g, '_'));
      fs.mkdirSync(dstDir, { recursive: true });
      const baseName = sanitizeWinName(path.posix.basename(rp));
      let dst = path.join(dstDir, baseName);
      if (fs.existsSync(dst)) {
        const ext = path.extname(dst);
        const stem = path.basename(dst, ext);
        dst = path.join(dstDir, `${stem}_${Date.now()}${ext}`);
      }
      let ok = false;
      if (comp) ok = await companionDownloadToFile(rp, dst);
      else if (serial) ok = (await runAdb(['-s', serial, 'pull', rp, dst], 600000)).ok;
      else if (mtp) ok = !!(await sendMtpCmd(`PULL|${sanitizePipeArg(rp)}|${sanitizePipeArg(dst)}`, 600000)).ok;
      if (ok && fs.existsSync(dst) && fs.statSync(dst).size > 0) {
        freedBytes += fs.statSync(dst).size;
        archivedPaths.push(rp);
      }
    }
    if (archivedPaths.length && !body.keepOnPhone) {
      if (comp) {
        await companionJson('POST', '/delete', { paths: archivedPaths }, 60000);
      } else if (serial) {
        const quoted = archivedPaths.map(rp => shQuote(rp)).join(' ');
        await runAdb(['-s', serial, 'shell', `rm -rf ${quoted}`], 30000);
      } else if (mtp) {
        for (const rp of archivedPaths) {
          const okWpd = await wpdDeleteFile(rp);
          if (!okWpd) await sendMtpCmd(`DELETE|${sanitizePipeArg(rp)}`, 15000);
        }
      }
      invalidateDirCache();
    }
    return json(res, { ok: archivedPaths.length > 0, archived: archivedPaths.length, freedBytes, archiveDir: archiveBase });
  }

  if (p === '/api/archive-start' && req.method === 'POST') {
    const body = await readJsonBody(req);
    const paths = (body.paths || []).map(normalizeSdPath).filter(rp => rp && rp !== '/sdcard');
    if (!paths.length) return json(res, { ok: false, error: 'No files selected' });
    const customDest = (body.destDir && typeof body.destDir === 'string' && body.destDir.trim()) ? body.destDir.trim() : '';
    const archiveBase = resolveAllowedArchiveDest(customDest);
    if (!archiveBase) return json(res, { ok: false, error: 'Invalid destination folder' }, 403);
    fs.mkdirSync(archiveBase, { recursive: true });
    // Silently clean up any leftover .part_* temp files from an earlier interrupted power-off/rebuild
    try {
      for (const entry of fs.readdirSync(archiveBase)) {
        if (/\.part_[0-9a-f]{8}$/i.test(entry)) {
          try { fs.unlinkSync(path.join(archiveBase, entry)); } catch (_) {}
        }
      }
    } catch (_) {}
    const comp = await getCompanion();
    const serial = comp ? null : await getActiveSerial();
    const mtp = (!comp && !serial) ? await getMtpDevice() : null;
    if (!comp && !serial && !mtp) return json(res, { ok: false, error: 'Phone not connected' });

    const jobId = String(Date.now()) + '_' + Math.random().toString(36).slice(2, 7);
    global._archiveJobs = global._archiveJobs || new Map();
    const job = {
      id: jobId,
      done: false,
      cancelled: false,
      total: paths.length,
      archived: 0,
      totalBytes: Number(body.totalBytes) || 0,
      transferredBytes: 0,
      freedBytes: 0,
      currentFile: path.posix.basename(paths[0] || ''),
      movedPaths: [],
      startedAt: Date.now(),
      speedBps: 0,
      channel: (conn.getStatusSnapshot() && conn.getStatusSnapshot().channel) || 'wifi-direct',
      destDir: archiveBase,
      error: null
    };
    global._archiveJobs.set(jobId, job);

    // Pre-allocate unique destination paths BEFORE spawning 2 parallel workers (prevents same-basename race!)
    const reservedNames = new Set();
    const tasks = paths.map((rp) => {
      const dstDir = customDest
        ? archiveBase
        : path.join(archiveBase, sanitizeWinName(path.posix.basename(path.posix.dirname(rp)) || 'Misc'));
      fs.mkdirSync(dstDir, { recursive: true });
      const base = sanitizeWinName(path.posix.basename(rp));
      const ext = path.extname(base);
      const stem = ext ? base.slice(0, -ext.length) : base;
      let dst = path.join(dstDir, base);
      let n = 1;
      while (fs.existsSync(dst) || reservedNames.has(dst.toLowerCase())) {
        dst = path.join(dstDir, `${stem}_${n++}${ext}`);
      }
      reservedNames.add(dst.toLowerCase());
      return { rp, dst };
    });

    (async () => {
      const queue = tasks.slice();
      const stNow = conn.getStatusSnapshot();
      const isUsbFast = stNow && (stNow.channel === 'usb-companion' || stNow.channel === 'usb-tether');
      // Over Wi-Fi, 1 sequential stream avoids half-duplex radio contention and finishes the first video 2x faster!
      const concurrency = (mtp || !isUsbFast) ? 1 : Math.min(2, queue.length);
      async function worker() {
        while (queue.length && !job.cancelled) {
          const item = queue.shift();
          if (!item) break;
          const { rp, dst } = item;
          job.currentFile = path.posix.basename(rp);
          let ok = false;
          if (comp) {
            ok = await companionDownloadToFile(rp, dst, (chunkLen) => {
              job.transferredBytes = Math.max(0, job.transferredBytes + chunkLen);
              const elapsedSec = Math.max(0.25, (Date.now() - job.startedAt) / 1000);
              job.speedBps = Math.round(job.transferredBytes / elapsedSec);
            });
          } else if (serial) {
            ok = (await runAdb(['-s', serial, 'pull', rp, dst], 600000)).ok;
            if (ok && fs.existsSync(dst)) job.transferredBytes += fs.statSync(dst).size;
          } else if (mtp) {
            const wpdReady = await probeWpdUsb(false);
            if (wpdReady) {
              ok = await wpdPullFile(rp, dst, (chunkLen) => {
                job.transferredBytes = Math.max(0, job.transferredBytes + chunkLen);
                const elapsedSec = Math.max(0.25, (Date.now() - job.startedAt) / 1000);
                job.speedBps = Math.round(job.transferredBytes / elapsedSec);
              });
            }
            if (!ok) {
              ok = !!(await sendMtpCmd(`PULL|${sanitizePipeArg(rp)}|${sanitizePipeArg(dst)}`, 600000)).ok;
              if (ok && fs.existsSync(dst)) job.transferredBytes += fs.statSync(dst).size;
            }
          }
          if (ok && fs.existsSync(dst) && fs.statSync(dst).size > 0) {
            const fsz = fs.statSync(dst).size;
            let delOk = true;
            if (!body.keepOnPhone) {
              delOk = false;
              if (comp) {
                const dr = await companionJson('POST', '/delete', { paths: [rp] }, 30000);
                delOk = !!(dr && dr.ok && (dr.deleted === undefined || dr.deleted > 0));
              } else if (serial) {
                const ar = await runAdb(['-s', serial, 'shell', `rm -rf ${shQuote(rp)}`], 20000);
                delOk = !!(ar && ar.ok);
              } else if (mtp) {
                // Silent native WPD COM delete — ZERO Windows Explorer "Confirm File Delete" popup!
                delOk = await wpdDeleteFile(rp);
                if (!delOk) {
                  const mr = await sendMtpCmd(`DELETE|${sanitizePipeArg(rp)}`, 15000);
                  delOk = !!(mr && mr.ok);
                }
              }
              if (delOk) invalidateDirCache(path.posix.dirname(rp));
            }
            if (delOk) {
              job.freedBytes += fsz;
              job.archived += 1;
              job.movedPaths.push(rp);
            } else {
              job.error = 'Copied to PC, but could not remove original from phone';
            }
          }
        }
      }
      try {
        await Promise.all(Array.from({ length: concurrency }, () => worker()));
      } catch (e) {
        job.error = String(e && e.message ? e.message : e);
      } finally {
        job.done = true;
        broadcastSse('archive', { jobId, done: true, archived: job.archived, freedBytes: job.freedBytes });
        setTimeout(() => { try { global._archiveJobs.delete(jobId); } catch (_) {} }, 120000);
      }
    })();

    return json(res, { ok: true, jobId });
  }

  if (p === '/api/archive-cancel' && req.method === 'POST') {
    const body = await readJsonBody(req);
    const job = global._archiveJobs && global._archiveJobs.get(String(body.jobId || ''));
    if (job) job.cancelled = true;
    return json(res, { ok: !!job });
  }

  if (p === '/api/archive-status') {
    const id = urlObj.searchParams.get('id') || '';
    const job = global._archiveJobs && global._archiveJobs.get(id);
    if (!job) return json(res, { ok: false, error: 'Job not found' });
    return json(res, { ok: true, ...job, remaining: Math.max(0, job.total - job.archived) });
  }

  if (p === '/api/scan-start' && req.method === 'POST') {
    const scanId = String(Date.now());
    const pcHost = getPcLanIp();
    global._scanSessions = global._scanSessions || new Map();
    global._scanStates = global._scanStates || new Map();
    global._scanSessions.set(scanId, []);
    global._scanStates.set(scanId, { state: 'active', updatedAt: Date.now() });
    global._activePhoneScanId = scanId;
    const comp = await getCompanion();
    if (comp) {
      const r = await companionJson('POST', '/scan-doc', { scanId }, 8000);
      if (r && r.ok) return json(res, { ok: true, scanId });
    }
    const serial = await getActiveSerial();
    if (serial) {
      const ar = await runAdb(['-s', serial, 'shell', 'am', 'start', '-n', 'com.talqaphone.app/.ScanDocActivity', '--es', 'scanId', scanId, '--es', 'pcHost', pcHost, '--ei', 'pcPort', String(PORT), '--es', 'token', companionState.token || ''], 8000);
      if (ar.ok) return json(res, { ok: true, scanId });
    }
    global._scanStates.set(scanId, { state: 'cancelled', updatedAt: Date.now() });
    global._activePhoneScanId = '';
    return json(res, { ok: false, error: 'Phone not connected' });
  }

  if (p === '/api/scan-cancel' && req.method === 'POST') {
    const body = await readJsonBody(req).catch(() => ({}));
    const scanId = String((body && body.scanId) || urlObj.searchParams.get('id') || global._activePhoneScanId || '');
    global._scanStates = global._scanStates || new Map();
    if (scanId) global._scanStates.set(scanId, { state: 'cancelled', updatedAt: Date.now() });
    global._activePhoneScanId = '';
    const comp = await getCompanion();
    if (comp) {
      companionJson('POST', '/scan-cancel', { scanId }, 3000).catch(() => {});
    }
    return json(res, { ok: true });
  }

  if (p === '/api/scan-state' && req.method === 'POST') {
    const tok = req.headers['x-talqa-token'] || '';
    if (!safeTokenEqual(tok, companionState.token)) {
      res.writeHead(401); res.end(); return;
    }
    const rawScanId = urlObj.searchParams.get('scanId') || '';
    const scanId = rawScanId.replace(/[^a-zA-Z0-9_-]/g, '').slice(0, 64);
    const st = (urlObj.searchParams.get('state') || 'cancelled').toLowerCase();
    global._scanStates = global._scanStates || new Map();
    if (scanId) {
      global._scanStates.set(scanId, { state: st, updatedAt: Date.now() });
      if (st !== 'active' && global._activePhoneScanId === scanId) {
        global._activePhoneScanId = '';
      }
    }
    return json(res, { ok: true });
  }

  if (p === '/api/scan-upload' && req.method === 'POST') {
    const tok = req.headers['x-talqa-token'] || '';
    if (!safeTokenEqual(tok, companionState.token)) {
      res.writeHead(401); res.end(); return;
    }
    const rawScanId = urlObj.searchParams.get('scanId') || 'default';
    const scanId = rawScanId.replace(/[^a-zA-Z0-9_-]/g, '').slice(0, 64) || 'default';
    const buf = await readBody(req, 32 * 1024 * 1024);
    if (!buf || buf.length < 500) { res.writeHead(400); res.end(); return; }
    const scanDir = path.join(CACHE_DIR, 'scans');
    fs.mkdirSync(scanDir, { recursive: true });
    global._scanSessions = global._scanSessions || new Map();
    const list = global._scanSessions.get(scanId) || [];
    const idx = list.length;
    const fpath = path.join(scanDir, `${scanId}_${idx}.jpg`);
    fs.writeFileSync(fpath, buf);
    list.push(fpath);
    global._scanSessions.set(scanId, list);
    return json(res, { ok: true, index: idx });
  }

  if (p === '/api/scan-poll') {
    const scanId = urlObj.searchParams.get('id') || '';
    const list = (global._scanSessions && global._scanSessions.get(scanId)) || [];
    const stObj = global._scanStates && global._scanStates.get(scanId);
    return json(res, {
      ok: true,
      phoneState: stObj ? stObj.state : 'idle',
      pages: list.map((_, idx) => ({ index: idx, url: `/api/scan-page?id=${encodeURIComponent(scanId)}&idx=${idx}` }))
    });
  }

  if (p === '/api/scan-page') {
    const scanId = urlObj.searchParams.get('id') || '';
    const idx = parseInt(urlObj.searchParams.get('idx') || '0', 10);
    const list = (global._scanSessions && global._scanSessions.get(scanId)) || [];
    const fpath = list[idx];
    if (!fpath || !fs.existsSync(fpath)) { res.writeHead(404); res.end(); return; }
    res.writeHead(200, { 'Content-Type': 'image/jpeg', 'Cache-Control': 'no-store' });
    safeStreamFile(res, fpath);
    return;
  }

  if (p === '/api/scan-copy-image' && req.method === 'POST') {
    const buf = await readBody(req, 32 * 1024 * 1024);
    if (!buf || buf.length < 100) return json(res, { ok: false, error: 'Empty image' });
    const scanDir = path.join(CACHE_DIR, 'scans');
    fs.mkdirSync(scanDir, { recursive: true });
    const outPath = path.join(scanDir, 'clip_scan_' + Date.now() + '.jpg');
    fs.writeFileSync(outPath, buf);
    const ok = await copyImageToClipboard(outPath);
    setTimeout(() => { try { fs.unlinkSync(outPath); } catch (_) {} }, 15000);
    return json(res, { ok });
  }

  if (p === '/api/scan-ocr' && req.method === 'POST') {
    const reqLang = (urlObj.searchParams.get('lang') || 'auto').toLowerCase();
    const buf = await readBody(req, 32 * 1024 * 1024);
    if (!buf || buf.length < 100) return json(res, { ok: false, error: 'Empty image' });
    const scanDir = path.join(CACHE_DIR, 'scans');
    fs.mkdirSync(scanDir, { recursive: true });
    const imgPath = path.join(scanDir, 'ocr_' + Date.now() + '_' + crypto.randomBytes(3).toString('hex') + '.jpg');
    fs.writeFileSync(imgPath, buf);

    const psScript = `
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8
Add-Type -AssemblyName System.Runtime.WindowsRuntime
$asTaskGeneric = ([System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object { $_.Name -eq 'AsTask' -and $_.GetParameters().Count -eq 1 -and $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation\`1' })[0]
function Await($WinRtTask, $ResultType) {
  $asTask = $asTaskGeneric.MakeGenericMethod($ResultType)
  $netTask = $asTask.Invoke($null, @($WinRtTask))
  $netTask.Wait(-1) | Out-Null
  return $netTask.Result
}
[Windows.Storage.StorageFile, Windows.Storage, ContentType = WindowsRuntime] | Out-Null
[Windows.Graphics.Imaging.BitmapDecoder, Windows.Graphics.Imaging, ContentType = WindowsRuntime] | Out-Null
[Windows.Graphics.Imaging.SoftwareBitmap, Windows.Graphics.Imaging, ContentType = WindowsRuntime] | Out-Null
[Windows.Media.Ocr.OcrEngine, Windows.Foundation, ContentType = WindowsRuntime] | Out-Null
[Windows.Globalization.Language, Windows.Globalization, ContentType = WindowsRuntime] | Out-Null

$file = Await ([Windows.Storage.StorageFile]::GetFileFromPathAsync($env:TALQA_OCR_IMG)) ([Windows.Storage.StorageFile])
$stream = Await ($file.OpenAsync([Windows.Storage.FileAccessMode]::Read)) ([Windows.Storage.Streams.IRandomAccessStream])
$decoder = Await ([Windows.Graphics.Imaging.BitmapDecoder]::CreateAsync($stream)) ([Windows.Graphics.Imaging.BitmapDecoder])
$bmp = Await ($decoder.GetSoftwareBitmapAsync()) ([Windows.Graphics.Imaging.SoftwareBitmap])
$avail = [Windows.Media.Ocr.OcrEngine]::AvailableRecognizerLanguages
$arLang = $avail | Where-Object { $_.LanguageTag -like 'ar*' } | Select-Object -First 1
$enLang = $avail | Where-Object { $_.LanguageTag -like 'en*' } | Select-Object -First 1

function RunOcr($langObj) {
  if (-not $langObj) { return '' }
  $eng = [Windows.Media.Ocr.OcrEngine]::TryCreateFromLanguage($langObj)
  if (-not $eng) { return '' }
  $res = Await ($eng.RecognizeAsync($bmp)) ([Windows.Media.Ocr.OcrResult])
  if (-not $res -or -not $res.Lines) { return '' }
  return (($res.Lines | ForEach-Object { $_.Text }) -join "\`n").Trim()
}

$mode = $env:TALQA_OCR_LANG
$outText = ''
$usedLang = ''
if ($mode -eq 'ar' -and $arLang) {
  $outText = RunOcr $arLang; $usedLang = $arLang.LanguageTag
} elseif ($mode -eq 'en' -and $enLang) {
  $outText = RunOcr $enLang; $usedLang = $enLang.LanguageTag
} else {
  $tAr = RunOcr $arLang
  $tEn = RunOcr $enLang
  $arChars = ([regex]::Matches($tAr, '[\\u0600-\\u06FF]')).Count
  if ($arChars -ge 4 -and $tAr.Length -ge ($tEn.Length * 0.45)) {
    $outText = $tAr; $usedLang = if ($arLang) { $arLang.LanguageTag } else { 'ar' }
  } elseif ($tEn.Length -gt 0) {
    $outText = $tEn; $usedLang = if ($enLang) { $enLang.LanguageTag } else { 'en' }
  } else {
    $outText = $tAr; $usedLang = if ($arLang) { $arLang.LanguageTag } else { 'auto' }
  }
}
$stream.Dispose()
Write-Output (@{ ok = $true; lang = $usedLang; text = $outText } | ConvertTo-Json -Compress)
`;
    const result = await new Promise((resolve) => {
      execFile('powershell.exe', ['-NoProfile', '-NonInteractive', '-ExecutionPolicy', 'Bypass', '-Command', psScript], {
        windowsHide: true,
        timeout: 18000,
        maxBuffer: 4 * 1024 * 1024,
        env: Object.assign({}, process.env, { TALQA_OCR_IMG: imgPath, TALQA_OCR_LANG: reqLang })
      }, (err, stdout, stderr) => {
        try { fs.unlinkSync(imgPath); } catch (_) {}
        if (err) return resolve({ ok: false, error: (stderr || err.message || 'OCR failed').trim().slice(0, 180) });
        try {
          const lines = String(stdout || '').trim().split(/\r?\n/).filter(Boolean);
          const parsed = JSON.parse(lines[lines.length - 1] || '{}');
          resolve(parsed);
        } catch (e) {
          resolve({ ok: false, error: 'Failed to parse OCR output' });
        }
      });
    });
    return json(res, result);
  }

  if (p === '/api/pc-media') {
    const data = await getPcNowPlayingMedia();
    return json(res, data);
  }

  if (p === '/api/pc-media-seek' && req.method === 'POST') {
    const body = await readJsonBody(req, 4096);
    const sec = Math.max(0, Number(body && body.sec) || 0);
    const ok = await seekPcNowPlayingMedia(sec);
    return json(res, { ok });
  }

  if (p === '/api/media-tick') {
    const comp = await getCompanion();
    if (comp) {
      const r = await companionJson('GET', '/media-version', null, 2500);
      if (r && r.ok && r.sig) {
        const changed = !!(global._lastMediaSig && global._lastMediaSig !== r.sig);
        global._lastMediaSig = r.sig;
        if (changed) invalidateDirCache();
        return json(res, { ok: true, changed, sig: r.sig });
      }
    }
    const serial = await getActiveSerial();
    if (serial) {
      const out = await runAdb(['-s', serial, 'shell', 'stat -c %Y /sdcard/DCIM/Camera /sdcard/Pictures/Screenshots 2>/dev/null'], 2500);
      if (out.ok) {
        const sig = (out.out || '').trim().replace(/\s+/g, ':');
        const changed = !!(global._lastMediaSig && global._lastMediaSig !== sig);
        global._lastMediaSig = sig;
        if (changed) invalidateDirCache();
        return json(res, { ok: true, changed, sig });
      }
    }
    return json(res, { ok: false, changed: false });
  }

  if (p === '/api/albums') {
    const now = Date.now();
    const fresh = urlObj.searchParams.get('fresh') === '1';
    const diskAlbumsPath = path.join(CACHE_DIR, 'albums_cache.json');
    const mergeAlbumsList = (rawAlbums) => {
      if (!Array.isArray(rawAlbums)) return [];
      const upperScore = (s) => (String(s || '').match(/[A-Z]/g) || []).length;
      const byKey = new Map();
      for (const a of rawAlbums) {
        if (!a || !a.path) continue;
        const cleanPath = String(a.path).replace(/\/+$/, '');
        const key = cleanPath.toLowerCase();
        if (key === '/sdcard/dcim' || key === '/sdcard/android/media') continue;
        if (/\/thumb\.jpg$/i.test(a.coverPath || '')) continue;
        if (/sticker/i.test(a.name || '') || /sticker/i.test(cleanPath)) continue;
        const cnt = Number(a.count) || 0;
        const vCnt = typeof a.videoCount === 'number' ? a.videoCount : (a.isVideo ? cnt : 0);
        const lTime = Number(a.latestTime) || 0;
        const lVidTime = Number(a.latestVideoTime) || 0;
        const existing = byKey.get(key);
        if (!existing) {
          byKey.set(key, {
            ...a,
            path: cleanPath,
            count: cnt,
            videoCount: vCnt,
            latestTime: lTime,
            latestVideoTime: lVidTime,
            _bestPathScore: upperScore(cleanPath),
            _bestPathCnt: cnt
          });
        } else {
          const newScore = upperScore(cleanPath);
          if (newScore > existing._bestPathScore || (newScore === existing._bestPathScore && cnt > existing._bestPathCnt)) {
            existing.path = cleanPath;
            existing.name = a.name || existing.name;
            existing._bestPathScore = newScore;
            existing._bestPathCnt = cnt;
          }
          existing.count += cnt;
          existing.videoCount += vCnt;
          if (lTime > existing.latestTime && a.coverPath) {
            existing.latestTime = lTime;
            existing.coverPath = a.coverPath;
            existing.isVideo = !!a.isVideo;
          }
          if (lVidTime > existing.latestVideoTime && a.videoCoverPath) {
            existing.latestVideoTime = lVidTime;
            existing.videoCoverPath = a.videoCoverPath;
          }
        }
      }
      const merged = Array.from(byKey.values()).map(x => {
        const { _bestPathScore, _bestPathCnt, ...rest } = x;
        return rest;
      });
      merged.sort((a, b) => (b.latestTime || 0) - (a.latestTime || 0));
      return merged;
    };
    if (!fresh && !global._albumsCache) {
      try {
        if (fs.existsSync(diskAlbumsPath)) {
          const saved = JSON.parse(fs.readFileSync(diskAlbumsPath, 'utf8'));
          if (saved && Array.isArray(saved.albums) && saved.albums.length) {
            global._albumsCache = { ts: saved.ts || 0, albums: mergeAlbumsList(saved.albums) };
          }
        }
      } catch (_) {}
    }
    const saveAlbumsCache = (albs) => {
      global._albumsCache = { ts: Date.now(), albums: mergeAlbumsList(albs) };
      fsp.writeFile(diskAlbumsPath, JSON.stringify(global._albumsCache)).catch(() => {});
    };
    const refreshAlbumsBg = () => {
      if (global._albumsRefreshing) return;
      global._albumsRefreshing = true;
      getCompanion().then(async (c) => {
        if (!c) return;
        const r = await companionJson('GET', '/albums', null, 10000);
        if (r && r.ok && Array.isArray(r.albums)) {
          saveAlbumsCache(r.albums);
        }
      }).catch(() => {}).finally(() => { global._albumsRefreshing = false; });
    };
    if (!fresh && global._albumsCache && (now - global._albumsCache.ts < 300000)) {
      if (now - global._albumsCache.ts > 30000) refreshAlbumsBg();
      return sendGzipJson(req, res, { ok: true, albums: global._albumsCache.albums, cached: true });
    }
    const comp = await getCompanion();
    if (comp) {
      const r = await companionJson('GET', '/albums', null, 10000);
      if (r && r.ok && Array.isArray(r.albums)) {
        const clean = mergeAlbumsList(r.albums);
        saveAlbumsCache(clean);
        return sendGzipJson(req, res, { ok: true, albums: clean });
      }
    }
    const serial = await getActiveSerial();
    if (serial) {
      const sh = `
        for base in /sdcard/DCIM /sdcard/Pictures /sdcard/Download /sdcard/Movies /sdcard/Android/media; do
          [ -d "$base" ] || continue
          find "$base" -maxdepth 4 -type d 2>/dev/null
        done | while IFS= read -r d; do
          case "$d" in /sdcard/DCIM|/sdcard/Android/media|*/.*|*Sticker*|*sticker*|*Sent*|*Private*) continue;; esac
          cnt=0; newest=""; isv=0
          for f in $(ls -1t "$d" 2>/dev/null); do
            p="$d/$f"
            [ -f "$p" ] || continue
            case "$f" in thumb.jpg|albumart*|.*) continue;; esac
            case "$f" in
              *.jpg|*.JPG|*.jpeg|*.JPEG|*.png|*.PNG|*.webp|*.WEBP|*.heic|*.HEIC|*.gif|*.GIF)
                cnt=$((cnt+1)); [ -z "$newest" ] && newest="$p"
                ;;
              *.mp4|*.MP4|*.mov|*.MOV|*.mkv|*.MKV|*.webm|*.WEBM|*.3gp|*.3GP)
                cnt=$((cnt+1)); [ -z "$newest" ] && { newest="$p"; isv=1; }
                ;;
            esac
          done
          if [ "$cnt" -gt 0 ] && [ -n "$newest" ]; then
            ts=$(stat -c %Y "$newest" 2>/dev/null || echo 0)
            printf '%s\t%s\t%s\t%s\t%s\n' "$ts" "$cnt" "$isv" "$d" "$newest"
          fi
        done
      `;
      const out = await runAdb(['-s', serial, 'shell', sh], 12000);
      if (out.ok && out.out) {
        const albums = [];
        for (const line of out.out.split(/\r?\n/)) {
          const parts = line.trim().split('\t');
          if (parts.length < 5) continue;
          const [ts, cnt, isv, dirPath, coverPath] = parts;
          const name = path.posix.basename(dirPath) || 'Storage';
          albums.push({
            name,
            path: dirPath,
            count: parseInt(cnt, 10) || 1,
            coverPath,
            isVideo: isv === '1',
            latestTime: (parseInt(ts, 10) || 0) * 1000
          });
        }
        const mergedAdb = mergeAlbumsList(albums);
        saveAlbumsCache(mergedAdb);
        return sendGzipJson(req, res, { ok: true, albums: mergedAdb });
      }
    }
    return json(res, { ok: false, albums: [], error: 'Phone not connected' });
  }

  if (p === '/api/list') {
    const rawDir = (urlObj.searchParams.get('dir') || '/sdcard/Download').trim();
    const isSpecialDir = rawDir === '__all_media__' || rawDir === '__all_videos__';
    const dir = isSpecialDir ? rawDir : normalizeSdPath(rawDir);
    if (!dir) return json(res, { ok: false, error: 'Invalid directory path' }, 400);
    const fresh = urlObj.searchParams.get('fresh') === '1';
    const cached = dirListCache.get(dir);
    if (!fresh && cached && (Date.now() - cached.ts < 300000)) {
      attachCachedDirStats(cached.items);
      sendGzipJson(req, res, { ok: true, dir, items: cached.items, cached: true });
      // Stale-While-Revalidate: return in 1ms and silently refresh if older than 15s!
      if ((Date.now() - cached.ts > 15000) && !dirListInflight.has(dir)) {
        const bgP = (async () => {
          try {
            const c = await getCompanion();
            if (!c) return;
            const ep = (dir === '__all_media__' || dir === '__all_videos__')
              ? `/all-media?type=${dir === '__all_videos__' ? 'video' : 'all'}`
              : `/list?dir=${encodeURIComponent(dir)}`;
            const r = await companionJson('GET', ep, null, 8000);
            if (r && r.ok && Array.isArray(r.items)) {
              for (const it of r.items) { if (it && !it.isDir && it.size > 0) fileSizeCache.set(it.path, it.size); }
              attachCachedDirStats(r.items);
              if (!isSpecialDir) folderMetaCache.set(dir, { ts: Date.now(), ...computeDirStatsFromItems(r.items) });
              dirListCache.set(dir, { ts: Date.now(), items: r.items });
            }
          } catch (_) {}
          finally { dirListInflight.delete(dir); }
        })();
        dirListInflight.set(dir, bgP);
      } else if (!conn.isCompanionAlive()) {
        getActiveSerial().then(s => { if (s) bulkSyncDirThumbs(s, dir, cached.items).catch(() => {}); }).catch(() => {});
      }
      return;
    }
    const comp = await getCompanion();
    if (comp) {
      if (dir === '__all_media__' || dir === '__all_videos__') {
        const typ = dir === '__all_videos__' ? 'video' : 'all';
        const r = await companionJson('GET', `/all-media?type=${typ}`, null, 10000);
        if (r && r.ok && Array.isArray(r.items)) {
          for (const it of r.items) { if (it && !it.isDir && it.size > 0) fileSizeCache.set(it.path, it.size); }
          dirListCache.set(dir, { ts: Date.now(), items: r.items });
          return sendGzipJson(req, res, { ok: true, dir, items: r.items });
        }
        return json(res, { ok: false, items: [], error: 'Failed to load media' });
      }
      const r = await companionJson('GET', `/list?dir=${encodeURIComponent(dir)}`, null, 8000);
      if (r && r.ok && Array.isArray(r.items)) {
        for (const it of r.items) { if (it && !it.isDir && it.size > 0) fileSizeCache.set(it.path, it.size); }
        attachCachedDirStats(r.items);
        folderMetaCache.set(dir, { ts: Date.now(), ...computeDirStatsFromItems(r.items) });
        dirListCache.set(dir, { ts: Date.now(), items: r.items });
        return sendGzipJson(req, res, { ok: true, dir, items: r.items });
      }
    }
    const serial = await getActiveSerial();
    if (serial) {
      if (dir === '__all_media__' || dir === '__all_videos__') {
        const vidsOnly = dir === '__all_videos__';
        const sh = vidsOnly
          ? "find /sdcard/DCIM /sdcard/Pictures /sdcard/Movies /sdcard/Download /sdcard/Android/media -maxdepth 5 -type f \\( -iname '*.mp4' -o -iname '*.mov' -o -iname '*.mkv' -o -iname '*.webm' -o -iname '*.3gp' \\) ! -path '*/.*' ! -path '*Sticker*' ! -path '*sticker*' -exec stat -c '%s\t%Y\t%n' {} + 2>/dev/null"
          : "find /sdcard/DCIM /sdcard/Pictures /sdcard/Movies /sdcard/Download /sdcard/Android/media -maxdepth 5 -type f \\( -iname '*.jpg' -o -iname '*.jpeg' -o -iname '*.png' -o -iname '*.webp' -o -iname '*.heic' -o -iname '*.gif' -o -iname '*.mp4' -o -iname '*.mov' -o -iname '*.mkv' -o -iname '*.webm' -o -iname '*.3gp' \\) ! -path '*/.*' ! -path '*Sticker*' ! -path '*sticker*' -exec stat -c '%s\t%Y\t%n' {} + 2>/dev/null";
        const out = await runAdb(['-s', serial, 'shell', sh], 15000);
        const items = [];
        if (out.out) {
          for (const line of out.out.split(/\r?\n/)) {
            const parts = line.trim().split('\t');
            if (parts.length < 3) continue;
            const sz = parseInt(parts[0], 10) || 0;
            const mt = (parseInt(parts[1], 10) || 0) * 1000;
            const fp = parts.slice(2).join('\t').replace(/^\/storage\/emulated\/0/, '/sdcard');
            const name = path.posix.basename(fp);
            const low = name.toLowerCase();
            if (low === 'thumb.jpg' || low.startsWith('albumart')) continue;
            const isVid = /\.(mp4|mov|mkv|webm|avi|3gp)$/i.test(low);
            items.push({ name, path: fp, isDir: false, size: sz, mtime: mt, kind: isVid ? 'video' : 'image' });
          }
          items.sort((a, b) => b.mtime - a.mtime);
        }
        dirListCache.set(dir, { ts: Date.now(), items });
        return sendGzipJson(req, res, { ok: true, dir, items });
      }
      const items = await fetchDirList(serial, dir);
      attachCachedDirStats(items);
      folderMetaCache.set(dir, { ts: Date.now(), ...computeDirStatsFromItems(items) });
      sendGzipJson(req, res, { ok: true, dir, items });
      return;
    }
    const mtp = await getMtpDevice();
    if (mtp) {
      const r = await sendMtpCmd('LIST|' + sanitizePipeArg(dir), 25000);
      if (r && r.ok && Array.isArray(r.items)) {
        const enriched = r.items.map((it) => {
          const isDir = !!it.isDir;
          const ext = isDir ? '' : path.extname(it.name || '').toLowerCase();
          let kind = isDir ? 'dir' : 'file';
          if (['.jpg', '.jpeg', '.png', '.webp', '.gif', '.bmp', '.heic'].includes(ext)) kind = 'image';
          else if (['.mp4', '.mkv', '.mov', '.webm', '.3gp'].includes(ext)) kind = 'video';
          else if (ext === '.pdf') kind = 'pdf';
          else if (['.mp3', '.wav', '.m4a', '.ogg', '.flac', '.aac'].includes(ext)) kind = 'audio';
          else if (ext === '.apk') kind = 'apk';
          const mtimeMs = (Number(it.mtime) || 0) * 1000;
          const date = mtimeMs > 0 ? new Date(mtimeMs).toISOString().slice(0, 16).replace('T', ' ') : '';
          return { name: it.name, path: it.path, isDir, kind, ext, size: Number(it.size) || 0, date, mtime: mtimeMs };
        });
        attachCachedDirStats(enriched);
        folderMetaCache.set(dir, { ts: Date.now(), ...computeDirStatsFromItems(enriched) });
        dirListCache.set(dir, { ts: Date.now(), items: enriched });
        return sendGzipJson(req, res, { ok: true, dir, items: enriched });
      }
    }
    return json(res, { ok: false, error: 'الموبايل غير متصل' });
  }

  if (p === '/api/folder-stats' && req.method === 'POST') {
    const body = await readJsonBody(req).catch(() => ({}));
    const rawDirs = Array.isArray(body && body.dirs) ? body.dirs : [];
    const fresh = !!(body && body.fresh);
    const dirs = [];
    const seen = new Set();
    for (const rd of rawDirs) {
      const norm = normalizeSdPath(String(rd || '').trim());
      if (norm && !seen.has(norm)) { seen.add(norm); dirs.push(norm); }
      if (dirs.length >= 60) break;
    }
    const stats = {};
    const missing = [];
    const now = Date.now();
    for (const d of dirs) {
      const fm = !fresh ? folderMetaCache.get(d) : null;
      if (fm && (now - fm.ts < 300000)) {
        stats[d] = { total: fm.total, files: fm.files, dirs: fm.dirs, photos: fm.photos, videos: fm.videos, audio: fm.audio };
      } else {
        missing.push(d);
      }
    }
    if (missing.length) {
    const comp = await getCompanion();
      if (comp) {
        let idx = 0;
        const concurrency = Math.min(6, missing.length);
        await Promise.all(Array.from({ length: concurrency }, async () => {
          while (idx < missing.length) {
            const d = missing[idx++];
            try {
              const r = await companionJson('GET', `/list?dir=${encodeURIComponent(d)}`, null, 6000);
              if (r && r.ok && Array.isArray(r.items)) {
                for (const it of r.items) { if (it && !it.isDir && it.size > 0) fileSizeCache.set(it.path, it.size); }
                const st = computeDirStatsFromItems(r.items);
                const ts = Date.now();
                folderMetaCache.set(d, { ts, ...st });
                dirListCache.set(d, { ts, items: r.items });
                stats[d] = st;
              }
            } catch (_) {}
          }
        }));
      } else {
        const serial = await getActiveSerial();
        if (serial) {
          let idx = 0;
          const concurrency = Math.min(4, missing.length);
          await Promise.all(Array.from({ length: concurrency }, async () => {
            while (idx < missing.length) {
              const d = missing[idx++];
              try {
                const items = await fetchDirList(serial, d);
                const st = computeDirStatsFromItems(items);
                folderMetaCache.set(d, { ts: Date.now(), ...st });
                stats[d] = st;
              } catch (_) {}
            }
          }));
        }
      }
    }
    return sendGzipJson(req, res, { ok: true, stats });
  }

  if (p === '/api/vthumb') {
    const name = urlObj.searchParams.get('name');
    const rawPath = urlObj.searchParams.get('path');
    const remotePath = rawPath ? normalizeSdPath(rawPath) : '';
    if (!name && !remotePath) { res.writeHead(400); res.end(); return; }
    if (rawPath && !remotePath) { res.writeHead(403); res.end(); return; }

    const cacheKey = 'vth_' + Buffer.from(remotePath || name).toString('base64url');
    const cacheFile = path.join(CACHE_DIR, cacheKey + '.jpg');
    const cachedBuf = await readCachedThumbAsync(cacheKey, cacheFile);
    if (cachedBuf) {
      sendJpegBuf(res, cachedBuf);
      return;
    }

    const comp = await getCompanion();
    if (comp && remotePath) {
      const r = await companionReq('GET', `/thumb?path=${encodeURIComponent(remotePath)}&video=1`, null, {}, 12000);
      if (r.ok && r.body.length > 200) {
        fsp.writeFile(cacheFile, r.body).catch(() => {});
        putRamThumb(cacheKey, r.body);
        sendJpegBuf(res, r.body);
        return;
      }
      res.writeHead(404); res.end(); return;
    }

    const serial = await getActiveSerial();
    if (!serial) { res.writeHead(503); res.end(); return; }

    let aborted = false;
    req.on('close', () => { aborted = true; });

    try {
      const lookupName = name || path.posix.basename(remotePath);
      const id = await getVideoId(serial, lookupName);
      if (!id || aborted) { if (!res.writableEnded) { res.writeHead(404); res.end(); } return; }
      const ok = await queuedPull(() => fastPullFile(serial, `/sdcard/Movies/.thumbnails/${id}.jpg`, cacheFile), () => aborted);
      if (!ok || aborted) { if (!res.writableEnded) { res.writeHead(404); res.end(); } return; }
      const buf = await readCachedThumbAsync(cacheKey, cacheFile);
      if (!buf) { if (!res.writableEnded) { res.writeHead(404); res.end(); } return; }
      sendJpegBuf(res, buf);
    } catch (_) {
      if (!res.writableEnded) { res.writeHead(404); res.end(); }
    }
    return;
  }

  if (p === '/api/thumb') {
    const remotePath = normalizeSdPath(urlObj.searchParams.get('path') || '');
    if (!remotePath) { res.writeHead(400); res.end(); return; }

    const ext = path.extname(remotePath).toLowerCase();
    const baseName = path.posix.basename(remotePath);
    const cacheKey = 'th_' + Buffer.from(remotePath).toString('base64url');
    const thumbCache = path.join(CACHE_DIR, cacheKey + '.jpg');
    const fullCache = path.join(CACHE_DIR, Buffer.from(remotePath).toString('base64url') + ext);

    const cachedBuf = await readCachedThumbAsync(cacheKey, thumbCache);
    if (cachedBuf) {
      sendJpegBuf(res, cachedBuf);
      return;
    }

    const comp = await getCompanion();
    if (comp) {
      const r = await companionReq('GET', `/thumb?path=${encodeURIComponent(remotePath)}&video=0`, null, {}, 10000);
      if (r.ok && r.body.length > 200) {
        fsp.writeFile(thumbCache, r.body).catch(() => {});
        putRamThumb(cacheKey, r.body);
        sendJpegBuf(res, r.body);
        return;
      }
      res.writeHead(404); res.end(); return;
    }

    if (fs.existsSync(fullCache)) {
      const resized = await makeSmallThumb(fullCache, thumbCache);
      const buf = resized ? await readCachedThumbAsync(cacheKey, thumbCache) : null;
      if (buf) {
        sendJpegBuf(res, buf);
        return;
      }
    }

    const serial = await getActiveSerial();
    if (!serial) {
      const mtp = await getMtpDevice();
      if (mtp) {
        const pr = await sendMtpCmd(`PULL|${sanitizePipeArg(remotePath)}|${sanitizePipeArg(fullCache)}`, 20000);
        if (pr && pr.ok && fs.existsSync(fullCache)) {
          const resized = await makeSmallThumb(fullCache, thumbCache);
          const buf = resized ? await readCachedThumbAsync(cacheKey, thumbCache) : null;
          if (buf) { sendJpegBuf(res, buf); return; }
          res.writeHead(200, { 'Content-Type': getMime(remotePath), 'Cache-Control': 'public, max-age=31536000, immutable' });
          safeStreamFile(res, fullCache);
          return;
        }
        res.writeHead(404); res.end(); return;
      }
      res.writeHead(503); res.end(); return;
    }

    let aborted = false;
    req.on('close', () => { aborted = true; });

    try {
      // 1st choice (FASTEST ~12KB 256px): Android 16 stores ALL image thumbnails in /sdcard/Pictures/.thumbnails!
      const imgId = await getImageId(serial, baseName);
      if (aborted) return;
      if (imgId) {
        const gotThumb = await queuedPull(() => fastPullFile(serial, `/sdcard/Pictures/.thumbnails/${imgId}.jpg`, thumbCache), () => aborted);
        if (aborted) return;
        const buf = gotThumb ? readCachedThumb(cacheKey, thumbCache) : null;
        if (buf) {
          sendJpegBuf(res, buf);
          return;
        }
      }

      // 2nd choice: EXIF embedded JPEG thumbnail from first 64KB
      if (ext === '.jpg' || ext === '.jpeg') {
        const head = await queuedPull(() => readHead64K(serial, remotePath), () => aborted);
        if (aborted) return;
        const exifThumb = extractExifThumb(head);
        if (exifThumb) {
          try { fs.writeFileSync(thumbCache, exifThumb); } catch (_) {}
          putRamThumb(cacheKey, exifThumb);
          sendJpegBuf(res, exifThumb);
          return;
        }
      }

      // 3rd choice: pull full file, shrink to 260px ~12KB JPEG, serve tiny thumb
      await queuedPull(() => fastPullFile(serial, remotePath, fullCache), () => aborted);
      if (aborted || !fs.existsSync(fullCache)) { if (!res.writableEnded) { res.writeHead(404); res.end(); } return; }
      const resized = await makeSmallThumb(fullCache, thumbCache);
      const buf = resized ? readCachedThumb(cacheKey, thumbCache) : null;
      if (buf) {
        sendJpegBuf(res, buf);
      } else {
        res.writeHead(200, { 'Content-Type': getMime(remotePath), 'Cache-Control': 'public, max-age=31536000, immutable' });
        safeStreamFile(res, fullCache);
      }
    } catch (_) {
      if (!res.writableEnded) { res.writeHead(500); res.end(); }
    }
    return;
  }

  if (p === '/api/prewarm-video') {
    const remotePath = normalizeSdPath(urlObj.searchParams.get('path') || '');
    if (!remotePath) return json(res, { ok: false }, 400);
    prewarmVideoMeta(remotePath).catch(() => {});
    return json(res, { ok: true });
  }

  if (p === '/api/preview') {
    const remotePath = normalizeSdPath(urlObj.searchParams.get('path') || '');
    if (!remotePath) { res.writeHead(400); res.end(); return; }

    const ext = path.extname(remotePath).toLowerCase();
    const mime = getMime(remotePath);
    const isDownload = urlObj.searchParams.get('download') === '1';
    const wantFit = urlObj.searchParams.get('fit') === '1' && !isDownload;
    const isImgExt = ['.jpg', '.jpeg', '.png', '.webp', '.gif', '.bmp', '.heic'].includes(ext);
    const isVidExt = ['.mp4', '.mov', '.mkv', '.webm', '.3gp'].includes(ext);
    const isCacheableExt = isImgExt || ['.pdf', '.mp3', '.m4a', '.wav', '.ogg', '.aac', '.txt', '.json', '.xml', '.csv', '.md', '.html', '.doc', '.docx', '.xls', '.xlsx', '.ppt', '.pptx'].includes(ext);
    const cacheName = Buffer.from(remotePath).toString('base64url') + ext;
    const localCache = path.join(CACHE_DIR, cacheName);
    const hdKey = 'hd_' + Buffer.from(remotePath).toString('base64url');
    const hdCache = path.join(CACHE_DIR, hdKey + '.jpg');

    if (wantFit) {
      const hdBuf = await readCachedThumbAsync(hdKey, hdCache);
      if (hdBuf) {
        sendJpegBuf(res, hdBuf);
        return;
      }
    }

    // Instant 1ms RAM hit for video head (0..256KB) & tail (moov atom) Range requests!
    if (!isDownload && isVidExt && req.headers.range && tryServeVideoRangeFromRam(req, res, remotePath, mime)) {
      return;
    }

    const comp = await getCompanion();
    if (comp) {
      if (wantFit) {
        let vp = viewInFlight.get(remotePath);
        if (!vp) {
          vp = companionReq('GET', `/view?path=${encodeURIComponent(remotePath)}&max=1600`, null, {}, 15000)
            .finally(() => { viewInFlight.delete(remotePath); });
          viewInFlight.set(remotePath, vp);
        }
        const vr = await vp;
        if (vr.ok && vr.body.length > 500) {
          const ct = (vr.headers && vr.headers['content-type']) || 'image/jpeg';
          if (ct.includes('jpeg')) {
            fsp.writeFile(hdCache, vr.body).catch(() => {});
            putRamThumb(hdKey, vr.body);
          }
          res.writeHead(200, {
            'Content-Type': ct,
            'Content-Length': vr.body.length,
            'Cache-Control': 'public, max-age=31536000, immutable'
          });
          res.end(vr.body);
          return;
        }
      }

      if (!wantFit && !isDownload && !req.headers.range && isCacheableExt && fs.existsSync(localCache)) {
        try {
          const st = fs.statSync(localCache);
          if (st.size > 0) {
            res.writeHead(200, {
              'Content-Type': mime,
              'Content-Length': st.size,
              'Accept-Ranges': 'bytes',
              'Cache-Control': 'public, max-age=31536000, immutable'
            });
            safeStreamFile(res, localCache);
            return;
          }
        } catch (_) {}
      }

      const hdrs = { 'X-Talqa-Token': comp.token || '' };
      let isOpenRangeZero = false;
      if (req.headers.range) {
        const mOpen = /^bytes=(\d+)-$/.exec(req.headers.range.trim());
        if (mOpen) {
          const st = parseInt(mOpen[1], 10) || 0;
          isOpenRangeZero = (st === 0 && isVidExt);
          // 256KB fast initial probe (finds moov 2x faster), then 4MB smooth streaming chunks (4x fewer round-trips!)
          const chunkSpan = st === 0 ? (256 * 1024) : (4 * 1024 * 1024);
          hdrs['Range'] = `bytes=${st}-${st + chunkSpan - 1}`;
        } else {
          hdrs['Range'] = req.headers.range;
        }
      }
      const shouldCacheFull = !wantFit && !isDownload && !req.headers.range && isCacheableExt;
      const proxyStream = (skipTunnel) => {
        const { opts, usedTunnel } = makePhoneHttpOptions(`/file?path=${encodeURIComponent(remotePath)}`, 'GET', hdrs, 300000, skipTunnel);
        let gotHdr = false;
        const proxyReq = http.request(opts, (proxyRes) => {
          gotHdr = true;
          const cLen = parseInt(proxyRes.headers['content-length'] || '0', 10) || 0;
          const outHdrs = {
            'Content-Type': proxyRes.headers['content-type'] || mime,
            'Accept-Ranges': 'bytes'
          };
          if (proxyRes.headers['content-length']) outHdrs['Content-Length'] = proxyRes.headers['content-length'];
          if (proxyRes.headers['content-range']) outHdrs['Content-Range'] = proxyRes.headers['content-range'];
          if (isDownload) {
            outHdrs['Content-Disposition'] = contentDispositionHeader(path.posix.basename(remotePath));
          } else {
            outHdrs['Cache-Control'] = isCacheableExt ? 'public, max-age=31536000, immutable' : 'public, max-age=3600';
          }
          res.writeHead(proxyRes.statusCode || 200, outHdrs);

          // Passively populate videoMetaCache on first 256KB probe & prewarm tail moov atom in parallel!
          let captureHead = isOpenRangeZero && proxyRes.statusCode === 206 && cLen > 0 && cLen <= VIDEO_HEAD_BYTES;
          let headChunks = captureHead ? [] : null;
          if (isOpenRangeZero && proxyRes.headers['content-range']) {
            const crm = /bytes\s+0-(\d+)\/(\d+)/i.exec(proxyRes.headers['content-range']);
            if (crm) {
              const totalSz = parseInt(crm[2], 10) || 0;
              if (totalSz > VIDEO_HEAD_BYTES && !(videoMetaCache.get(remotePath) && videoMetaCache.get(remotePath).tailBuf)) {
                const tailStart = Math.max(0, totalSz - VIDEO_TAIL_BYTES);
                companionReq('GET', `/file?path=${encodeURIComponent(remotePath)}`, null, { Range: `bytes=${tailStart}-${totalSz - 1}` }, 10000)
                  .then((rt) => {
                    if (rt && rt.ok && rt.body && rt.body.length) {
                      putVideoMeta(remotePath, { totalSize: totalSz, tailStart, tailBuf: rt.body, mime: outHdrs['Content-Type'] });
                    }
                  }).catch(() => {});
              }
            }
          }

          let cacheWs = null;
          let cachePart = '';
          if (shouldCacheFull && proxyRes.statusCode === 200 && cLen > 0 && cLen <= 20 * 1024 * 1024) {
            cachePart = localCache + '.part_' + crypto.randomBytes(4).toString('hex');
            cacheWs = fs.createWriteStream(cachePart, { highWaterMark: 262144 });
            cacheWs.on('error', () => { try { fs.unlinkSync(cachePart); } catch (_) {} cacheWs = null; });
          }
          if (cacheWs || headChunks) {
            let received = 0;
            proxyRes.on('data', (c) => {
              received += c.length;
              if (cacheWs) cacheWs.write(c);
              if (headChunks) headChunks.push(c);
            });
            proxyRes.on('end', () => {
              if (headChunks && proxyRes.complete && received === cLen) {
                const crm = /bytes\s+0-(\d+)\/(\d+)/i.exec(proxyRes.headers['content-range'] || '');
                const totalSz = crm ? (parseInt(crm[2], 10) || received) : received;
                putVideoMeta(remotePath, { totalSize: totalSz, headBuf: Buffer.concat(headChunks), mime: outHdrs['Content-Type'] });
              }
              if (cacheWs) {
                cacheWs.end(() => {
                  if (proxyRes.complete && received === cLen) {
                    try {
                      if (fs.existsSync(localCache)) fs.unlinkSync(localCache);
                      fs.renameSync(cachePart, localCache);
                    } catch (_) { try { fs.unlinkSync(cachePart); } catch (_) {} }
                  } else {
                    try { fs.unlinkSync(cachePart); } catch (_) {}
                  }
                });
              }
            });
            proxyRes.on('aborted', () => { if (cacheWs) try { cacheWs.destroy(); fs.unlinkSync(cachePart); } catch (_) {} });
          }
          proxyRes.on('error', () => { if (!res.writableEnded) res.end(); });
          proxyRes.pipe(res);
        });
        proxyReq.on('timeout', () => { try { proxyReq.destroy(); } catch (_) {} if (!res.headersSent) { res.writeHead(504); res.end(); } });
        proxyReq.on('error', () => {
          if (!gotHdr && usedTunnel && !skipTunnel && companionState.phoneIp && companionState.phoneIp !== 'remote') {
            proxyStream(true);
            return;
          }
          if (!res.headersSent) { res.writeHead(502); res.end(); }
        });
        req.on('close', () => {
          try { proxyReq.destroy(); } catch (_) {}
          if (cacheWs) { try { cacheWs.destroy(); } catch (_) {} try { fs.unlinkSync(cachePart); } catch (_) {} cacheWs = null; }
        });
        proxyReq.end();
      };
      proxyStream(false);
      return;
    }

    const serial = await getActiveSerial();
    if (!serial) {
      const mtp = await getMtpDevice();
      if (mtp) {
        const extM = path.extname(remotePath).toLowerCase();
        const localM = path.join(CACHE_DIR, Buffer.from(remotePath).toString('base64url') + extM);
        if (!fs.existsSync(localM)) {
          const pr = await sendMtpCmd(`PULL|${sanitizePipeArg(remotePath)}|${sanitizePipeArg(localM)}`, 60000);
          if (!pr || !pr.ok || !fs.existsSync(localM)) { res.writeHead(404); res.end(); return; }
        }
        const stat = fs.statSync(localM);
        const hdrs = { 'Content-Type': getMime(remotePath), 'Content-Length': stat.size, 'Accept-Ranges': 'bytes' };
        if (urlObj.searchParams.get('download') === '1') {
          hdrs['Content-Disposition'] = contentDispositionHeader(path.posix.basename(remotePath));
        }
        res.writeHead(200, hdrs);
        safeStreamFile(res, localM);
        return;
      }
      res.writeHead(503); res.end(); return;
    }

    // INSTANT LIVE BYTE-RANGE STREAMING FOR VIDEOS
    if (!isDownload && ['.mp4', '.mov', '.mkv', '.webm'].includes(ext) && !fs.existsSync(localCache)) {
      try {
        let totalSize = fileSizeCache.get(remotePath);
        if (!totalSize) {
          const sr = await runAdb(['-s', serial, 'shell', `stat -c %s ${shQuote(remotePath)}`], 5000);
          totalSize = parseInt((sr.out || '').trim(), 10);
          if (!totalSize || isNaN(totalSize)) { res.writeHead(404); res.end(); return; }
          fileSizeCache.set(remotePath, totalSize);
        }

        const range = req.headers.range;
        let start = 0;
        let end = totalSize - 1;
        if (range) {
          const mR = /^bytes=(\d*)-(\d*)$/i.exec(range.trim());
          start = mR && mR[1] !== '' ? parseInt(mR[1], 10) : NaN;
          const span = start === 0 ? (512 * 1024) : (1024 * 1024);
          end = mR && mR[2] !== '' ? parseInt(mR[2], 10) : Math.min((isNaN(start) ? 0 : start) + span - 1, totalSize - 1);
          if (isNaN(start) && mR && mR[2] !== '') {
            const suffix = parseInt(mR[2], 10);
            start = Math.max(0, totalSize - suffix);
            end = totalSize - 1;
          }
          if (isNaN(start) || start < 0 || start >= totalSize || end < start) {
            res.writeHead(416, { 'Content-Range': `bytes */${totalSize}` });
            res.end();
            return;
          }
          end = Math.min(end, totalSize - 1);
          res.writeHead(206, {
            'Content-Range': `bytes ${start}-${end}/${totalSize}`,
            'Accept-Ranges': 'bytes',
            'Content-Length': (end - start) + 1,
            'Content-Type': mime
          });
        } else {
          res.writeHead(200, {
            'Content-Type': mime,
            'Accept-Ranges': 'bytes',
            'Content-Length': totalSize
          });
        }

        const needBytes = (end - start) + 1;
        const safeQ = shQuote(remotePath);
        const BS = 65536;
        const skipBlocks = Math.floor(start / BS);
        let skipRem = start % BS;
        const countBlocks = Math.ceil((skipRem + needBytes) / BS);
        const cmd = start === 0
          ? `dd if=${safeQ} bs=${BS} count=${countBlocks} 2>/dev/null`
          : `dd if=${safeQ} bs=${BS} skip=${skipBlocks} count=${countBlocks} 2>/dev/null`;
        const child = spawn(ADB_EXE, ['-s', serial, 'exec-out', cmd], { windowsHide: true });
        let sent = 0;
        const stopChild = () => { try { child.kill(); } catch (_) {} };
        req.on('close', stopChild);
        res.on('drain', () => { try { child.stdout.resume(); } catch (_) {} });

        child.stdout.on('data', (chunk) => {
          if (res.destroyed) { stopChild(); return; }
          if (skipRem > 0) {
            if (chunk.length <= skipRem) { skipRem -= chunk.length; return; }
            chunk = chunk.subarray(skipRem);
            skipRem = 0;
          }
          const remain = needBytes - sent;
          if (remain <= 0) { stopChild(); return; }
          if (chunk.length >= remain) {
            res.end(chunk.subarray(0, remain));
            sent += remain;
            stopChild();
          } else {
            const okWrite = res.write(chunk);
            sent += chunk.length;
            if (!okWrite) { try { child.stdout.pause(); } catch (_) {} }
          }
        });
        child.on('close', () => { if (!res.writableEnded) res.end(); });
        child.on('error', () => { if (!res.writableEnded) res.end(); });
        return;
      } catch (_) {
        if (!res.headersSent) res.writeHead(500);
        if (!res.writableEnded) res.end();
        return;
      }
    }

    try {
      if (!req.headers.range && !fs.existsSync(localCache)) {
        const knownSize = fileSizeCache.get(remotePath);
        const hdrs = {
          'Content-Type': mime,
          'Accept-Ranges': 'bytes',
          'Cache-Control': isDownload ? 'no-store' : (isImgExt ? 'public, max-age=31536000, immutable' : 'public, max-age=3600')
        };
        if (knownSize > 0) hdrs['Content-Length'] = knownSize;
        if (isDownload) hdrs['Content-Disposition'] = contentDispositionHeader(path.posix.basename(remotePath));

        const partFile = localCache + '.part_' + crypto.randomBytes(4).toString('hex');
        const ws = (!knownSize || knownSize <= 25 * 1024 * 1024) ? fs.createWriteStream(partFile, { highWaterMark: 262144 }) : null;
        if (ws) ws.on('error', () => { try { fs.unlinkSync(partFile); } catch (_) {} });

        const child = spawn(ADB_EXE, ['-s', serial, 'exec-out', `cat ${shQuote(remotePath)}`], { windowsHide: true });
        let sentAny = false;
        let bytes = 0;
        req.on('close', () => { try { child.kill(); } catch (_) {} if (ws) { try { ws.destroy(); fs.unlinkSync(partFile); } catch (_) {} } });
        child.stdout.on('data', (chunk) => {
          if (!sentAny) {
            sentAny = true;
            if (!res.headersSent) res.writeHead(200, hdrs);
          }
          bytes += chunk.length;
          if (ws) ws.write(chunk);
          if (!res.destroyed) {
            const okW = res.write(chunk);
            if (!okW) { try { child.stdout.pause(); } catch (_) {} }
          }
        });
        res.on('drain', () => { try { child.stdout.resume(); } catch (_) {} });
        child.on('close', (code) => {
          if (!sentAny && !res.headersSent) { res.writeHead(404); res.end(); }
          else if (!res.writableEnded) res.end();
          if (ws) {
            ws.end(() => {
              if (code === 0 && bytes > 0 && (!knownSize || bytes === knownSize)) {
                try {
                  if (fs.existsSync(localCache)) fs.unlinkSync(localCache);
                  fs.renameSync(partFile, localCache);
                } catch (_) { try { fs.unlinkSync(partFile); } catch (_) {} }
              } else {
                try { fs.unlinkSync(partFile); } catch (_) {}
              }
            });
          }
        });
        child.on('error', () => {
          if (!res.headersSent) res.writeHead(500);
          if (!res.writableEnded) res.end();
          if (ws) { try { ws.destroy(); fs.unlinkSync(partFile); } catch (_) {} }
        });
        return;
      }

      const ok = await ensurePulled(serial, remotePath, localCache);
      if (!ok || !fs.existsSync(localCache)) { res.writeHead(404); res.end(); return; }
      const stat = fs.statSync(localCache);

      // Support HTTP Range for smooth video seeking in preview
      const range = req.headers.range;
      if (range) {
        const mR = /^bytes=(\d*)-(\d*)$/i.exec(range.trim());
        let start = mR && mR[1] !== '' ? parseInt(mR[1], 10) : NaN;
        let end = mR && mR[2] !== '' ? parseInt(mR[2], 10) : stat.size - 1;
        if (isNaN(start) && mR && mR[2] !== '') {
          const suffix = parseInt(mR[2], 10);
          start = Math.max(0, stat.size - suffix);
          end = stat.size - 1;
        }
        if (isNaN(start) || start < 0 || start >= stat.size || end < start) {
          res.writeHead(416, { 'Content-Range': `bytes */${stat.size}` });
          res.end();
          return;
        }
        end = Math.min(end, stat.size - 1);
        res.writeHead(206, {
          'Content-Range': `bytes ${start}-${end}/${stat.size}`,
          'Accept-Ranges': 'bytes',
          'Content-Length': (end - start) + 1,
          'Content-Type': mime
        });
        const rs = fs.createReadStream(localCache, { start, end });
        rs.on('error', () => { if (!res.writableEnded) res.end(); });
        res.on('close', () => { try { rs.destroy(); } catch (_) {} });
        rs.pipe(res);
      } else {
        const hdrs = {
          'Content-Type': mime,
          'Accept-Ranges': 'bytes',
          'Content-Length': stat.size,
          'Cache-Control': 'public, max-age=3600'
        };
        if (urlObj.searchParams.get('download') === '1') {
          hdrs['Content-Disposition'] = contentDispositionHeader(path.posix.basename(remotePath));
        }
        res.writeHead(200, hdrs);
        safeStreamFile(res, localCache);
      }
    } catch (_) {
      res.writeHead(500);
      res.end();
    }
    return;
  }

  if (p === '/api/pull' && req.method === 'POST') {
    const body = await readJsonBody(req);
    const rawList = body.paths || (body.path ? [body.path] : []);
    const paths = rawList.map(normalizeSdPath).filter(rp => rp && rp !== '/sdcard');
    if (!paths.length) return json(res, { ok: false, error: 'مسار غير صالح' }, 400);
    const comp = await getCompanion();
    if (comp) {
      for (const rp of paths) {
        await companionDownloadToFile(rp, path.join(DOWNLOAD_DIR, sanitizeWinName(path.posix.basename(rp))));
      }
      if (body.openFolder !== false) {
        const ex = spawn('explorer.exe', [DOWNLOAD_DIR], { detached: true, stdio: 'ignore' });
        ex.on('error', () => {});
        ex.unref();
      }
      return json(res, { ok: true, count: paths.length, folder: DOWNLOAD_DIR });
    }
    const serial = await getActiveSerial();
    if (!serial) {
      const mtp = await getMtpDevice();
      if (mtp) {
        let pulled = 0;
        for (const rp of paths) {
          const dst = path.join(DOWNLOAD_DIR, sanitizeWinName(path.posix.basename(rp)));
          const pr = await sendMtpCmd(`PULL|${sanitizePipeArg(rp)}|${sanitizePipeArg(dst)}`, 60000);
          if (pr && pr.ok) pulled++;
        }
        if (pulled > 0 && body.openFolder !== false) {
          const ex = spawn('explorer.exe', [DOWNLOAD_DIR], { detached: true, stdio: 'ignore' });
          ex.on('error', () => {});
          ex.unref();
        }
        return json(res, { ok: pulled > 0, count: pulled, folder: DOWNLOAD_DIR });
      }
      return json(res, { ok: false, error: 'الموبايل غير متصل' });
    }
    for (const rp of paths) {
      await runAdb(['-s', serial, 'pull', rp, path.join(DOWNLOAD_DIR, sanitizeWinName(path.posix.basename(rp)))], 120000);
    }
    if (body.openFolder !== false) {
      const ex = spawn('explorer.exe', [DOWNLOAD_DIR], { detached: true, stdio: 'ignore' });
      ex.on('error', () => {});
      ex.unref();
    }
    json(res, { ok: true, count: paths.length, folder: DOWNLOAD_DIR });
    return;
  }

  if (p === '/api/copy-to-pc' && req.method === 'POST') {
    const body = await readJsonBody(req);
    const paths = (body.paths || []).map(normalizeSdPath).filter(rp => rp && rp !== '/sdcard');
    if (!paths.length) return json(res, { ok: false, error: 'No files selected' });
    const comp = await getCompanion();
    const serial = comp ? null : await getActiveSerial();
    const mtp = (!comp && !serial) ? await getMtpDevice() : null;
    if (!comp && !serial && !mtp) return json(res, { ok: false, error: 'Phone not connected' });

    const clipRoot = path.join(CACHE_DIR, 'clip_files');
    const batchDir = path.join(clipRoot, String(Date.now()));
    fs.mkdirSync(batchDir, { recursive: true });
    try {
      const cutoff = Date.now() - 15 * 60 * 1000;
      for (const entry of fs.readdirSync(clipRoot)) {
        const ts = parseInt(entry, 10);
        if (ts && ts < cutoff) fs.rmSync(path.join(clipRoot, entry), { recursive: true, force: true });
      }
    } catch (_) {}

    const staged = [];
    for (const rp of paths) {
      const base = sanitizeWinName(path.posix.basename(rp));
      const dst = path.join(batchDir, base);
      const b64 = Buffer.from(rp).toString('base64url');
      const cached = path.join(CACHE_DIR, b64 + path.extname(rp));
      if (fs.existsSync(cached)) {
        try { fs.copyFileSync(cached, dst); } catch (_) {}
      }
      if (!fs.existsSync(dst)) {
        if (comp) await companionDownloadToFile(rp, dst);
        else if (serial) await runAdb(['-s', serial, 'pull', rp, dst], 120000);
        else if (mtp) await sendMtpCmd(`PULL|${sanitizePipeArg(rp)}|${sanitizePipeArg(dst)}`, 60000);
      }
      if (fs.existsSync(dst)) staged.push(dst);
    }

    if (!staged.length) return json(res, { ok: false, error: 'Failed to prepare files' });
    const singleImg = staged.length === 1 && /\.(jpg|jpeg|png|webp|bmp|gif)$/i.test(staged[0]);
    const ok = singleImg ? await copyImageToClipboard(staged[0]) : await copyFilesToClipboard(staged);
    if (ok && singleImg) {
      const hOut = await sendClipCmdRaw('GET_IMG|');
      if (hOut && (hOut.startsWith('IMG|') || hOut.startsWith('SAME|'))) {
        lastSyncedImgHash = hOut.split('|')[1] || lastSyncedImgHash;
        saveLastClipState();
      }
    }
    json(res, { ok, count: staged.length });
    return;
  }

  if (p === '/api/stage-files' && req.method === 'POST') {
    // Never starve active Archive transfers with speculative drag pre-staging!
    const hasActiveArchive = global._archiveJobs && Array.from(global._archiveJobs.values()).some(j => j && !j.done && !j.cancelled);
    if (hasActiveArchive) return json(res, { ok: false, files: [] });
    const body = await readJsonBody(req);
    const paths = (body.paths || []).map(normalizeSdPath).filter(rp => rp && rp !== '/sdcard').slice(0, 12);
    if (!paths.length) return json(res, { ok: false, files: [] });
    const activeDrag = urlObj.searchParams.get('active') === '1';
    const maxStageBytes = activeDrag ? (120 * 1024 * 1024) : (20 * 1024 * 1024);
    const comp = await getCompanion();
    const serial = comp ? null : await getActiveSerial();
    if (!comp && !serial) return json(res, { ok: false, files: [] });

    const stageDir = path.join(CACHE_DIR, 'drag_stage');
    fs.mkdirSync(stageDir, { recursive: true });

    const stageOne = (rp) => {
      if (stagingInFlight.has(rp)) return stagingInFlight.get(rp);
      const task = (async () => {
        try {
          const base = sanitizeWinName(path.posix.basename(rp));
          const b64 = Buffer.from(rp).toString('base64url');
          const subDir = path.join(stageDir, b64.slice(-12));
          try { fs.mkdirSync(subDir, { recursive: true }); } catch (_) {}
          const dst = path.join(subDir, base);
          if (fs.existsSync(dst) && fs.statSync(dst).size > 0) return dst;
          const cached = path.join(CACHE_DIR, b64 + path.extname(rp));
          if (fs.existsSync(cached) && fs.statSync(cached).size > 0) {
            try { fs.linkSync(cached, dst); } catch (_) { try { fs.copyFileSync(cached, dst); } catch (__) {} }
          }
          if (!fs.existsSync(dst) || fs.statSync(dst).size === 0) {
            if (comp) {
              // Check size first so speculative staging NEVER downloads 150MB videos over Wi-Fi!
              const hr = await companionReq('HEAD', `/file?path=${encodeURIComponent(rp)}`, null, {}, 2500);
              const cl = parseInt((hr && hr.headers && hr.headers['content-length']) || '0', 10) || 0;
              if (cl > maxStageBytes) return null;
              await companionDownloadToFile(rp, dst);
            } else {
              await runAdb(['-s', serial, 'pull', rp, dst], 60000);
            }
          }
          return (fs.existsSync(dst) && fs.statSync(dst).size > 0) ? dst : null;
        } catch (_) {
          return null;
        } finally {
          stagingInFlight.delete(rp);
        }
      })();
      stagingInFlight.set(rp, task);
      return task;
    };

    // Stage up to 2 files in parallel (keeps Wi-Fi responsive for thumbnails & UI!)
    const files = [];
    const queue = paths.slice();
    const workers = Array.from({ length: Math.min(2, queue.length) }, async () => {
      while (queue.length) {
        const rp = queue.shift();
        const f = await stageOne(rp);
        if (f) files.push(f);
      }
    });
    await Promise.all(workers);
    json(res, { ok: files.length > 0, files });
    return;
  }

  if (p === '/api/drop-outside' && req.method === 'POST') {
    const body = await readJsonBody(req);
    const paths = (body.paths || []).map(normalizeSdPath).filter(rp => rp && rp !== '/sdcard');
    if (!paths.length) return json(res, { ok: false, error: 'No files selected' });

    const targetRaw = await sendClipCmdRaw('DROP_TARGET');
    if (!targetRaw || targetRaw === 'NONE') return json(res, { ok: false, error: 'No drop target' });

    const comp = await getCompanion();
    const serial = comp ? null : await getActiveSerial();
    if (!comp && !serial) return json(res, { ok: false, error: 'Phone not connected' });

    const sepIdx = targetRaw.indexOf('|');
    const kind = sepIdx > 0 ? targetRaw.slice(0, sepIdx) : targetRaw;
    const val = sepIdx > 0 ? targetRaw.slice(sepIdx + 1).trim() : '';

    async function pullIntoDir(destDir) {
      const saved = [];
      for (const rp of paths) {
        const base = sanitizeWinName(path.posix.basename(rp));
        const ext = path.extname(base);
        const stem = ext ? base.slice(0, -ext.length) : base;
        let dst = path.join(destDir, base);
        let n = 1;
        while (fs.existsSync(dst)) { dst = path.join(destDir, `${stem} (${n++})${ext}`); }
        const b64 = Buffer.from(rp).toString('base64url');
        const cached = path.join(CACHE_DIR, b64 + path.extname(rp));
        if (fs.existsSync(cached)) {
          try { fs.copyFileSync(cached, dst); } catch (_) {}
        }
        if (!fs.existsSync(dst)) {
          if (comp) await companionDownloadToFile(rp, dst);
          else await runAdb(['-s', serial, 'pull', rp, dst], 120000);
        }
        if (fs.existsSync(dst)) saved.push(dst);
      }
      return saved;
    }

    if ((kind === 'DESKTOP' || kind === 'FOLDER') && val && fs.existsSync(val)) {
      const saved = await pullIntoDir(val);
      return json(res, { ok: saved.length > 0, mode: kind.toLowerCase(), target: path.basename(val), count: saved.length });
    }

    if (kind === 'PASTE' && val) {
      const clipRoot = path.join(CACHE_DIR, 'clip_files');
      const batchDir = path.join(clipRoot, String(Date.now()));
      fs.mkdirSync(batchDir, { recursive: true });
      const staged = await pullIntoDir(batchDir);
      if (!staged.length) return json(res, { ok: false, error: 'Failed to prepare files' });
      const copied = await copyFilesToClipboard(staged);
      if (copied) await sendClipCmd(`SEND_PASTE|${val}`);
      return json(res, { ok: copied, mode: 'paste', target: 'App', count: staged.length });
    }

    json(res, { ok: false, error: 'Unsupported drop target' });
    return;
  }

  if (p === '/api/copy-to-phone' && req.method === 'POST') {
    const body = await readJsonBody(req);
    const paths = (body.paths || []).map(normalizeSdPath).filter(rp => rp && rp !== '/sdcard');
    if (!paths.length) return json(res, { ok: false, error: 'No files selected' });
    const MAX_CLIP_BATCH = 150;
    const batch = paths.slice(0, MAX_CLIP_BATCH);
    const comp = await getCompanion();
    if (comp) {
      const r = await companionJson('POST', '/clip', { paths: batch }, 25000);
      return json(res, r);
    }
    const serial = await getActiveSerial();
    if (!serial) return json(res, { ok: false, error: 'Phone not connected' });

    // Auto-install standalone TalqaClip.apk on any new phone seamlessly (100% plug & play!)
    await ensureTalqaClipInstalled(serial);

    const b64 = Buffer.from(batch.join('\n'), 'utf8').toString('base64');
    const r = await runAdb([
      '-s', serial, 'shell',
      `am start -n com.talqaphone.clip/.ClipActivity --es paths_b64 "${b64}"`
    ], 10000);
    json(res, { ok: r.ok, count: batch.length });
    return;
  }

  if (p === '/api/push' && req.method === 'POST') {
    const dir = normalizeSdPath(urlObj.searchParams.get('dir') || '/sdcard/Download') || '/sdcard/Download';
    const rawName = (urlObj.searchParams.get('name') || ('file_' + Date.now())).replace(/\\/g, '/');
    const name = sanitizeWinName(path.posix.basename(rawName));
    const comp = await getCompanion();
    if (comp) {
      const reqLen = parseInt(req.headers['content-length'] || '0', 10) || 0;
      const isCloud = (conn.getStatusSnapshot().channel === 'remote-cloud');
      if (isCloud || reqLen >= 512 * 1024 || reqLen === 0) {
        const tmpDir = path.join(CACHE_DIR, 'up_' + Date.now() + '_' + crypto.randomBytes(6).toString('hex'));
        fs.mkdirSync(tmpDir, { recursive: true });
        const tmpFile = path.join(tmpDir, name);
        const streamedOk = await new Promise((resolve) => {
          const ws = fs.createWriteStream(tmpFile, { highWaterMark: 1024 * 1024 });
          req.on('aborted', () => { try { ws.destroy(); } catch (_) {} resolve(false); });
          req.on('close', () => { if (!req.complete) { try { ws.destroy(); } catch (_) {} resolve(false); } });
          req.pipe(ws);
          ws.on('finish', () => resolve(true));
          ws.on('error', () => resolve(false));
          req.on('error', () => resolve(false));
        });
        let ok = false;
        if (streamedOk) {
          ok = await companionUploadFile(tmpFile, dir, name);
        }
        try { fs.rmSync(tmpDir, { recursive: true, force: true }); } catch (_) {}
        evictFileCaches([`${dir.replace(/\/+$/, '')}/${name}`]);
        invalidateDirCache(dir);
        return json(res, { ok, name });
      }
      const hdrs = { 'Content-Type': 'application/octet-stream' };
      if (req.headers['content-length']) hdrs['Content-Length'] = req.headers['content-length'];
      const ok = await new Promise((resolve) => {
        const { opts } = makePhoneHttpOptions(`/upload?dir=${encodeURIComponent(dir)}&name=${encodeURIComponent(name)}`, 'POST', hdrs, 300000);
        const upReq = http.request(opts, (upRes) => {
          upRes.resume();
          resolve(upRes.statusCode >= 200 && upRes.statusCode < 300);
        });
        upReq.on('timeout', () => { try { upReq.destroy(); } catch (_) {} resolve(false); });
        upReq.on('error', () => { resolve(false); });
        req.on('aborted', () => { try { upReq.destroy(); } catch (_) {} resolve(false); });
        req.pipe(upReq);
      });
      evictFileCaches([`${dir.replace(/\/+$/, '')}/${name}`]);
      invalidateDirCache(dir);
      return json(res, { ok, name });
    }
    const serial = await getActiveSerial();
    const mtp = !serial ? await getMtpDevice() : null;
    if (!serial && !mtp) {
      return json(res, { ok: false, error: 'الموبايل غير متصل' });
    }

    const tmpDir = path.join(CACHE_DIR, 'up_' + Date.now() + '_' + crypto.randomBytes(6).toString('hex'));
    fs.mkdirSync(tmpDir, { recursive: true });
    const tmpFile = path.join(tmpDir, name);
    const streamedOk = await new Promise((resolve) => {
      const ws = fs.createWriteStream(tmpFile, { highWaterMark: 1024 * 1024 });
      req.pipe(ws);
      ws.on('finish', () => resolve(true));
      ws.on('error', () => resolve(false));
      req.on('error', () => resolve(false));
    });
    if (!streamedOk) {
      try { fs.rmSync(tmpDir, { recursive: true, force: true }); } catch (_) {}
      return json(res, { ok: false, error: 'فشل استلام الملف' });
    }
    if (serial) {
      const remoteDst = `${dir}/${name}`;
      const r = await runAdb(['-s', serial, 'push', tmpFile, remoteDst], 300000);
      if (r.ok) {
        const storageDst = remoteDst.replace(/^\/sdcard/, '/storage/emulated/0');
        runAdb(['-s', serial, 'shell', `am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d ${shQuote('file://' + storageDst)}`], 4000).catch(() => {});
      }
      try { fs.rmSync(tmpDir, { recursive: true, force: true }); } catch (_) {}
      evictFileCaches([remoteDst]);
      invalidateDirCache(dir);
      return json(res, { ok: r.ok, name });
    }
    const pr = await sendMtpCmd(`PUSH|${sanitizePipeArg(tmpFile)}|${sanitizePipeArg(dir)}`, 120000);
    try { fs.rmSync(tmpDir, { recursive: true, force: true }); } catch (_) {}
    evictFileCaches([`${dir.replace(/\/+$/, '')}/${name}`]);
    invalidateDirCache(dir);
    return json(res, { ok: !!(pr && pr.ok), name });
  }

  function evictFileCaches(paths) {
    for (const rp of paths) {
      fileSizeCache.delete(rp);
      videoMetaCache.delete(rp);
      const b64 = Buffer.from(rp).toString('base64url');
      thumbMemCache.delete('th_' + b64);
      thumbMemCache.delete('vth_' + b64);
      thumbMemCache.delete('hd_' + b64);
      try { fs.unlinkSync(path.join(CACHE_DIR, 'th_' + b64 + '.jpg')); } catch (_) {}
      try { fs.unlinkSync(path.join(CACHE_DIR, 'vth_' + b64 + '.jpg')); } catch (_) {}
      try { fs.unlinkSync(path.join(CACHE_DIR, 'hd_' + b64 + '.jpg')); } catch (_) {}
      try { fs.unlinkSync(path.join(CACHE_DIR, b64 + path.extname(rp))); } catch (_) {}
      try { fs.unlinkSync(path.join(CACHE_DIR, 'vp_src_' + b64 + path.extname(rp))); } catch (_) {}
    }
  }

  if (p === '/api/delete' && req.method === 'POST') {
    const body = await readJsonBody(req);
    const paths = (body.paths || []).map(normalizeSdPath).filter(rp => rp && rp !== '/sdcard');
    if (!paths.length) return json(res, { ok: false, error: 'مفيش ملفات محددة' });
    const comp = await getCompanion();
    if (comp) {
      const r = await companionJson('POST', '/delete', { paths }, 60000);
      evictFileCaches(paths);
      invalidateDirCache();
      return json(res, r);
    }
    const serial = await getActiveSerial();
    if (!serial) {
      const mtp = await getMtpDevice();
      if (mtp) {
        for (const rp of paths) {
          const okWpd = await wpdDeleteFile(rp);
          if (!okWpd) await sendMtpCmd(`DELETE|${sanitizePipeArg(rp)}`, 15000);
        }
        evictFileCaches(paths);
        invalidateDirCache();
        return json(res, { ok: true, deleted: paths.length });
      }
      return json(res, { ok: false, error: 'الموبايل غير متصل' });
    }

    const quoted = paths.map(rp => shQuote(rp));
    for (let i = 0; i < quoted.length; i += 25) {
      const batch = quoted.slice(i, i + 25).join(' ');
      await runAdb(['-s', serial, 'shell', `rm -rf ${batch}`], 30000);
    }
    evictFileCaches(paths);
    invalidateDirCache();
    json(res, { ok: true, deleted: paths.length });
    return;
  }

  if (p === '/api/screenshot' && req.method === 'POST') {
    const serial = await getActiveSerial();
    if (!serial) {
      if (conn.isCompanionAlive()) {
        return json(res, { ok: false, error: 'السكرين شوت من الكمبيوتر يحتاج USB أو Wireless ADB — أو خد سكرين شوت من الموبايل هيتنسخ تلقائياً' });
      }
      return json(res, { ok: false, error: 'الموبايل غير متصل عبر ADB' });
    }

    const outName = `Screen_${Date.now()}.png`;
    const outPath = path.join(DOWNLOAD_DIR, outName);

    const pngBuf = await new Promise((resolve) => {
      const child = spawn(ADB_EXE, ['-s', serial, 'exec-out', 'screencap', '-p'], { windowsHide: true });
      const chunks = [];
      const timer = setTimeout(() => { try { child.kill(); } catch (_) {} }, 8000);
      child.stdout.on('data', c => chunks.push(c));
      child.on('close', () => { clearTimeout(timer); resolve(Buffer.concat(chunks)); });
      child.on('error', () => { clearTimeout(timer); resolve(Buffer.alloc(0)); });
    });

    if (!pngBuf || pngBuf.length < 100) {
      return json(res, { ok: false, error: 'تعذر أخذ لقطة الشاشة' });
    }
    await fsp.writeFile(outPath, pngBuf);
    markRecentShot(outName, pngBuf);
    await copyImageToClipboard(outPath);
    const hOut = await sendClipCmdRaw('GET_IMG|');
    if (hOut && (hOut.startsWith('IMG|') || hOut.startsWith('SAME|'))) {
      lastSyncedImgHash = hOut.split('|')[1] || lastSyncedImgHash;
      saveLastClipState();
    }

    json(res, { ok: true, file: outName, path: outPath });
    return;
  }

  if (p === '/api/rename' && req.method === 'POST') {
    const body = await readJsonBody(req);
    const oldPath = normalizeSdPath(body.oldPath || '');
    const newName = (body.newName || '').trim().replace(/[\/\\:*?"<>|]/g, '');
    if (!oldPath || oldPath === '/sdcard' || !newName || newName === '.' || newName === '..') {
      return json(res, { ok: false, error: 'اسم غير صالح' });
    }
    const comp = await getCompanion();
    if (comp) {
      const r = await companionJson('POST', '/rename', { oldPath, newName }, 15000);
      evictFileCaches([oldPath]);
      invalidateDirCache();
      return json(res, r);
    }
    const serial = await getActiveSerial();
    if (!serial) {
      const mtp = await getMtpDevice();
      if (mtp) {
        const rr = await sendMtpCmd(`RENAME|${sanitizePipeArg(oldPath)}|${sanitizePipeArg(newName)}`, 15000);
        evictFileCaches([oldPath]);
        invalidateDirCache();
        return json(res, { ok: !!(rr && rr.ok), newName });
      }
      return json(res, { ok: false, error: 'الموبايل غير متصل' });
    }

    const parentDir = oldPath.slice(0, oldPath.lastIndexOf('/')) || '/sdcard';
    const newPath = `${parentDir}/${newName}`;
    const r = await runAdb(['-s', serial, 'shell', `[ ! -e ${shQuote(newPath)} ] && mv ${shQuote(oldPath)} ${shQuote(newPath)}`], 10000);
    evictFileCaches([oldPath]);
    invalidateDirCache(parentDir);
    json(res, { ok: r.ok, newPath, newName });
    return;
  }

  if (p === '/api/mkdir' && req.method === 'POST') {
    const body = await readJsonBody(req);
    const dir = normalizeSdPath(body.dir || '/sdcard/Download');
    const name = (body.name || '').trim().replace(/[\/\\:*?"<>|]/g, '');
    if (!dir || !name || name === '.' || name === '..') {
      return json(res, { ok: false, error: 'اسم الفولدر غير صالح' });
    }
    const comp = await getCompanion();
    if (comp) {
      const r = await companionJson('POST', '/mkdir', { dir, name }, 15000);
      invalidateDirCache(dir);
      return json(res, r);
    }
    const serial = await getActiveSerial();
    if (!serial) {
      const mtp = await getMtpDevice();
      if (mtp) {
        const mr = await sendMtpCmd(`MKDIR|${sanitizePipeArg(dir)}|${sanitizePipeArg(name)}`, 15000);
        invalidateDirCache(dir);
        return json(res, { ok: !!(mr && mr.ok), path: `${dir}/${name}` });
      }
      return json(res, { ok: false, error: 'الموبايل غير متصل' });
    }

    const full = `${dir}/${name}`;
    const r = await runAdb(['-s', serial, 'shell', `mkdir -p ${shQuote(full)}`], 10000);
    invalidateDirCache(dir);
    json(res, { ok: r.ok, path: full });
    return;
  }

  async function listExistingNames(serial, destDir) {
    const r = await runAdb(['-s', serial, 'shell', `ls -1A ${shQuote(destDir + '/')}`], 8000);
    const set = new Set();
    for (const line of r.out.split(/\r?\n/)) {
      const n = line.trim();
      if (n && !n.startsWith('ls:')) set.add(n);
    }
    return set;
  }

  function pickUniqueName(name, existingSet) {
    if (!existingSet.has(name)) {
      existingSet.add(name);
      return name;
    }
    const dot = name.lastIndexOf('.');
    const hasExt = dot > 0;
    const stem = hasExt ? name.slice(0, dot) : name;
    const ext = hasExt ? name.slice(dot) : '';
    let n = 1;
    let candidate = `${stem} - Copy${ext}`;
    while (existingSet.has(candidate)) {
      n++;
      candidate = `${stem} - Copy (${n})${ext}`;
    }
    existingSet.add(candidate);
    return candidate;
  }

  if (p === '/api/move' && req.method === 'POST') {
    const body = await readJsonBody(req);
    const paths = (body.paths || []).map(normalizeSdPath).filter(rp => rp && rp !== '/sdcard');
    const destDir = normalizeSdPath(body.destDir || '');
    if (!paths.length || !destDir) {
      return json(res, { ok: false, error: 'مسار غير صالح للنقل' });
    }
    const comp = await getCompanion();
    if (comp) {
      const r = await companionJson('POST', '/move', { paths, destDir }, 60000);
      invalidateDirCache();
      return json(res, r);
    }
    const serial = await getActiveSerial();
    if (!serial) {
      return json(res, { ok: false, error: 'النقل غير مدعوم في وضع MTP أو الموبايل غير متصل' });
    }

    const filtered = paths.filter(rp => {
      if (rp === destDir || destDir.startsWith(rp + '/')) return false;
      const parent = rp.slice(0, rp.lastIndexOf('/')) || '/sdcard';
      if (parent === destDir) return false;
      return true;
    });
    if (!filtered.length) return json(res, { ok: false, error: 'الملفات موجودة بالفعل في نفس الفولدر أو المسار غير صالح' });

    const existing = await listExistingNames(serial, destDir);
    const cmds = [];
    for (const rp of filtered) {
      const base = rp.slice(rp.lastIndexOf('/') + 1);
      const targetName = pickUniqueName(base, existing);
      const dst = `${destDir}/${targetName}`;
      cmds.push(`mv ${shQuote(rp)} ${shQuote(dst)}`);
    }

    let failedErr = '';
    for (let i = 0; i < cmds.length; i += 20) {
      const batch = cmds.slice(i, i + 20).join(' && ');
      const r = await runAdb(['-s', serial, 'shell', batch], 60000);
      if (!r.ok && (r.err || r.out)) failedErr = (r.err || r.out).trim();
    }
    evictFileCaches(filtered);
    invalidateDirCache();
    if (failedErr) return json(res, { ok: false, error: 'تعذر نقل بعض الملفات: ' + failedErr });
    json(res, { ok: true, moved: filtered.length, destDir });
    return;
  }

  if (p === '/api/copy' && req.method === 'POST') {
    const body = await readJsonBody(req);
    const paths = (body.paths || []).map(normalizeSdPath).filter(rp => rp && rp !== '/sdcard');
    const destDir = normalizeSdPath(body.destDir || '');
    if (!paths.length || !destDir) {
      return json(res, { ok: false, error: 'مسار غير صالح للنسخ' });
    }
    const comp = await getCompanion();
    if (comp) {
      const r = await companionJson('POST', '/copy', { paths, destDir }, 60000);
      invalidateDirCache(destDir);
      return json(res, r);
    }
    const serial = await getActiveSerial();
    if (!serial) {
      return json(res, { ok: false, error: 'النسخ غير مدعوم في وضع MTP أو الموبايل غير متصل' });
    }

    const filtered = paths.filter(rp => rp !== destDir && !destDir.startsWith(rp + '/'));
    if (!filtered.length) return json(res, { ok: false, error: 'لا يمكن نسخ الفولدر داخل نفسه' });

    const existing = await listExistingNames(serial, destDir);
    const cmds = [];
    for (const rp of filtered) {
      const base = rp.slice(rp.lastIndexOf('/') + 1);
      const targetName = pickUniqueName(base, existing);
      const dst = `${destDir}/${targetName}`;
      cmds.push(`cp -r ${shQuote(rp)} ${shQuote(dst)}`);
    }

    let failedErr = '';
    for (let i = 0; i < cmds.length; i += 10) {
      const batch = cmds.slice(i, i + 10).join(' && ');
      const r = await runAdb(['-s', serial, 'shell', batch], 120000);
      if (!r.ok && (r.err || r.out)) failedErr = (r.err || r.out).trim();
    }
    invalidateDirCache(destDir);
    if (failedErr) return json(res, { ok: false, error: 'تعذر نسخ بعض الملفات: ' + failedErr });
    json(res, { ok: true, copied: filtered.length, destDir });
    return;
  }

  res.writeHead(404);
  res.end('Not found');
}

server.keepAliveTimeout = 65000;
server.on('error', (err) => {
  console.error('[Server Error]', err && err.code ? err.code : err);
  if (err && err.code === 'EADDRINUSE') process.exit(1);
});
server.listen(PORT, '0.0.0.0', () => {
  console.log(`TalqaPhone Premium UI running on http://127.0.0.1:${PORT} (LAN: ${getPcLanIp()}:${PORT})`);
  setTimeout(async () => {
    try {
      const serial = await getActiveSerial(true);
      if (!serial) return;
      await Promise.all([
        fetchDirList(serial, '/sdcard/DCIM/Camera').catch(() => {}),
        fetchDirList(serial, '/sdcard/Pictures').catch(() => {}),
        fetchDirList(serial, '/sdcard/Download').catch(() => {}),
        fetchDirList(serial, '/sdcard/Documents').catch(() => {}),
        fetchDirList(serial, '/sdcard').catch(() => {})
      ]);
      getImageId(serial, '_warm_').catch(() => {});
      getVideoId(serial, '_warm_').catch(() => {});
    } catch (_) {}
  }, 800);
});

// UDP LAN Auto-Discovery (8781 + 8782) is managed by connection_manager.js

// ==================== EMBEDDED H.264 WEBCODECS SCREEN MIRRORING ====================
function makeWsFrame(opcode, payloadBuf) {
  const len = payloadBuf.length;
  let header;
  if (len < 126) {
    header = Buffer.allocUnsafe(2);
    header[0] = 0x80 | opcode;
    header[1] = len;
  } else if (len < 65536) {
    header = Buffer.allocUnsafe(4);
    header[0] = 0x80 | opcode;
    header[1] = 126;
    header.writeUInt16BE(len, 2);
  } else {
    header = Buffer.allocUnsafe(10);
    header[0] = 0x80 | opcode;
    header[1] = 127;
    header.writeUInt32BE(0, 2);
    header.writeUInt32BE(len, 6);
  }
  return Buffer.concat([header, payloadBuf]);
}

function sendWs(sock, opcode, buf) {
  if (!sock || sock.destroyed || !sock.writable) return;
  try { sock.write(makeWsFrame(opcode, buf)); } catch (_) {}
}

function parseWsFrames(buf, onMessage, fragState) {
  let offset = 0;
  while (offset + 2 <= buf.length) {
    const b0 = buf[offset];
    const b1 = buf[offset + 1];
    const fin = (b0 & 0x80) !== 0;
    const opcode = b0 & 0x0f;
    const masked = (b1 & 0x80) !== 0;
    let len = b1 & 0x7f;
    let hdrLen = 2;
    if (len === 126) {
      if (offset + 4 > buf.length) break;
      len = buf.readUInt16BE(offset + 2);
      hdrLen = 4;
    } else if (len === 127) {
      if (offset + 10 > buf.length) break;
      const hi = buf.readUInt32BE(offset + 2);
      if (hi !== 0) throw new Error('WS frame too large');
      len = buf.readUInt32BE(offset + 6);
      hdrLen = 10;
    }
    const maskLen = masked ? 4 : 0;
    if (len > 16 * 1024 * 1024) {
      throw new Error('WS frame too large');
    }
    if (offset + hdrLen + maskLen + len > buf.length) break;
    const payload = Buffer.allocUnsafe(len);
    if (masked) {
      const mask = buf.subarray(offset + hdrLen, offset + hdrLen + 4);
      const dataStart = offset + hdrLen + 4;
      for (let i = 0; i < len; i++) payload[i] = buf[dataStart + i] ^ mask[i & 3];
    } else {
      buf.copy(payload, 0, offset + hdrLen, offset + hdrLen + len);
    }
    if (opcode >= 0x8) {
      onMessage(opcode, payload);
    } else if (fragState) {
      if (opcode !== 0x0) {
        if (fin) {
          fragState.opcode = 0;
          fragState.chunks = [];
          fragState.total = 0;
          onMessage(opcode, payload);
        } else {
          fragState.opcode = opcode;
          fragState.chunks = [payload];
          fragState.total = payload.length;
        }
      } else if (fragState.opcode) {
        fragState.total += payload.length;
        if (fragState.total > 16 * 1024 * 1024) throw new Error('WS fragmented message too large');
        fragState.chunks.push(payload);
        if (fin) {
          const full = Buffer.concat(fragState.chunks, fragState.total);
          const op = fragState.opcode;
          fragState.opcode = 0;
          fragState.chunks = [];
          fragState.total = 0;
          onMessage(op, full);
        }
      }
    } else {
      onMessage(opcode, payload);
    }
    offset += hdrLen + maskLen + len;
  }
  return buf.subarray(offset);
}

const activeStreamProcs = new Set();
let activeScreenSessionId = 0;

let activePcStreamKickFn = null;

function notifyActivePcStreamInput() {
  if (typeof activePcStreamKickFn === 'function') {
    try { activePcStreamKickFn(); } catch (_) {}
  }
}

const AGY_BRAIN_DIR = path.join(os.homedir(), '.gemini', 'antigravity', 'brain');
let agyMsgCache = { key: '', result: null };

function agyReadHeadText(filePath, maxBytes) {
  let fd = null;
  try {
    const st = fs.statSync(filePath);
    const toRead = Math.min(st.size || 0, maxBytes);
    if (toRead <= 0) return '';
    const buf = Buffer.allocUnsafe(toRead);
    fd = fs.openSync(filePath, 'r');
    const bytesRead = fs.readSync(fd, buf, 0, toRead, 0);
    return buf.slice(0, bytesRead).toString('utf8');
  } catch (_) {
    return '';
  } finally {
    if (fd !== null) try { fs.closeSync(fd); } catch (_) {}
  }
}

function agyReadTailText(filePath, maxBytes) {
  let fd = null;
  try {
    const st = fs.statSync(filePath);
    const total = st.size || 0;
    if (total <= 0) return '';
    const toRead = Math.min(total, maxBytes);
    const start = total - toRead;
    const buf = Buffer.allocUnsafe(toRead);
    fd = fs.openSync(filePath, 'r');
    const bytesRead = fs.readSync(fd, buf, 0, toRead, start);
    let str = buf.slice(0, bytesRead).toString('utf8');
    if (start > 0) {
      const nl = str.indexOf('\n');
      if (nl >= 0) str = str.slice(nl + 1);
    }
    return str;
  } catch (_) {
    return '';
  } finally {
    if (fd !== null) try { fs.closeSync(fd); } catch (_) {}
  }
}

function agyExtractUserText(raw) {
  const s = String(raw || '');
  const m = s.match(/<USER_REQUEST>\s*([\s\S]*?)\s*<\/USER_REQUEST>/i);
  return (m ? m[1] : s).trim();
}

function agyCleanModelMarkdown(raw) {
  return String(raw || '')
    .replace(/\[([^\]]+)\]\(file:\/\/\/[^)]+\)/g, '$1')
    .replace(/\n{3,}/g, '\n\n')
    .trim();
}

function agyDetectAppTag(textBlob, convDir) {
  let combined = String(textBlob || '');
  try {
    for (const mf of ['task.md', 'implementation_plan.md', 'walkthrough.md']) {
      const fp = path.join(convDir, mf);
      if (fs.existsSync(fp)) {
        combined += '\n' + agyReadHeadText(fp, 2048);
        break;
      }
    }
  } catch (_) {}
  const low = combined.toLowerCase();
  if (/talqaphone|tal2a|talqa\s*phone|talqa\s*app/.test(low)) return 'TalqaPhone';
  if (/com\.deen\.app|deen-app|تطبيق\s*deen|مصحف|mushaf|\bdeen\b/.test(low)) return 'Deen App';
  if (/threefingershot|notch\s*falcon|falcon\s*notch|notsh/.test(low)) return 'Notch Falcon';
  if (/com\.fasha|ky\s*bord|كيبورد|keyboard|7afza/.test(low)) return 'Keyboard';
  if (/gymlog/.test(low)) return 'GymLog';
  if (/boradat|motherboard|hardware|bios|قطع/.test(low)) return 'PC System';
  const pm = combined.match(/(?:MyRestoredProjects|F:)\\([A-Za-z0-9._-]{2,24})/i);
  if (pm && pm[1]) {
    const cand = pm[1].trim();
    if (!/^(Users|Windows|Program|Temp|MyRestoredProjects)$/i.test(cand)) return cand;
  }
  return 'General';
}

function agyFormatModelName(raw) {
  const s = String(raw || '').trim();
  if (!s) return '';
  const low = s.toLowerCase();
  const effortMatch = low.match(/(xhigh|extra|high|medium|med|low)$/);
  const effort = effortMatch ? effortMatch[1].replace(/^med$/, 'medium').replace(/^xhigh$/, 'Extra') : '';
  const cap = (w) => w ? (w.charAt(0).toUpperCase() + w.slice(1)) : '';
  let base = s;
  if (low.includes('neon')) base = 'Gemini 4 Neon';
  else if (low.includes('carbon')) base = 'Gemini 4 Carbon';
  else if (low.includes('hydrogen')) base = 'Gemini 4 Hydrogen';
  else if (low.includes('orchestrator')) base = 'Orchestrator';
  else {
    base = s.replace(/-(xhigh|extra|high|medium|med|low)$/i, '')
      .split(/[-_]+/)
      .map(cap)
      .join(' ');
  }
  return effort ? `${base} \u00b7 ${cap(effort)}` : base;
}

function agyExtractLiveStatus(lastEntry, isThinking) {
  if (!isThinking || !lastEntry) return '';
  const toolRaw = JSON.stringify(lastEntry.tool_name || lastEntry.tool_calls || lastEntry.type || '').toLowerCase();
  if (/edit_file|write_file|replace_file_content|multi_replace_file_content/.test(toolRaw)) return 'Editing source code...';
  if (/read_file|view_file|grep_search|find_by_name|list_dir/.test(toolRaw)) return 'Reading project files...';
  if (/run_command|command_status/.test(toolRaw)) return 'Running build & tests...';
  if (/search_web|read_url_content/.test(toolRaw)) return 'Searching documentation...';
  if (typeof lastEntry.thinking === 'string' && lastEntry.thinking.trim()) {
    const lines = lastEntry.thinking.split('\n').map(s => s.replace(/^[#*>\-\s]+/, '').trim()).filter(Boolean);
    if (lines.length > 0) {
      let s = lines[0];
      if (s.length > 64) s = s.slice(0, 61) + '...';
      return s;
    }
  }
  if (lastEntry.source === 'USER_EXPLICIT') return 'Analyzing your request...';
  return 'Working on your request...';
}

async function agyListBrainConvs() {
  if (!fs.existsSync(AGY_BRAIN_DIR)) return [];
  const ents = await fsp.readdir(AGY_BRAIN_DIR, { withFileTypes: true }).catch(() => []);
  const out = [];
  for (const ent of ents) {
    if (!ent.isDirectory()) continue;
    const id = ent.name;
    if (!/^[a-zA-Z0-9_-]{8,64}$/.test(id)) continue;
    const logsDir = path.join(AGY_BRAIN_DIR, id, '.system_generated', 'logs');
    const compactPath = path.join(logsDir, 'transcript.jsonl');
    const fullPath = path.join(logsDir, 'transcript_full.jsonl');
    const st = await fsp.stat(compactPath).catch(() => null);
    if (!st || !st.isFile() || st.size === 0) continue;
    out.push({ id, compactPath, fullPath, updatedAt: Math.round(st.mtimeMs || 0) });
  }
  out.sort((a, b) => b.updatedAt - a.updatedAt);
  return out;
}

async function agyReadMessages(convIdIn, limit = 50) {
  let convId = String(convIdIn || '').trim();
  if (!convId || convId === 'latest') {
    const convs = await agyListBrainConvs();
    convId = convs.length > 0 ? convs[0].id : '';
  }
  if (!convId || !/^[a-zA-Z0-9_-]{8,64}$/.test(convId)) {
    return { ok: false, error: 'No Antigravity conversation found' };
  }
  const logsDir = path.join(AGY_BRAIN_DIR, convId, '.system_generated', 'logs');
  const fullPath = path.join(logsDir, 'transcript_full.jsonl');
  const compactPath = path.join(logsDir, 'transcript.jsonl');
  const targetPath = fs.existsSync(fullPath) ? fullPath : compactPath;
  const st = await fsp.stat(targetPath).catch(() => null);
  if (!st) return { ok: false, error: 'Transcript not found' };

  const recentMod = (Date.now() - st.mtimeMs) < 90000;
  const cacheKey = `${convId}|${limit}|${st.size}|${Math.round(st.mtimeMs)}|${recentMod ? 1 : 0}`;
  if (agyMsgCache.key === cacheKey && agyMsgCache.result) {
    return agyMsgCache.result;
  }

  const tail = agyReadTailText(targetPath, 480000);
  const messages = [];
  let lastEntry = null;
  let activeModel = '';
  let contextUsed = 0;
  for (const ln of tail.split('\n')) {
    if (!ln.trim()) continue;
    try {
      const obj = JSON.parse(ln);
      lastEntry = obj;
      if (obj.model) activeModel = String(obj.model);
      if (typeof obj.input_tokens === 'number' || typeof obj.cache_read_tokens === 'number') {
        contextUsed = (Number(obj.input_tokens) || 0) + (Number(obj.cache_read_tokens) || 0) + (Number(obj.output_tokens) || 0);
      }
      if (obj.source === 'USER_EXPLICIT' && obj.type === 'USER_INPUT' && obj.content) {
        const txt = agyExtractUserText(obj.content);
        if (txt) messages.push({ id: obj.step_index || 0, role: 'user', text: txt, ts: obj.created_at || '' });
      } else if (obj.source === 'MODEL' && obj.type === 'PLANNER_RESPONSE' && obj.content) {
        const txt = agyCleanModelMarkdown(obj.content);
        if (txt) messages.push({ id: obj.step_index || 0, role: 'assistant', text: txt, ts: obj.created_at || '' });
      }
    } catch (_) {}
  }
  const lastDone = lastEntry && lastEntry.source === 'MODEL' && lastEntry.type === 'PLANNER_RESPONSE' && !!lastEntry.content;
  const isThinking = recentMod && !lastDone;
  const liveStatus = agyExtractLiveStatus(lastEntry, isThinking);
  const activeModelLabel = agyFormatModelName(activeModel);
  const contextMax = 1000000;
  const contextPct = Math.min(100, Math.round((contextUsed / contextMax) * 100));
  const sliced = messages.slice(-limit);
  const sig = `${convId}:${st.size}:${Math.round(st.mtimeMs)}:${isThinking ? 1 : 0}:${liveStatus}:${activeModel}:${contextPct}`;
  const result = {
    ok: true,
    conversationId: convId,
    isThinking,
    liveStatus,
    activeModel,
    activeModelLabel,
    contextUsed,
    contextMax,
    contextPct,
    sig,
    targetPath,
    messages: sliced
  };
  agyMsgCache = { key: cacheKey, result };
  return result;
}

server.on('upgrade', async (req, socket) => {
 try {
  if (req.url && req.url.startsWith('/tunnel')) {
    conn.handleTunnelUpgrade(req, socket);
    return;
  }
  if (req.url && req.url.startsWith('/ws-tunnel')) {
    conn.handleWsTunnelUpgrade(req, socket, upgradeToWsDuplex);
    return;
  }
  if (req.url && req.url.startsWith('/ws-pc-input')) {
    if (!isAuthorizedPcWs(req)) {
      try { socket.write('HTTP/1.1 401 Unauthorized\r\n\r\n'); } catch (_) {}
      socket.destroy();
      return;
    }
    try { socket.setNoDelay(true); } catch (_) {}
    const ws = upgradeToWsDuplex(req, socket);
    if (!ws) return;
    trackWebSessionSocket(req, ws);
    let lineBuf = '';
    ws.on('data', (chunk) => {
      lineBuf += chunk.toString('utf8');
      let nl;
      while ((nl = lineBuf.indexOf('\n')) >= 0) {
        const ln = lineBuf.slice(0, nl).trim();
        lineBuf = lineBuf.slice(nl + 1);
        if (!ln || ln === 'PING') continue;
        try {
          const obj = JSON.parse(ln);
          if (obj && obj.type === 'ping') {
            if (!ws.destroyed && !ws._closed) {
              try { ws.write(JSON.stringify({ event: 'pong', ts: obj.ts || Date.now() }) + '\n'); } catch (_) {}
            }
            continue;
          }
          notifyActivePcStreamInput();
          if (obj && obj.type === 'move_abs') {
            const nx = Number(obj.x), ny = Number(obj.y);
            if (isFinite(nx) && isFinite(ny)) sendPcInputCmd(`MOVE_ABS|${nx.toFixed(5)}|${ny.toFixed(5)}`, 900);
            continue;
          }
          if (obj && obj.type === 'move_rel') {
            const dx = Math.round(Number(obj.dx) || 0), dy = Math.round(Number(obj.dy) || 0);
            if (dx !== 0 || dy !== 0) sendPcInputCmd(`MOVE_REL|${dx}|${dy}`, 900);
            continue;
          }
          execPcRemoteInputObj(obj).then((resObj) => {
            if (resObj && resObj.caret && !ws.destroyed && !ws._closed) {
              try { ws.write(JSON.stringify({ event: 'caret', mode: resObj.caretMode || 'text' }) + '\n'); } catch (_) {}
            }
            if (resObj && typeof resObj.vol === 'number' && !ws.destroyed && !ws._closed) {
              try { ws.write(JSON.stringify({ event: 'vol', vol: resObj.vol, muted: !!resObj.muted }) + '\n'); } catch (_) {}
            }
          }).catch(() => {});
        } catch (_) {}
      }
      if (lineBuf.length > 65536) lineBuf = '';
    });
    let modsResetDone = false;
    const resetModsOnClose = () => {
      if (modsResetDone) return;
      modsResetDone = true;
      sendPcRemoteCmd('MOD_RESET', 1000).catch(() => {});
    };
    ws.on('close', resetModsOnClose);
    ws.on('end', resetModsOnClose);
    ws.on('error', resetModsOnClose);
    socket.on('close', resetModsOnClose);
    return;
  }
  if (req.url && req.url.startsWith('/ws-pc-audio')) {
    if (!isAuthorizedPcWs(req)) {
      try { socket.write('HTTP/1.1 401 Unauthorized\r\n\r\n'); } catch (_) {}
      socket.destroy();
      return;
    }
    try { socket.setNoDelay(true); } catch (_) {}
    const ws = upgradeToWsDuplex(req, socket);
    if (!ws) return;
    trackWebSessionSocket(req, ws);
    const isCloud = !!(req.headers['cf-connecting-ip'] || req.headers['cf-ray'] || req.url.includes('mode=cloud'));
    const client = { ws, cloud: isCloud };
    pcAudioClients.add(client);
    try { ws.write(Buffer.from([0x41, 0x55, isCloud ? 24 : 48, isCloud ? 1 : 2])); } catch (_) {}
    ensurePcAudioCapture();
    const dropAudio = () => {
      pcAudioClients.delete(client);
      if (pcAudioClients.size === 0) stopPcAudioCapture();
    };
    ws.on('close', dropAudio);
    ws.on('end', dropAudio);
    ws.on('error', dropAudio);
    return;
  }

  if (req.url && req.url.startsWith('/ws-pc-agy')) {
    if (!isAuthorizedPcWs(req)) {
      try { socket.write('HTTP/1.1 401 Unauthorized\r\n\r\n'); } catch (_) {}
      socket.destroy();
      return;
    }
    try { socket.setNoDelay(true); } catch (_) {}
    const ws = upgradeToWsDuplex(req, socket);
    if (!ws) return;

    let convId = 'latest';
    let lastSig = '';
    let closed = false;
    let watcher = null;
    let watchedDir = '';
    let pushing = false;

    const attachWatcher = (targetPath) => {
      if (!targetPath || closed) return;
      const dir = path.dirname(targetPath);
      if (dir === watchedDir && watcher) return;
      if (watcher) { try { watcher.close(); } catch (_) {} watcher = null; }
      watchedDir = dir;
      try {
        watcher = fs.watch(dir, () => { pushLatest(false); });
        watcher.on('error', () => { try { watcher.close(); } catch (_) {} watcher = null; });
      } catch (_) {}
    };

    const pushLatest = async (force = false) => {
      if (closed || ws.destroyed || ws._closed || pushing) return;
      pushing = true;
      try {
        const res = await agyReadMessages(convId, 50);
        if (res.ok && !closed) {
          attachWatcher(res.targetPath);
          if (force || res.sig !== lastSig) {
            lastSig = res.sig;
            ws.write(JSON.stringify({
              type: 'messages',
              conversationId: res.conversationId,
              isThinking: res.isThinking,
              liveStatus: res.liveStatus || '',
              activeModelLabel: res.activeModelLabel || '',
              contextUsed: res.contextUsed || 0,
              contextMax: res.contextMax || 1000000,
              contextPct: res.contextPct || 0,
              messages: res.messages
            }) + '\n');
          }
        }
      } catch (_) {
      } finally {
        pushing = false;
      }
    };

    pushLatest(true);
    const pollIv = setInterval(() => { pushLatest(false); }, 1000);

    let lineBuf = '';
    ws.on('data', (chunk) => {
      lineBuf += chunk.toString('utf8');
      let nl;
      while ((nl = lineBuf.indexOf('\n')) >= 0) {
        const ln = lineBuf.slice(0, nl).trim();
        lineBuf = lineBuf.slice(nl + 1);
        if (!ln || ln === 'PING') continue;
        try {
          const obj = JSON.parse(ln);
          if (obj.type === 'select' && obj.id) {
            convId = String(obj.id).trim();
            lastSig = '';
            pushLatest(true);
          } else if (obj.type === 'send' && obj.text) {
            const txt = String(obj.text || '').trim();
            if (txt) {
              sendPcRemoteCmd('AGY_SEND|' + Buffer.from(txt, 'utf8').toString('base64'), 5000).then((out) => {
                if (!closed && !ws.destroyed && !ws._closed) {
                  try {
                    ws.write(JSON.stringify({ type: 'send_ack', ok: !!(out && out.startsWith('OK')) }) + '\n');
                  } catch (_) {}
                }
                setTimeout(() => pushLatest(true), 120);
                setTimeout(() => pushLatest(true), 360);
              }).catch(() => {});
            }
          } else if (obj.type === 'action' && obj.action === 'stop') {
            sendPcRemoteCmd('AGY_ACTION|stop', 3000).then((out) => {
              if (!closed && !ws.destroyed && !ws._closed) {
                try {
                  ws.write(JSON.stringify({ type: 'action_ack', action: 'stop', ok: !!(out && out.startsWith('OK')) }) + '\n');
                } catch (_) {}
              }
              setTimeout(() => pushLatest(true), 180);
            }).catch(() => {});
          }
        } catch (_) {}
      }
      if (lineBuf.length > 65536) lineBuf = '';
    });

    const cleanup = () => {
      if (closed) return;
      closed = true;
      clearInterval(pollIv);
      if (watcher) { try { watcher.close(); } catch (_) {} watcher = null; }
    };
    ws.on('close', cleanup);
    ws.on('end', cleanup);
    ws.on('error', cleanup);
    socket.on('close', cleanup);
    return;
  }

  if (req.url && req.url.startsWith('/ws-pc-remote')) {
    if (!isAuthorizedPcWs(req)) {
      try { socket.write('HTTP/1.1 401 Unauthorized\r\n\r\n'); } catch (_) {}
      socket.destroy();
      return;
    }
    try { socket.setNoDelay(true); } catch (_) {}
    const ws = upgradeToWsDuplex(req, socket);
    if (!ws) return;
    trackWebSessionSocket(req, ws);

    // Binary packet writer: [1-byte type][4-byte uint32BE len][payload]
    // type 1 = JSON event, type 2 = raw JPEG frame, type 3 = H.264 Annex-B AU [1B flags][NALs]
    let lastPktSentAt = Date.now();
    let lastClientActivityAt = Date.now();
    const sendPacket = (pktType, payloadBuf) => {
      if (ws.destroyed || ws._closed) return false;
      try {
        const hdr = Buffer.allocUnsafe(5);
        hdr[0] = pktType & 0xff;
        hdr.writeUInt32BE(payloadBuf.length >>> 0, 1);
        ws.write(Buffer.concat([hdr, payloadBuf]));
        lastPktSentAt = Date.now();
        return true;
      } catch (_) { return false; }
    };

    let streamCfg = { active: false, w: 680, q: 34, settleW: 1024, settleQ: 68, fps: 18 };
    let inFlight = 0;
    let lastSentAt = 0;
    let avgAckRttMs = 120;
    let lastHash = '';
    let sameStreak = 0;
    let settled = false;
    let lastInputAt = 0;
    let pushTimer = null;
    let pushing = false;
    let closed = false;

    let useH264 = false;
    let ffProc = null;
    let ffKey = '';
    let ffGen = 0;
    let ffReqGen = 0;
    let h264Failed = false;
    let h264WaitingIdr = true;
    let lastKfRestartAt = 0;
    let lastIdrAt = 0;
    let sessionNoNvenc = false;
    let midSessionRestarts = 0;

    const stopH264Proc = () => {
      ffGen++;
      ffKey = '';
      h264WaitingIdr = true;
      if (ffProc) {
        const p = ffProc;
        ffProc = null;
        activeStreamProcs.delete(p);
        try { p.stdout && p.stdout.removeAllListeners(); } catch (_) {}
        try { p.stderr && p.stderr.removeAllListeners(); } catch (_) {}
        try { p.removeAllListeners(); } catch (_) {}
        try { p.kill('SIGKILL'); } catch (_) {}
        try { if (p.pid) process.kill(p.pid, 'SIGKILL'); } catch (_) {}
      }
    };

    const schedulePush = (delayMs) => {
      if (closed || !streamCfg.active || useH264) return;
      clearTimeout(pushTimer);
      pushTimer = setTimeout(() => { pushOneFrame(); }, Math.max(0, delayMs));
    };

    const kickPusher = (forceFresh = false) => {
      lastInputAt = Date.now();
      if (useH264) return;
      settled = false;
      sameStreak = 0;
      if (forceFresh) lastHash = '';
      if (!pushing && streamCfg.active && !closed && inFlight < 3) {
        schedulePush(0);
      }
    };
    const myKickFn = () => kickPusher(false);
    activePcStreamKickFn = myKickFn;

    const startH264Stream = async (cfg) => {
      const myReqGen = ++ffReqGen;
      const ffInfo = findFfmpegForPcStream();
      if (!ffInfo) {
        h264Failed = true;
        useH264 = false;
        sendPacket(0x01, Buffer.from('{"video":{"codec":"jpeg"}}', 'utf8'));
        kickPusher(true);
        return;
      }

      const canNvenc = ffInfo.hasNvenc && !sessionNoNvenc;
      const rawFps = Math.max(24, Math.min(120, parseInt(cfg.fps, 10) || 120));
      const cq = Math.max(14, Math.min(34, parseInt(cfg.cq, 10) || 20));
      const maxKbps = Math.max(600, Math.min(16000, parseInt(cfg.maxKbps, 10) || 8500));
      const gop = Math.max(24, Math.min(60, parseInt(cfg.gop, 10) || Math.min(60, rawFps)));
      const reqW = parseInt(cfg.w, 10) || 0;
      const drawMouse = cfg.hideMouse ? 0 : 1;
      const useVfr = !!cfg.vfr;

      let sw = (global.__talqaCachedScreenW >= 320) ? global.__talqaCachedScreenW : 1440;
      let sh = (global.__talqaCachedScreenH >= 240) ? global.__talqaCachedScreenH : 900;
      const dimsFresh = global.__talqaCachedScreenTs && (Date.now() - global.__talqaCachedScreenTs < 120000);
      if (!dimsFresh) {
        const refreshDims = sendPcRemoteCmd('INFO', 1200).then((infoResp) => {
          if (infoResp && infoResp.startsWith('OK|')) {
            const ps = infoResp.split('|');
            const rw = parseInt(ps[1], 10);
            const rh = parseInt(ps[2], 10);
            if (rw >= 320 && rh >= 240) {
              global.__talqaCachedScreenW = rw & ~1;
              global.__talqaCachedScreenH = rh & ~1;
              global.__talqaCachedScreenTs = Date.now();
            }
          }
        }).catch(() => {});
        if (!global.__talqaCachedScreenTs) {
          await Promise.race([refreshDims, new Promise((r) => setTimeout(r, 350))]);
          if (global.__talqaCachedScreenW >= 320 && global.__talqaCachedScreenH >= 240) {
            sw = global.__talqaCachedScreenW;
            sh = global.__talqaCachedScreenH;
          }
        }
      }
      if (closed || !streamCfg.active || !useH264 || myReqGen !== ffReqGen) return;

      const isSwFast = (!canNvenc && sw > 1920 && maxKbps < 7000);
      const useScale = (reqW > 0 && maxKbps <= 1800 && reqW >= 720 && reqW < Math.round(sw * 0.85)) || isSwFast;
      const targetScaleW = (maxKbps <= 1800 && reqW >= 720) ? Math.min(1280, reqW) : Math.min(1920, sw);
      const outW = useScale ? (Math.min(sw, targetScaleW) & ~1) : sw;
      const outH = useScale ? (Math.max(240, Math.round((sh * outW) / sw)) & ~1) : sh;
      const fps = (!canNvenc && outW > 1280 && rawFps > 60) ? 60 : rawFps;
      const nextKey = `${fps}|${cq}|${maxKbps}|${gop}|${outW}x${outH}|${canNvenc ? 'nv' : 'sw'}|m${drawMouse}|v${useVfr ? 1 : 0}`;
      if (ffProc && ffKey === nextKey) return;

      stopH264Proc();
      clearTimeout(pushTimer);
      const myGen = ++ffGen;
      if (closed || !streamCfg.active || !useH264 || myReqGen !== ffReqGen || myGen !== ffGen) return;

      const isEco = (maxKbps <= 1800);
      const isLowBw = (maxKbps <= 4800);
      const effMaxKbps = (!canNvenc && ffInfo.hasDdaDup)
        ? (isLowBw ? Math.min(maxKbps, 5200) : Math.max(Math.min(maxKbps, 16000), 16000))
        : maxKbps;
      const effCq = (!canNvenc && !isEco) ? Math.max(11, cq - (isLowBw ? 4 : 8)) : cq;
      // CRITICAL: ddagrab dup_frames=0 skips pointer-only updates (dropping mouse cursor to ~1.6 FPS!).
      // Only allow VFR dup_frames=0 when drawMouse === 0 (e.g. TalqaViewer with local cursor).
      // Whenever drawMouse === 1 (mobile Live Screen), force dup_frames=1 + CFR (-r fps) for locked 60fps cursor!
      const useVfrDda = useVfr && drawMouse === 0 && !!ffInfo.hasDdaDup;
      // Long GOP over reliable TCP (5s on LAN, 2s on Cloud) eliminates rhythmic 0.5s IDR keyframe hitches!
      const effGop = useVfrDda ? 120 : (isLowBw ? Math.max(gop, 90) : 300);
      const ddaSrc = ffInfo.hasDdaDup
        ? `ddagrab=framerate=${fps}:draw_mouse=${drawMouse}:dup_frames=${useVfrDda ? 0 : 1}`
        : `ddagrab=framerate=${fps}:draw_mouse=${drawMouse}`;
      const scaleFilter = (outW < sw) ? `,scale=${outW}:${outH}:flags=lanczos` : '';

      let args;
      if (ffInfo.hasDda && canNvenc) {
        const bufKbps = Math.max(1800, Math.round(effMaxKbps * 1.15));
        const prof = isLowBw ? 'high' : 'baseline';
        const nvPreset = isLowBw ? 'p2' : 'p1';
        args = [
          '-hide_banner', '-loglevel', 'warning',
          '-fflags', 'nobuffer',
          '-f', 'lavfi', '-i', ddaSrc,
          ...(outW < sw ? ['-vf', `hwdownload,format=bgra${scaleFilter},format=nv12`] : []),
          ...(useVfrDda ? ['-fps_mode', 'vfr'] : ['-fps_mode', 'passthrough']),
          '-c:v', 'h264_nvenc', '-profile:v', prof, '-preset', nvPreset, '-tune', 'ull',
          '-zerolatency', '1', '-delay', '0', '-surfaces', '2', '-dpb_size', '1', '-rc-lookahead', '0',
          ...(isLowBw ? ['-spatial-aq', '1', '-aq-strength', '8'] : []), '-temporal-aq', '0', '-b_adapt', '0',
          '-rc', 'vbr', '-cq', String(effCq), '-b:v', '0', '-maxrate', `${effMaxKbps}k`, '-bufsize', `${bufKbps}k`,
          '-g', String(effGop), '-bf', '0', '-forced-idr', '1', '-no-scenecut', '1',
          '-flags', '+low_delay',
          ...(useVfrDda ? ['-bsf:v', 'h264_metadata=fixed_frame_rate_flag=0'] : []),
          '-flvflags', 'no_duration_filesize', '-flush_packets', '1',
          '-f', 'flv', 'pipe:1'
        ];
      } else if (ffInfo.hasDda && ffInfo.hasX264) {
        const bufKbps = useVfrDda ? Math.max(1600, Math.round(effMaxKbps * 0.5)) : Math.max(4000, Math.round(effMaxKbps * 0.75));
        const x264Preset = isEco ? 'ultrafast' : 'superfast';
        args = [
          '-hide_banner', '-loglevel', 'warning',
          '-fflags', '+nobuffer+flush_packets',
          '-f', 'lavfi', '-i', ddaSrc,
          ...(useVfrDda ? ['-fps_mode', 'vfr'] : ['-fps_mode', 'passthrough']),
          '-vf', `hwdownload,format=bgra${scaleFilter},format=yuv420p`,
          '-c:v', 'libx264', '-profile:v', 'high', '-preset', x264Preset, '-tune', 'zerolatency', '-threads', '4',
          '-x264-params', 'sliced-threads=1:sync-lookahead=0:rc-lookahead=0:ref=1:bframes=0:scenecut=0:cabac=1:8x8dct=1:aq-mode=1:deblock=-3,-3',
          '-crf', String(effCq), '-maxrate', `${effMaxKbps}k`, '-bufsize', `${bufKbps}k`,
          '-g', String(effGop), '-bf', '0',
          '-flags', '+low_delay', '-flvflags', 'no_duration_filesize', '-flush_packets', '1',
          '-f', 'flv', 'pipe:1'
        ];
      } else if (ffInfo.hasX264) {
        const bufKbps = useVfr ? Math.max(1600, Math.round(effMaxKbps * 0.5)) : Math.max(4000, Math.round(effMaxKbps * 0.75));
        const x264Preset = isEco ? 'ultrafast' : 'superfast';
        args = [
          '-hide_banner', '-loglevel', 'warning',
          '-fflags', '+nobuffer+flush_packets',
          '-f', 'gdigrab', '-framerate', String(fps), '-draw_mouse', String(drawMouse), '-i', 'desktop',
          '-vf', `${outW < sw ? `scale=${outW}:${outH}:flags=lanczos,` : ''}format=yuv420p`,
          '-c:v', 'libx264', '-profile:v', 'high', '-preset', x264Preset, '-tune', 'zerolatency', '-threads', '4',
          '-x264-params', 'sliced-threads=1:sync-lookahead=0:rc-lookahead=0:ref=1:bframes=0:scenecut=0:cabac=1:8x8dct=1:aq-mode=1:deblock=-3,-3',
          '-crf', String(effCq), '-maxrate', `${effMaxKbps}k`, '-bufsize', `${bufKbps}k`,
          '-g', String(effGop), '-bf', '0',
          '-flags', '+low_delay', '-flvflags', 'no_duration_filesize', '-flush_packets', '1',
          '-f', 'flv', 'pipe:1'
        ];
      } else if (ffInfo.hasDda) {
        args = [
          '-hide_banner', '-loglevel', 'warning',
          '-fflags', 'nobuffer',
          '-f', 'lavfi', '-i', ddaSrc,
          ...(useVfrDda ? ['-fps_mode', 'vfr'] : []),
          '-vf', `hwdownload,format=bgra${scaleFilter},format=nv12`,
          '-c:v', 'h264_mf', '-scenario', 'display_remoting', '-rate_control', 'ld_vbr', '-b:v', `${effMaxKbps}k`, '-g', String(effGop),
          '-flvflags', 'no_duration_filesize', '-flush_packets', '1',
          '-f', 'flv', 'pipe:1'
        ];
      } else {
        args = [
          '-hide_banner', '-loglevel', 'warning',
          '-fflags', 'nobuffer',
          '-f', 'gdigrab', '-framerate', String(fps), '-draw_mouse', String(drawMouse), '-i', 'desktop',
          '-vf', `${outW < sw ? `scale=${outW}:${outH}:flags=lanczos,` : ''}format=nv12`,
          '-c:v', 'h264_mf', '-scenario', 'display_remoting', '-rate_control', 'ld_vbr', '-b:v', `${effMaxKbps}k`, '-g', String(effGop),
          '-flvflags', 'no_duration_filesize', '-flush_packets', '1',
          '-f', 'flv', 'pipe:1'
        ];
      }

      ffKey = nextKey;
      h264WaitingIdr = true;
      const lanIp = getPcLanIp();
      const lanUrl = (lanIp && lanIp !== '127.0.0.1') ? `http://${lanIp}:${PORT}` : '';
      sendPacket(0x01, Buffer.from(JSON.stringify({ video: { codec: 'h264', w: outW, h: outH, fps }, lanUrl }), 'utf8'));

      const proc = spawn(ffInfo.exe, args, {
        cwd: ffInfo.cwd,
        windowsHide: true,
        stdio: ['ignore', 'pipe', 'pipe']
      });
      try { os.setPriority(proc.pid, os.constants.priority.PRIORITY_ABOVE_NORMAL); } catch (_) {}
      ffProc = proc;
      activeStreamProcs.add(proc);

      let acc = Buffer.alloc(0);
      let flvHeaderSkipped = false;
      let nalLenSize = 4;
      let cachedSps = null;
      let cachedPps = null;
      let gotFirstFrame = false;
      const SC4 = Buffer.from([0, 0, 0, 1]);

      const drainFlv = () => {
        if (closed || myGen !== ffGen) return;
        if (!flvHeaderSkipped) {
          if (acc.length < 13) return;
          if (acc[0] !== 0x46 || acc[1] !== 0x4c || acc[2] !== 0x56) {
            acc = Buffer.alloc(0);
            return;
          }
          const dataOff = acc.readUInt32BE(5);
          if (acc.length < dataOff + 4) return;
          acc = acc.subarray(dataOff + 4);
          flvHeaderSkipped = true;
        }
        while (acc.length >= 11) {
          const tagType = acc[0] & 0x1f;
          const dataSize = (acc[1] << 16) | (acc[2] << 8) | acc[3];
          if (acc.length < 11 + dataSize + 4) break;
          const payload = acc.subarray(11, 11 + dataSize);
          acc = acc.subarray(11 + dataSize + 4);
          if (tagType !== 9 || payload.length < 5 || (payload[0] & 0x0f) !== 7) continue;

          const frameType = (payload[0] >> 4) & 0x0f;
          const pktType = payload[1];
          if (pktType === 0) {
            if (payload.length < 11) continue;
            nalLenSize = (payload[9] & 3) + 1;
            let p = 10;
            const numSps = payload[p++] & 0x1f;
            for (let i = 0; i < numSps && p + 2 <= payload.length; i++) {
              const sLen = payload.readUInt16BE(p);
              p += 2;
              if (p + sLen <= payload.length && sLen > 0) {
                cachedSps = Buffer.concat([SC4, payload.subarray(p, p + sLen)]);
              }
              p += sLen;
            }
            if (p < payload.length) {
              const numPps = payload[p++];
              for (let i = 0; i < numPps && p + 2 <= payload.length; i++) {
                const pLen = payload.readUInt16BE(p);
                p += 2;
                if (p + pLen <= payload.length && pLen > 0) {
                  cachedPps = Buffer.concat([SC4, payload.subarray(p, p + pLen)]);
                }
                p += pLen;
              }
            }
            continue;
          }
          if (pktType !== 1) continue;

          let p = 5;
          let isIdr = (frameType === 1);
          const slices = [];
          while (p + nalLenSize <= payload.length) {
            let nLen = 0;
            if (nalLenSize === 4) nLen = payload.readUInt32BE(p);
            else if (nalLenSize === 2) nLen = payload.readUInt16BE(p);
            else if (nalLenSize === 1) nLen = payload[p];
            else nLen = (payload[p] << 16) | (payload[p + 1] << 8) | payload[p + 2];
            p += nalLenSize;
            if (nLen <= 0 || p + nLen > payload.length) break;
            const nal = payload.subarray(p, p + nLen);
            p += nLen;
            const nalType = nal[0] & 0x1f;
            if (nalType === 7) { cachedSps = Buffer.concat([SC4, nal]); continue; }
            if (nalType === 8) { cachedPps = Buffer.concat([SC4, nal]); continue; }
            if (nalType === 6 || nalType === 9 || nalType === 12) continue;
            if (nalType === 5) isIdr = true;
            if (nalType === 5 || nalType === 1) {
              slices.push(SC4, nal);
            }
          }
          if (!slices.length) continue;
          if (isIdr) {
            gotFirstFrame = true;
            lastIdrAt = Date.now();
            midSessionRestarts = 0;
            h264WaitingIdr = false;
            const qBytes = (socket.writableLength || 0) + (ws.writableLength || 0);
            if (qBytes > 768 * 1024) {
              h264WaitingIdr = true;
              continue;
            }
            const parts = [Buffer.from([0x03])];
            if (cachedSps) parts.push(cachedSps);
            if (cachedPps) parts.push(cachedPps);
            for (const s of slices) parts.push(s);
            sendPacket(0x03, Buffer.concat(parts));
          } else {
            const qBytes = (socket.writableLength || 0) + (ws.writableLength || 0);
            const maxQ = useVfrDda ? 260 * 1024 : ((maxKbps && maxKbps <= 2200) ? 320 * 1024 : 768 * 1024);
            if (qBytes > maxQ) {
              h264WaitingIdr = true;
              continue;
            }
            if (!h264WaitingIdr) {
              sendPacket(0x03, Buffer.concat([Buffer.from([0x00]), ...slices]));
            }
          }
        }
      };

      proc.stdout.on('data', (chunk) => {
        if (closed || myGen !== ffGen) return;
        acc = acc.length === 0 ? chunk : Buffer.concat([acc, chunk]);
        if (acc.length > 6 * 1024 * 1024) {
          acc = Buffer.alloc(0);
          h264WaitingIdr = true;
          return;
        }
        drainFlv();
      });

      proc.stderr.on('data', () => {});

      const onProcGone = () => {
        activeStreamProcs.delete(proc);
        if (ffProc === proc) {
          ffProc = null;
          ffKey = '';
        }
        if (closed || myGen !== ffGen || !streamCfg.active || !useH264) return;
        if (!gotFirstFrame) {
          if (canNvenc && (ffInfo.hasX264 || ffInfo.hasMf)) {
            sessionNoNvenc = true;
            ffKey = '';
            startH264Stream(cfg);
            return;
          }
          h264Failed = true;
          useH264 = false;
          sendPacket(0x01, Buffer.from('{"video":{"codec":"jpeg"}}', 'utf8'));
          kickPusher(true);
        } else if (midSessionRestarts < 6) {
          midSessionRestarts++;
          ffKey = '';
          setTimeout(() => {
            if (!closed && myGen === ffGen && streamCfg.active && useH264) {
              startH264Stream(streamCfg);
            }
          }, 220);
        } else {
          h264Failed = true;
          useH264 = false;
          sendPacket(0x01, Buffer.from('{"video":{"codec":"jpeg"}}', 'utf8'));
          kickPusher(true);
        }
      };
      proc.on('error', onProcGone);
      proc.on('exit', onProcGone);
    };

    const pushOneFrame = async () => {
      if (closed || !streamCfg.active || pushing) return;
      const nowMs = Date.now();
      const activeNow = (nowMs - lastInputAt) < 750;
      const inMotion = (nowMs - lastInputAt) < 420;
      const maxFlight = activeNow ? 3 : 1;
      if (inFlight >= maxFlight) {
        if (nowMs - lastSentAt > 1800) inFlight = 0;
        else { schedulePush(8); return; }
      }
      pushing = true;
      const t0 = Date.now();
      try {
        const fullW = Math.max(streamCfg.w, streamCfg.settleW || 0);
        const fullQ = Math.max(streamCfg.q, streamCfg.settleQ || 0);
        const wantSettle = (!inMotion && !settled && sameStreak >= 1 && (nowMs - lastInputAt) >= 240 && fullW > 0);
        const slowLink = avgAckRttMs > 180;
        const motionW = slowLink ? Math.min(streamCfg.w, 860) : streamCfg.w;
        const motionQ = Math.min(streamCfg.q, slowLink ? 44 : 56);
        const reqW = wantSettle ? fullW : (inMotion ? motionW : streamCfg.w);
        const reqQ = wantSettle ? fullQ : (inMotion ? motionQ : streamCfg.q);
        const reqHash = wantSettle ? '' : lastHash;

        const r = await sendPcRemoteCmd(`SCREEN_MEM|${reqW}|${reqQ}|${reqHash}`, 3500);
        if (closed || !streamCfg.active) return;

        if (r && r.startsWith('SAME|')) {
          sameStreak = Math.min(sameStreak + 1, 20);
        } else if (r && r.startsWith('MEM|')) {
          const ps = r.split('|');
          if (ps.length >= 5) {
            const hash = ps[3] || '';
            const jpg = Buffer.from(ps[4], 'base64');
            if (jpg.length > 0) {
              lastHash = hash;
              if (wantSettle) {
                settled = true;
              } else if (inMotion) {
                sameStreak = 0;
                settled = false;
              } else {
                sameStreak = 0;
                settled = !(fullW > streamCfg.w || fullQ > streamCfg.q);
              }
              inFlight++;
              lastSentAt = Date.now();
              sendPacket(0x02, jpg);
            }
          }
        }
      } catch (_) {
      } finally {
        pushing = false;
        const act2 = (Date.now() - lastInputAt) < 750;
        if (!closed && streamCfg.active && inFlight < (act2 ? 3 : 1)) {
          const elapsed = Date.now() - t0;
          let targetGap;
          if (act2) targetGap = Math.round(1000 / Math.max(20, Math.min(30, streamCfg.fps || 28)));
          else if (sameStreak >= 5) targetGap = 220;
          else if (sameStreak >= 2) targetGap = 70;
          else targetGap = Math.round(1000 / Math.max(12, Math.min(24, streamCfg.fps || 20)));
          schedulePush(Math.max(1, targetGap - elapsed));
        }
      }
    };

    let lineBuf = '';
    ws.on('data', (chunk) => {
      lastClientActivityAt = Date.now();
      lineBuf += chunk.toString('utf8');
      let nl;
      while ((nl = lineBuf.indexOf('\n')) >= 0) {
        const ln = lineBuf.slice(0, nl).trim();
        lineBuf = lineBuf.slice(nl + 1);
        if (!ln) continue;
        if (ln === 'PING') {
          sendPacket(0x01, Buffer.from('{"event":"pong"}', 'utf8'));
          continue;
        }
        try {
          const obj = JSON.parse(ln);
          if (obj.type === 'ack') {
            if (lastSentAt > 0) {
              const rtt = Math.max(10, Math.min(2000, Date.now() - lastSentAt));
              avgAckRttMs = Math.round(avgAckRttMs * 0.65 + rtt * 0.35);
            }
            if (inFlight > 0) inFlight--;
            if (!pushing && streamCfg.active) {
              const act2 = (Date.now() - lastInputAt) < 550;
              schedulePush(act2 ? 0 : (sameStreak >= 4 ? 140 : 10));
            }
            continue;
          }
          if (obj.type === 'ping') {
            sendPacket(0x01, Buffer.from(JSON.stringify({ event: 'pong', ts: obj.ts || 0 }), 'utf8'));
            continue;
          }
          if (obj.type === 'keyframe') {
            if (streamCfg.active && useH264 && !h264Failed) {
              const nowKf = Date.now();
              if ((!ffProc || (nowKf - lastIdrAt >= 2500)) && (nowKf - lastKfRestartAt >= 4000)) {
                lastKfRestartAt = nowKf;
                ffKey = '';
                startH264Stream(streamCfg);
              }
            } else {
              kickPusher(true);
            }
            continue;
          }
          if (obj.type === 'stream') {
            const nw = Math.max(360, Math.min(1920, parseInt(obj.w, 10) || 720));
            const nq = Math.max(25, Math.min(92, parseInt(obj.q, 10) || 36));
            const sw = obj.settleW ? Math.max(360, Math.min(1920, parseInt(obj.settleW, 10) || 1120)) : 0;
            const sq = obj.settleQ ? Math.max(25, Math.min(92, parseInt(obj.settleQ, 10) || 72)) : 0;
            const nfps = Math.max(4, Math.min(120, parseInt(obj.fps, 10) || 24));
            const changed = (nw !== streamCfg.w || nq !== streamCfg.q || sw !== streamCfg.settleW || !streamCfg.active);
            streamCfg = {
              active: obj.active !== false,
              w: nw,
              q: nq,
              settleW: sw,
              settleQ: sq,
              fps: nfps,
              cq: obj.cq,
              maxKbps: obj.maxKbps,
              gop: obj.gop,
              hideMouse: !!obj.hideMouse,
              vfr: !!obj.vfr
            };
            if (!streamCfg.active) {
              stopH264Proc();
              useH264 = false;
              clearTimeout(pushTimer);
            } else if (obj.codec === 'h264' && !h264Failed) {
              useH264 = true;
              clearTimeout(pushTimer);
              startH264Stream(obj);
            } else {
              stopH264Proc();
              useH264 = false;
              kickPusher(changed);
            }
            continue;
          }
          execPcRemoteInputObj(obj).then((resObj) => {
            kickPusher(false);
            if (resObj && resObj.caret && !closed) {
              sendPacket(0x01, Buffer.from(JSON.stringify({ event: 'caret', caret: true, mode: resObj.caretMode || 'text' }), 'utf8'));
            }
          }).catch(() => {});
        } catch (_) {}
      }
      if (lineBuf.length > 65536) lineBuf = '';
    });
    const hbTimer = setInterval(() => {
      if (closed || ws.destroyed || ws._closed) { cleanupWs(); return; }
      const now = Date.now();
      const lastRx = Math.max(lastClientActivityAt, ws._lastRxAt || 0);
      if (now - lastRx > 65000) {
        try { ws.destroy(); } catch (_) {}
        cleanupWs();
        return;
      }
      if (now - lastPktSentAt >= 8000) {
        sendPacket(0x01, Buffer.from('{"event":"hb"}', 'utf8'));
      }
    }, 10000);
    if (hbTimer.unref) hbTimer.unref();

    const cleanupWs = () => {
      if (closed) return;
      closed = true;
      clearInterval(hbTimer);
      streamCfg.active = false;
      useH264 = false;
      if (activePcStreamKickFn === myKickFn) activePcStreamKickFn = null;
      stopH264Proc();
      clearTimeout(pushTimer);
    };
    ws.on('close', cleanupWs);
    ws.on('end', cleanupWs);
    ws.on('error', cleanupWs);
    socket.on('close', cleanupWs);
    return;
  }

  if (!req.url.startsWith('/ws/screen')) {
    socket.destroy();
    return;
  }
  if (!isLocalRequest(req) || !isAllowedHost(req) || !isAllowedOrigin(req)) {
    try { socket.write('HTTP/1.1 403 Forbidden\r\n\r\n'); } catch (_) {}
    socket.destroy();
    return;
  }
  const key = req.headers['sec-websocket-key'];
  if (!key) { socket.destroy(); return; }
  const myScreenSessionId = ++activeScreenSessionId;

  const accept = crypto
    .createHash('sha1')
    .update(key + '258EAFA5-E914-47DA-95CA-C5AB0DC85B11')
    .digest('base64');
  socket.setNoDelay(true);
  socket.write(
    'HTTP/1.1 101 Switching Protocols\r\n' +
    'Upgrade: websocket\r\n' +
    'Connection: Upgrade\r\n' +
    'Sec-WebSocket-Accept: ' + accept + '\r\n\r\n'
  );

  const parsedWsUrl = new URL(req.url, 'http://127.0.0.1');
  const reqQuality = (parsedWsUrl.searchParams.get('quality') || 'auto').toLowerCase();
  const reqEngine = (parsedWsUrl.searchParams.get('engine') || 'auto').toLowerCase();

  const statusSnap = conn.getStatusSnapshot({ autoSyncScreenshots, lastSeenScreenshot });
  const preferCompanion = (reqEngine === 'companion') || (statusSnap.channel === 'remote-cloud');
  const serial = preferCompanion ? null : await getActiveSerial();

  // ===== ENGINE A: ANYWHERE HARDWARE H.264 COMPANION STREAM (WI-FI / 4G / 5G / USB — ZERO ADB!) =====
  if (!serial) {
    const comp = await conn.getCompanion(false);
    if (!comp && conn.getLiveTunnelCount() === 0) {
      sendWs(socket, 0x1, Buffer.from(JSON.stringify({ type: 'error', msg: 'الموبايل غير متصل — تأكد من فتح الإنترنت على الموبايل' })));
      socket.end();
      return;
    }

    const chNow = conn.getStatusSnapshot({ autoSyncScreenshots, lastSeenScreenshot }).channel || 'wifi-direct';
    const isCloud = (chNow === 'remote-cloud');
    let maxDim = 960, bitrate = 1800000, fps = 45;
    if (reqQuality === 'ultra') {
      maxDim = isCloud ? 1280 : 1600; bitrate = isCloud ? 3400000 : 12000000; fps = isCloud ? 50 : 60;
    } else if (reqQuality === 'hd') {
      maxDim = isCloud ? 1080 : 1280; bitrate = isCloud ? 2400000 : 7000000; fps = isCloud ? 45 : 60;
    } else if (reqQuality === 'fast') {
      maxDim = isCloud ? 720 : 960; bitrate = isCloud ? 1000000 : 2500000; fps = isCloud ? 35 : 60;
    } else {
      // Auto: zero-bufferbloat 960p/1.6Mbps/45fps over 4G Cloud uplink, crystal 1600p/10Mbps/60fps on LAN!
      maxDim = isCloud ? 960 : 1600;
      bitrate = isCloud ? 1600000 : 10000000;
      fps = isCloud ? 45 : 60;
    }

    let closed = false;
    let streamHandle = null;
    let scrollInFlight = false;
    let dropUntilKey = false;

    const cleanupCompanion = () => {
      if (closed) return;
      closed = true;
      try { if (streamHandle) streamHandle.abort(); } catch (_) {}
      streamHandle = null;
      if (myScreenSessionId === activeScreenSessionId) {
        conn.companionJson('POST', '/screen-stop', {}, 2500).catch(() => {});
      }
    };

    const queueInput = (cmd) => {
      if (closed || !cmd) return;
      if (cmd.type === 'scroll') {
        if (scrollInFlight) return;
        scrollInFlight = true;
        conn.companionJson('POST', '/screen-input', cmd, 1500)
          .catch(() => {})
          .finally(() => { scrollInFlight = false; });
        return;
      }
      // Fire tap / gesture / key / text immediately over pooled tunnels without head-of-line blocking!
      conn.companionJson('POST', '/screen-input', cmd, 2000).catch(() => {});
    };

    let wsAcc = Buffer.alloc(0);
    const wsFragA = { opcode: 0, chunks: [], total: 0 };
    socket.on('data', (chunk) => {
      try {
        wsAcc = parseWsFrames(Buffer.concat([wsAcc, chunk]), (opcode, payload) => {
          if (opcode === 0x8) { cleanupCompanion(); socket.end(); return; }
          if (opcode === 0x9) { sendWs(socket, 0xA, payload); return; }
          if (opcode === 0x1) {
            try {
              const cmd = JSON.parse(payload.toString('utf8'));
              if (['tap', 'longpress', 'gesture', 'scroll', 'key', 'text'].includes(cmd.type)) {
                queueInput(cmd);
              }
            } catch (_) {}
          }
        }, wsFragA);
      } catch (_) {
        cleanupCompanion();
        try { socket.destroy(); } catch (__) {}
      }
    });
    socket.on('close', cleanupCompanion);
    socket.on('error', cleanupCompanion);

    const streamPath = `/screen-stream?maxDim=${maxDim}&bitrate=${bitrate}&fps=${fps}`;
    streamHandle = conn.openCompanionStream(
      streamPath,
      {},
      (phoneRes, meta) => {
        if (closed) { try { phoneRes.destroy(); } catch (_) {} return; }
        if (phoneRes.statusCode !== 200) {
          sendWs(socket, 0x1, Buffer.from(JSON.stringify({
            type: 'error',
            msg: 'حدّث تطبيق TalqaPhone على الموبايل لتشغيل الشاشة عن بُعد'
          })));
          cleanupCompanion();
          try { socket.end(); } catch (_) {}
          return;
        }
        const sw = parseInt(phoneRes.headers['x-screen-width'] || '720', 10) || 720;
        const sh = parseInt(phoneRes.headers['x-screen-height'] || '1576', 10) || 1576;
        const ctrlReady = phoneRes.headers['x-control-ready'] === '1';
        sendWs(socket, 0x1, Buffer.from(JSON.stringify({
          type: 'info',
          width: sw,
          height: sh,
          engine: 'companion',
          channel: meta.channel || chNow,
          controlReady: ctrlReady,
          fpsCap: fps
        })));

        let fBuf = Buffer.alloc(0);
        phoneRes.on('data', (chunk) => {
          if (closed) return;
          fBuf = fBuf.length ? Buffer.concat([fBuf, chunk]) : chunk;
          while (fBuf.length >= 5) {
            const flag = fBuf[0];
            const len = fBuf.readUInt32BE(1);
            if (len > 12 * 1024 * 1024) {
              cleanupCompanion();
              try { socket.end(); } catch (_) {}
              return;
            }
            if (fBuf.length < 5 + len) break;
            const payload = fBuf.subarray(5, 5 + len);
            fBuf = fBuf.subarray(5 + len);

            if (flag === 0 || flag === 1 || flag === 2) {
              if (flag === 0 && (dropUntilKey || (socket.writableLength || 0) > 256 * 1024)) {
                dropUntilKey = true;
                continue;
              }
              if (flag === 1) dropUntilKey = false;
              const out = Buffer.allocUnsafe(1 + len);
              out[0] = flag;
              payload.copy(out, 1);
              sendWs(socket, 0x2, out);
            } else if (flag === 3) {
              try {
                const m = JSON.parse(payload.toString('utf8'));
                sendWs(socket, 0x1, Buffer.from(JSON.stringify({
                  type: 'info',
                  width: m.width || sw,
                  height: m.height || sh,
                  engine: 'companion',
                  channel: meta.channel || chNow,
                  controlReady: ctrlReady,
                  fpsCap: fps
                })));
              } catch (_) {}
            } else if (flag === 4) {
              try {
                const st = JSON.parse(payload.toString('utf8'));
                sendWs(socket, 0x1, Buffer.from(JSON.stringify({ type: 'status', state: st.state || '' })));
              } catch (_) {}
            }
          }
        });
        phoneRes.on('end', () => {
          if (!closed) { cleanupCompanion(); try { socket.end(); } catch (_) {} }
        });
        phoneRes.on('error', () => {
          if (!closed) { cleanupCompanion(); try { socket.end(); } catch (_) {} }
        });
      },
      (err) => {
        if (!closed) {
          sendWs(socket, 0x1, Buffer.from(JSON.stringify({
            type: 'error',
            msg: 'تعذر بدء بث الشاشة (' + (err && err.message ? err.message : 'network') + ')'
          })));
          cleanupCompanion();
          try { socket.end(); } catch (_) {}
        }
      }
    );
    return;
  }

  // ===== ENGINE B: LOCAL ADB SCRCPY-SERVER (ZERO PROMPT, 120 FPS, ULTRA BITRATE ON HOME WI-FI / USB) =====
  if (!fs.existsSync(SCRCPY_SERVER)) {
    sendWs(socket, 0x1, Buffer.from(JSON.stringify({ type: 'error', msg: 'ملف scrcpy-server غير موجود على الجهاز' })));
    socket.end();
    return;
  }
  let screenW = 720, screenH = 1576;
  // Single combined preflight ADB call: kill stale server + get screen size + check cached scrcpy-server.jar (saves ~3s!)
  const pre = await runAdb(['-s', serial, 'shell', 'pkill -f scrcpy.Server 2>/dev/null || true; wm size; [ -s /data/local/tmp/scrcpy-server.jar ] && echo JAR_OK'], 3500);
  const preOut = pre.out || '';
  const ovM = preOut.match(/Override size:\s*(\d+)x(\d+)/i);
  const phM = preOut.match(/Physical size:\s*(\d+)x(\d+)/i);
  const m = ovM || phM || preOut.match(/(\d+)x(\d+)/);
  if (m) { screenW = parseInt(m[1], 10); screenH = parseInt(m[2], 10); }
  sendWs(socket, 0x1, Buffer.from(JSON.stringify({
    type: 'info',
    width: screenW,
    height: screenH,
    serial,
    engine: 'adb',
    channel: statusSnap.channel || 'usb',
    controlReady: true,
    fpsCap: 120
  })));

  const isWifiAdb = serial.includes(':') || serial.includes('_adb-tls');
  const adbMaxFps = isWifiAdb ? 60 : 120;
  let adbBitrate, adbMaxSize;
  if (isWifiAdb) {
    // Wi-Fi TLS ADB: match PC display size (1080px max side = 6x fewer pixels than 2436p -> locked 60fps, zero TLS choke!)
    if (reqQuality === 'fast') { adbMaxSize = 800; adbBitrate = 2000000; }
    else if (reqQuality === 'hd') { adbMaxSize = 1024; adbBitrate = 3500000; }
    else if (reqQuality === 'ultra') { adbMaxSize = 1280; adbBitrate = 6000000; }
    else { adbMaxSize = 1080; adbBitrate = 4200000; }
  } else {
    if (reqQuality === 'fast') { adbMaxSize = 960; adbBitrate = 4000000; }
    else if (reqQuality === 'hd') { adbMaxSize = 1280; adbBitrate = 8000000; }
    else if (reqQuality === 'ultra') { adbMaxSize = 1600; adbBitrate = 12000000; }
    else { adbMaxSize = 1280; adbBitrate = 8500000; }
  }

  global._wsScreenSeq = (global._wsScreenSeq || 0) + 1;
  const fwdPort = 27183 + (global._wsScreenSeq % 20);
  const scid = ((0x10000000 + (global._wsScreenSeq * 7919)) >>> 0).toString(16).padStart(8, '0').slice(-8);
  let pushOk = preOut.includes('JAR_OK');
  if (!pushOk) {
    const pushRes = await runAdb(['-s', serial, 'push', SCRCPY_SERVER, '/data/local/tmp/scrcpy-server.jar'], 8000);
    pushOk = pushRes.ok;
    if (pushOk) await runAdb(['-s', serial, 'shell', 'chmod 444 /data/local/tmp/scrcpy-server.jar'], 2500);
  }
  const fwdRes = await runAdb(['-s', serial, 'forward', `tcp:${fwdPort}`, `localabstract:scrcpy_${scid}`], 3000);
  if (!pushOk || !fwdRes.ok) {
    sendWs(socket, 0x1, Buffer.from(JSON.stringify({ type: 'error', msg: 'تعذر تجهيز قناة ADB للشاشة' })));
    socket.end();
    return;
  }

  const scArgs = [
    '-s', serial, 'shell',
    'CLASSPATH=/data/local/tmp/scrcpy-server.jar',
    'app_process', '/', 'com.genymobile.scrcpy.Server', '3.3.4',
    `scid=${scid}`, 'cleanup=false', 'tunnel_forward=true', 'audio=false', 'control=true',
    'send_device_meta=false', 'send_codec_meta=false', 'send_frame_meta=true', 'send_dummy_byte=false',
    'video_codec=h264', `video_bit_rate=${adbBitrate}`, `max_fps=${adbMaxFps}`, 'video_codec_options=i-frame-interval=1'
  ];
  if (adbMaxSize > 0) scArgs.push(`max_size=${adbMaxSize}`);

  const serverProc = spawn(ADB_EXE, scArgs, { stdio: ['ignore', 'pipe', 'pipe'], windowsHide: true });
  activeStreamProcs.add(serverProc);
  serverProc.stdout.resume();
  let scErr = '';
  serverProc.stderr.on('data', (d) => { if (scErr.length < 1024) scErr += d.toString('utf8'); });
  serverProc.on('error', () => {});

  let videoSock = null;
  let ctrlSock = null;
  let closed = false;
  let dropUntilKey = false;
  let initTimer = null;
  let retryTimer = null;
  let ctrlTimer = null;
  let clipSeq = 1;
  let pendingDisplayPower = null;

  const sendTouch = (action, x, y) => {
    if (!ctrlSock || ctrlSock.destroyed || !ctrlSock.writable) return;
    // scrcpy 2.0-3.x INJECT_TOUCH_EVENT (32 bytes)
    const b = Buffer.alloc(32);
    b.writeUInt8(2, 0);                        // type = SC_CONTROL_MSG_TYPE_INJECT_TOUCH_EVENT
    b.writeUInt8(action, 1);                   // 0=DOWN, 1=UP, 2=MOVE
    b.writeUInt32BE(0xFFFFFFFF, 2);            // pointerId hi (-1 = POINTER_ID_MOUSE)
    b.writeUInt32BE(0xFFFFFFFF, 6);            // pointerId lo
    b.writeInt32BE(Math.round(x), 10);         // x
    b.writeInt32BE(Math.round(y), 14);         // y
    b.writeUInt16BE(screenW, 18);              // screen width
    b.writeUInt16BE(screenH, 20);              // screen height
    b.writeUInt16BE(action === 1 ? 0 : 0xFFFF, 22); // pressure
    b.writeUInt32BE(1, 24);                    // actionButton = AMOTION_EVENT_BUTTON_PRIMARY
    b.writeUInt32BE(action === 1 ? 0 : 1, 28); // buttons
    try { ctrlSock.write(b); } catch (_) {}
  };

  const sendScroll = (x, y, hScroll, vScroll) => {
    if (!ctrlSock || ctrlSock.destroyed || !ctrlSock.writable) return;
    // scrcpy 2.0-3.x INJECT_SCROLL_EVENT (21 bytes) — native smooth scroll, ZERO accidental touch/select!
    const clamp16 = (v) => Math.max(-32768, Math.min(32767, Math.round(v * 32767)));
    const b = Buffer.alloc(21);
    b.writeUInt8(3, 0);                        // type = SC_CONTROL_MSG_TYPE_INJECT_SCROLL_EVENT
    b.writeInt32BE(Math.round(x), 1);          // x
    b.writeInt32BE(Math.round(y), 5);          // y
    b.writeUInt16BE(screenW, 9);               // screen width
    b.writeUInt16BE(screenH, 11);              // screen height
    b.writeInt16BE(clamp16(hScroll), 13);      // hscroll fixed-point [-1, 1]
    b.writeInt16BE(clamp16(vScroll), 15);      // vscroll fixed-point [-1, 1]
    b.writeUInt32BE(0, 17);                    // buttons
    try { ctrlSock.write(b); } catch (_) {}
  };

  const sendKeyEvent = (keycode) => {
    if (!ctrlSock || ctrlSock.destroyed || !ctrlSock.writable) return;
    // scrcpy INJECT_KEYCODE (14 bytes) - DOWN then UP
    for (const action of [0, 1]) {
      const b = Buffer.alloc(14);
      b.writeUInt8(0, 0);          // type = INJECT_KEYCODE
      b.writeUInt8(action, 1);     // 0=DOWN, 1=UP
      b.writeInt32BE(keycode, 2);  // keycode
      b.writeInt32BE(0, 6);        // repeat
      b.writeInt32BE(0, 10);       // metastate
      try { ctrlSock.write(b); } catch (_) {}
    }
  };

  const sendTextMsg = (text) => {
    if (!ctrlSock || ctrlSock.destroyed || !ctrlSock.writable || !text) return;
    const str = String(text);
    if (/^[\x20-\x7E]+$/.test(str)) {
      const utf8 = Buffer.from(str, 'utf8');
      const b = Buffer.alloc(5 + utf8.length);
      b.writeUInt8(1, 0);            // type = INJECT_TEXT (ASCII)
      b.writeUInt32BE(utf8.length, 1);
      utf8.copy(b, 5);
      try { ctrlSock.write(b); } catch (_) {}
    } else {
      // scrcpy 2.0-3.x SET_CLIPBOARD (type 9) with paste=1 -> instant Arabic / Unicode / Emoji typing!
      const utf8 = Buffer.from(str, 'utf8');
      const b = Buffer.alloc(14 + utf8.length);
      b.writeUInt8(9, 0);            // type = SC_CONTROL_MSG_TYPE_SET_CLIPBOARD
      b.writeUInt32BE(0, 1);         // sequence hi
      b.writeUInt32BE(clipSeq++, 5); // sequence lo
      b.writeUInt8(1, 9);            // paste = true
      b.writeUInt32BE(utf8.length, 10);
      utf8.copy(b, 14);
      try { ctrlSock.write(b); } catch (_) {}
    }
  };

  const sendDisplayPower = (on) => {
    pendingDisplayPower = !!on;
    if (!ctrlSock || ctrlSock.destroyed || !ctrlSock.writable) return;
    // scrcpy 2.0-3.x SET_DISPLAY_POWER (2 bytes: [10, 0=OFF / 1=ON])
    try {
      ctrlSock.write(Buffer.from([10, on ? 1 : 0]));
      pendingDisplayPower = null;
    } catch (_) {}
  };

  const cleanup = () => {
    if (closed) return;
    closed = true;
    clearTimeout(initTimer);
    clearTimeout(retryTimer);
    clearTimeout(ctrlTimer);
    activeStreamProcs.delete(serverProc);
    try { if (videoSock) videoSock.destroy(); } catch (_) {}
    try { if (ctrlSock) ctrlSock.destroy(); } catch (_) {}
    try { serverProc.kill(); } catch (_) {}
    if (myScreenSessionId === activeScreenSessionId) {
      runAdb(['-s', serial, 'shell', 'pkill -f scrcpy.Server || true'], 2000);
    }
    runAdb(['-s', serial, 'forward', '--remove', `tcp:${fwdPort}`], 2000);
  };

  serverProc.on('exit', () => {
    activeStreamProcs.delete(serverProc);
    if (!closed) {
      sendWs(socket, 0x1, Buffer.from(JSON.stringify({
        type: 'error',
        msg: scErr.trim() ? ('توقف بث ADB: ' + scErr.trim().slice(0, 120)) : 'توقف خادم الشاشة على الموبايل'
      })));
      cleanup();
      try { socket.end(); } catch (_) {}
    }
  });

  let wsAcc = Buffer.alloc(0);
  const wsFragB = { opcode: 0, chunks: [], total: 0 };
  socket.on('data', (chunk) => {
    try {
      wsAcc = parseWsFrames(Buffer.concat([wsAcc, chunk]), (opcode, payload) => {
        if (opcode === 0x8) { cleanup(); socket.end(); return; }
        if (opcode === 0x9) { sendWs(socket, 0xA, payload); return; }
        if (opcode === 0x1) {
          try {
            const cmd = JSON.parse(payload.toString());
            if (cmd.type === 'touch') sendTouch(cmd.action, cmd.x, cmd.y);
            else if (cmd.type === 'scroll') sendScroll(cmd.x, cmd.y, cmd.h || 0, cmd.v || 0);
            else if (cmd.type === 'key') sendKeyEvent(parseInt(cmd.code, 10));
            else if (cmd.type === 'text') sendTextMsg(cmd.text);
            else if (cmd.type === 'power') sendDisplayPower(!!cmd.on);
            else if (cmd.type === 'resize') {
              const nw = parseInt(cmd.w, 10);
              const nh = parseInt(cmd.h, 10);
              if (nw >= 200 && nh >= 200) { screenW = nw; screenH = nh; }
            }
          } catch (_) {}
        }
      }, wsFragB);
    } catch (_) {
      cleanup();
      try { socket.destroy(); } catch (_) {}
    }
  });

  socket.on('close', cleanup);
  socket.on('error', cleanup);

  const connectSockets = (attempt = 0) => {
    if (closed) return;
    const v = net.connect(fwdPort, '127.0.0.1');
    v.setNoDelay(true);
    let gotData = false;
    let retried = false;
    let frameBuf = Buffer.alloc(0);
    const scheduleRetry = () => {
      if (closed || gotData || retried) return;
      retried = true;
      clearTimeout(ctrlTimer);
      if (attempt >= 20) {
        sendWs(socket, 0x1, Buffer.from(JSON.stringify({ type: 'error', msg: 'تعذر الاتصال ببث شاشة الموبايل' })));
        cleanup();
        try { socket.end(); } catch (_) {}
        return;
      }
      retryTimer = setTimeout(() => connectSockets(attempt + 1), 90);
    };

    v.on('connect', () => {
      clearTimeout(ctrlTimer);
      ctrlTimer = setTimeout(() => {
        if (closed || retried || videoSock !== v || v.destroyed) return;
        if (ctrlSock) { try { ctrlSock.destroy(); } catch (_) {} ctrlSock = null; }
        const c = net.connect(fwdPort, '127.0.0.1');
        c.setNoDelay(true);
        c.on('error', () => {});
        c.on('connect', () => {
          sendKeyEvent(224);
          if (pendingDisplayPower !== null) {
            const wantOn = pendingDisplayPower;
            setTimeout(() => { if (!closed) sendDisplayPower(wantOn); }, 120);
          }
        });
        ctrlSock = c;
      }, 60);
    });

    v.on('data', (chunk) => {
      gotData = true;
      frameBuf = frameBuf.length ? Buffer.concat([frameBuf, chunk]) : chunk;
      while (frameBuf.length >= 12) {
        const hi = frameBuf.readUInt32BE(0);
        const len = frameBuf.readUInt32BE(8);
        if (len > 10 * 1024 * 1024) {
          cleanup();
          try { socket.end(); } catch (_) {}
          return;
        }
        if (frameBuf.length < 12 + len) break;
        const isCfg = (hi & 0x80000000) !== 0;
        const isKey = (hi & 0x40000000) !== 0;
        const flag = isCfg ? 2 : (isKey ? 1 : 0);
        if (flag === 0 && (dropUntilKey || (socket.writableLength || 0) > 512 * 1024)) {
          dropUntilKey = true;
        } else {
          if (flag === 1) dropUntilKey = false;
          const out = Buffer.allocUnsafe(1 + len);
          out[0] = flag;
          frameBuf.copy(out, 1, 12, 12 + len);
          sendWs(socket, 0x2, out);
        }
        frameBuf = frameBuf.subarray(12 + len);
      }
    });

    v.on('close', scheduleRetry);
    v.on('error', scheduleRetry);
    videoSock = v;
  };

  initTimer = setTimeout(() => connectSockets(0), 80);
 } catch (_) { try { socket.destroy(); } catch (__) {} }
});

// ==================== REMOTE CLOUD ADB TCP BRIDGE (127.0.0.1:15555 -> /adb-raw -> phone:5555) ====================
const REMOTE_ADB_BRIDGE_PORT = 15555;
let remoteAdbBridgeServer = null;
const remoteAdbBridgeSockets = new Set();

function ensureRemoteAdbBridgeServer() {
  return new Promise((resolve) => {
    if (remoteAdbBridgeServer && remoteAdbBridgeServer.listening) return resolve(true);
    const srv = net.createServer(async (localSock) => {
     try {
      try { localSock.setNoDelay(true); } catch (_) {}
      remoteAdbBridgeSockets.add(localSock);
      localSock.on('close', () => remoteAdbBridgeSockets.delete(localSock));
      const bridge = await conn.openCompanionRawBridge('/adb-raw?port=5555', 8000);
      if (!bridge || !bridge.ok || !bridge.socket) {
        try { localSock.destroy(); } catch (_) {}
        return;
      }
      const remoteSock = bridge.socket;
      remoteAdbBridgeSockets.add(remoteSock);
      if (bridge.extraBytes && bridge.extraBytes.length > 0) {
        try { localSock.write(bridge.extraBytes); } catch (_) {}
      }
      localSock.pipe(remoteSock);
      remoteSock.pipe(localSock);
      const tear = () => {
        remoteAdbBridgeSockets.delete(localSock);
        remoteAdbBridgeSockets.delete(remoteSock);
        try { if (!localSock.destroyed) localSock.destroy(); } catch (_) {}
        try { if (!remoteSock.destroyed) remoteSock.destroy(); } catch (_) {}
      };
      localSock.on('error', tear);
      localSock.on('close', tear);
      remoteSock.on('error', tear);
      remoteSock.on('close', tear);
     } catch (_) { try { localSock.destroy(); } catch (__) {} }
    });
    srv.on('error', () => {
      if (remoteAdbBridgeServer === srv) remoteAdbBridgeServer = null;
      resolve(false);
    });
    srv.listen(REMOTE_ADB_BRIDGE_PORT, '127.0.0.1', () => {
      remoteAdbBridgeServer = srv;
      resolve(true);
    });
  });
}

let lastTcpipArmAt = 0;
async function armPhoneAdbTcp5555Silently(localSerial) {
  if (!localSerial || localSerial.startsWith('127.0.0.1:')) return;
  const now = Date.now();
  if (now - lastTcpipArmAt < 60000) return;
  lastTcpipArmAt = now;
  try {
    const p = await runAdb(['-s', localSerial, 'shell', 'getprop service.adb.tcp.port'], 2500);
    if ((p.out || '').trim() === '5555') return;
    await runAdb(['-s', localSerial, 'tcpip', '5555'], 4000);
  } catch (_) {}
}

function cleanupDaemons() {
  for (const p of activeStreamProcs) {
    try { if (p && !p.killed) p.kill('SIGKILL'); } catch (_) {}
  }
  activeStreamProcs.clear();
  try { if (remoteAdbBridgeServer) remoteAdbBridgeServer.close(); } catch (_) {}
  for (const s of remoteAdbBridgeSockets) { try { s.destroy(); } catch (_) {} }
  remoteAdbBridgeSockets.clear();
  try { if (remoteTunnel) remoteTunnel.shutdown(); } catch (_) {}
  try { conn.shutdown(); } catch (_) {}
  try { if (clipDaemon && !clipDaemon.killed) clipDaemon.kill(); } catch (_) {}
  try { if (thumbDaemon && !thumbDaemon.killed) thumbDaemon.kill(); } catch (_) {}
  try { if (pcRemoteDaemon && !pcRemoteDaemon.killed) pcRemoteDaemon.kill(); } catch (_) {}
  try { if (pcInputDaemon && !pcInputDaemon.killed) pcInputDaemon.kill(); } catch (_) {}
  stopPcAudioCapture();
  try { if (typeof inotifyProc !== 'undefined' && inotifyProc && !inotifyProc.killed) inotifyProc.kill(); } catch (_) {}
}
process.on('SIGINT', () => { cleanupDaemons(); process.exit(0); });
process.on('SIGTERM', () => { cleanupDaemons(); process.exit(0); });
process.on('exit', cleanupDaemons);
