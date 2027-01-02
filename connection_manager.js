const http = require('http');
const net = require('net');
const dgram = require('dgram');
const fs = require('fs');
const path = require('path');
const os = require('os');
const crypto = require('crypto');
const { execFile, spawn } = require('child_process');

const USB_FWD_PORT = 8791;
const UDP_PC_PORT = 8781;
const UDP_PHONE_PORT = 8782;

function createConnectionManager(opts) {
  const {
    companionFile,
    ipFile,
    adbExe,
    mtpBridgeExe,
    port = 8780,
    getPcDisplayName = () => os.hostname(),
    sanitizePipeArg = (s) => String(s || '').replace(/[\r\n|]/g, ' '),
    onStatusChange = () => {},
    onInvalidateCache = () => {},
    onTokenChanged = () => {}
  } = opts;

  // ==================== PERSISTENT COMPANION STATE ====================
  let companionState = { phoneIp: '', phonePort: 8790, phoneName: '', token: '' };
  try {
    if (fs.existsSync(companionFile)) {
      companionState = Object.assign(companionState, JSON.parse(fs.readFileSync(companionFile, 'utf8')));
    }
  } catch (_) {}
  if (!companionState.token) {
    companionState.token = crypto.randomBytes(12).toString('hex');
    try { fs.writeFileSync(companionFile, JSON.stringify(companionState, null, 2)); } catch (_) {}
  }

  function saveCompanionState() {
    try { fs.writeFileSync(companionFile, JSON.stringify(companionState, null, 2)); } catch (_) {}
  }

  function safeTokenEqual(a, b) {
    const sa = String(a || '');
    const sb = String(b || '');
    if (!sa || !sb) return false;
    const ha = crypto.createHash('sha256').update(sa, 'utf8').digest();
    const hb = crypto.createHash('sha256').update(sb, 'utf8').digest();
    return crypto.timingSafeEqual(ha, hb);
  }

  function udpMac(token, msg) {
    if (!token) return '';
    return crypto.createHmac('sha256', String(token)).update(String(msg)).digest('hex').slice(0, 16);
  }

  function isPrivateLanIp(ip) {
    const s = String(ip || '').replace(/^::ffff:/, '').trim();
    const m = s.match(/^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$/);
    if (!m) return false;
    const a = Number(m[1]), b = Number(m[2]), c = Number(m[3]), d = Number(m[4]);
    if (a > 255 || b > 255 || c > 255 || d > 255) return false;
    if (a === 10) return true;
    if (a === 172 && b >= 16 && b <= 31) return true;
    if (a === 192 && b === 168) return true;
    if (a === 169 && b === 254) return true;
    return false;
  }

  function readSavedIp() {
    try { return fs.readFileSync(ipFile, 'utf8').trim(); } catch (_) { return ''; }
  }

  function writeSavedIp(ip) {
    try { fs.writeFileSync(ipFile, String(ip || '').trim()); } catch (_) {}
  }

  // ==================== NETWORK HELPERS ====================
  function getPcLanIp() {
    const nets = os.networkInterfaces();
    const virtualRe = /vethernet|wsl|hyper-v|vmware|virtualbox|vbox|docker|loopback|tailscale|zerotier|wireguard|openvpn|nordlynx|hamachi|bluetooth|pseudo|rndis/i;
    let ethCandidate = '';
    let fallback = '127.0.0.1';
    for (const [name, list] of Object.entries(nets)) {
      if (virtualRe.test(name)) continue;
      for (const ni of list || []) {
        if (ni.family !== 'IPv4' || ni.internal) continue;
        if (/^192\.168\.|^10\.|^172\.(1[6-9]|2\d|3[01])\./.test(ni.address)) {
          if (/wi-?fi|wlan|wireless/i.test(name)) return ni.address;
          if (/ethernet/i.test(name) && !ethCandidate) ethCandidate = ni.address;
          else if (fallback === '127.0.0.1') fallback = ni.address;
        }
      }
    }
    return ethCandidate || fallback;
  }

  function getLanBroadcastAddresses() {
    const addrs = new Set(['255.255.255.255']);
    const nets = os.networkInterfaces();
    const virtualRe = /vethernet|wsl|hyper-v|vmware|virtualbox|vbox|docker|loopback|tailscale|zerotier|wireguard|openvpn|nordlynx|hamachi|bluetooth|pseudo/i;
    for (const [name, list] of Object.entries(nets)) {
      if (virtualRe.test(name)) continue;
      for (const ni of list || []) {
        if (ni.family !== 'IPv4' || ni.internal || !ni.address || !ni.netmask) continue;
        if (!/^192\.168\.|^10\.|^172\.(1[6-9]|2\d|3[01])\./.test(ni.address)) continue;
        const ipParts = ni.address.split('.').map(Number);
        const maskParts = ni.netmask.split('.').map(Number);
        if (ipParts.length === 4 && maskParts.length === 4) {
          const bcast = ipParts.map((p, i) => (p | (~maskParts[i] & 255))).join('.');
          addrs.add(bcast);
        }
      }
    }
    return Array.from(addrs);
  }

  function tokenHash16() {
    return crypto.createHash('sha256').update(companionState.token || '').digest('hex').slice(0, 16);
  }

  // ==================== HTTP AGENTS & REVERSE TUNNEL POOL ====================
  const companionAgent = new http.Agent({
    keepAlive: true,
    keepAliveMsecs: 20000,
    maxSockets: 20,
    maxFreeSockets: 12,
    scheduling: 'lifo'
  });

  const usbAgent = new http.Agent({
    keepAlive: true,
    keepAliveMsecs: 20000,
    maxSockets: 20,
    maxFreeSockets: 12,
    scheduling: 'lifo'
  });

  const tunnelPool = [];
  let lastTunnelSeenAt = 0;

  function popTunnelSocket(includeAgentFree = false) {
    while (tunnelPool.length) {
      const s = tunnelPool.shift();
      if (s && !s.destroyed && s.writable && s.readable) {
        s.removeAllListeners('close');
        s.removeAllListeners('error');
        s.removeAllListeners('end');
        return s;
      }
      try { if (s) s.destroy(); } catch (_) {}
    }
    if (includeAgentFree) {
      try {
        const map = tunnelAgent.freeSockets || {};
        for (const k of Object.keys(map)) {
          const arr = map[k];
          if (!Array.isArray(arr) || !arr.length) continue;
          while (arr.length) {
            const s = arr.shift();
            if (s && !s.destroyed && s.writable && s.readable) {
              s.removeAllListeners('close');
              s.removeAllListeners('error');
              s.removeAllListeners('end');
              return s;
            }
            try { if (s) s.destroy(); } catch (_) {}
          }
        }
      } catch (_) {}
    }
    return null;
  }

  const tunnelAgent = new http.Agent({
    keepAlive: true,
    keepAliveMsecs: 15000,
    maxSockets: 10,
    maxFreeSockets: 8,
    scheduling: 'lifo'
  });
  tunnelAgent.createConnection = (options, cb) => {
    const s = popTunnelSocket();
    if (s) {
      lastTunnelSeenAt = Date.now();
      return s;
    }
    const err = new Error('No tunnel socket available');
    err.code = 'ENO_TUNNEL';
    if (typeof cb === 'function') { process.nextTick(() => cb(err)); return null; }
    throw err;
  };

  function getTunnelFreeCount() {
    let free = 0;
    try {
      const map = tunnelAgent.freeSockets || {};
      for (const k of Object.keys(map)) {
        const arr = map[k];
        if (Array.isArray(arr)) free += arr.length;
      }
    } catch (_) {}
    return free;
  }

  function getLiveTunnelCount() {
    for (let i = tunnelPool.length - 1; i >= 0; i--) {
      const s = tunnelPool[i];
      if (!s || s.destroyed || !s.writable || !s.readable) tunnelPool.splice(i, 1);
    }
    const freeCount = getTunnelFreeCount();
    if (tunnelPool.length + freeCount > 0) lastTunnelSeenAt = Date.now();
    return tunnelPool.length + freeCount;
  }

  function purgeTunnelPool() {
    while (tunnelPool.length) {
      const s = tunnelPool.pop();
      try { if (s) s.destroy(); } catch (_) {}
    }
    try { tunnelAgent.destroy(); } catch (_) {}
    lastTunnelSeenAt = 0;
  }

  // ==================== UNIFIED CHANNEL STATE ====================
  let companionAlive = false;
  let manualDisconnected = false;
  let activeChannel = 'none'; // usb-companion | wifi-direct | wifi-tunnel | remote-cloud | usb-tether | adb | mtp | none
  let lastLatencyMs = 0;
  let companionCheckedAt = 0;
  let lastCompanionRxAt = 0;
  let companionFailStreak = 0;
  let companionPairCount = 0;
  let companionCheckInFlight = null;

  let usbFwdActive = false;
  let usbFwdSerial = '';
  let savedWifiIpBeforeUsb = '';
  let lastUsbTetherHit = null;
  let lastUsbTetherProbeAt = 0;
  let lastUsbCompanionProbeAt = 0;
  let directLanFailStreak = 0;

  let cachedSerial = null;
  let cachedSerialTs = 0;
  let serialFailStreak = 0;
  let serialInflight = null;

  let mtpDaemon = null;
  let mtpBuf = Buffer.alloc(0);
  let mtpPendingWaiter = null;
  let mtpQueue = Promise.resolve();
  let mtpCachedDev = null;
  let mtpCheckedAt = 0;

  // ==================== NATIVE WPD USB BULK TURBO DAEMON (31+ MB/s, ZERO DEV OPTIONS!) ====================
  const wpdUsbExe = path.join(path.dirname(mtpBridgeExe || ''), 'wpd_usb.exe');
  let wpdDaemon = null;
  let wpdBuf = '';
  let wpdPendingWaiter = null;
  let wpdProgressCb = null;
  let wpdQueue = Promise.resolve();
  let wpdUsbReady = false;
  let wpdUsbName = '';
  let wpdCheckedAt = 0;
  let wpdBusyPulling = false;

  let lastBroadcastKey = '';
  function emitStatusIfChanged(force = false) {
    const st = getStatusSnapshot();
    const key = `${st.connected}|${st.mode}|${st.channel}|${st.usbTurbo ? 1 : 0}|${st.serial}|${st.phoneName}|${st.savedIp}`;
    if (force || key !== lastBroadcastKey) {
      lastBroadcastKey = key;
      try { onStatusChange(st); } catch (_) {}
    }
  }

  // ==================== ADB CHANNEL ====================
  function runAdb(args, timeout = 15000) {
    return new Promise((resolve) => {
      execFile(adbExe, args, { timeout, maxBuffer: 10 * 1024 * 1024, windowsHide: true }, (err, stdout, stderr) => {
        resolve({ ok: !err, out: (stdout || '').toString(), err: (stderr || '').toString() });
      });
    });
  }

  function isUsbSerial(ser) {
    return !!ser && !/^\d+\.\d+\.\d+\.\d+:\d+$/.test(ser) && !ser.includes('_adb-tls');
  }

  async function getActiveSerial(force = false) {
    const now = Date.now();
    if (!force && cachedSerialTs > 0 && (now - cachedSerialTs < (cachedSerial ? 2500 : 2000))) return cachedSerial;
    if (serialInflight) return serialInflight;
    serialInflight = (async () => {
      const res = await runAdb(['devices'], 2500);
      const lines = res.out.split(/\r?\n/).map(l => l.trim()).filter(l => l.endsWith('\tdevice') && !l.startsWith('127.0.0.1:15555\t'));
      let chosen = null;
      if (lines.length) {
        const usbMatch = lines.find(l => isUsbSerial(l.split('\t')[0].trim()));
        if (usbMatch) {
          chosen = usbMatch.split('\t')[0].trim();
        } else {
          const savedIp = readSavedIp();
          if (savedIp) {
            const wifiMatch = lines.find(l => l.startsWith(savedIp + ':5555\t'));
            if (wifiMatch) chosen = savedIp + ':5555';
          }
          if (!chosen) chosen = lines[0].split('\t')[0].trim();
        }
      }
      if (chosen) {
        serialFailStreak = 0;
        cachedSerial = chosen;
        cachedSerialTs = Date.now();
        return chosen;
      }
      serialFailStreak++;
      cachedSerial = null;
      usbFwdActive = false;
      usbFwdSerial = '';
      cachedSerialTs = Date.now();
      return null;
    })().finally(() => { serialInflight = null; });
    return serialInflight;
  }

  // ==================== USB-COMPANION CHANNEL (ADB FORWARD 8791 -> 8790) ====================
  async function probeUsbCompanion() {
    const ser = await getActiveSerial();
    if (!isUsbSerial(ser)) {
      usbFwdActive = false;
      usbFwdSerial = '';
      return false;
    }
    if (!usbFwdActive || usbFwdSerial !== ser) {
      const fwd = await runAdb(['-s', ser, 'forward', `tcp:${USB_FWD_PORT}`, 'tcp:8790'], 2500);
      if (!fwd.ok) {
        usbFwdActive = false;
        return false;
      }
      usbFwdSerial = ser;
    }
    const r = await rawHttpReq({
      host: '127.0.0.1',
      port: USB_FWD_PORT,
      path: '/ping',
      method: 'GET',
      headers: { 'X-Talqa-Token': companionState.token || '', 'Connection': 'keep-alive' },
      timeout: 700,
      agent: usbAgent
    });
    if (r.ok) {
      usbFwdActive = true;
      lastLatencyMs = r.elapsed;
      lastCompanionRxAt = Date.now();
      companionAlive = true;
      companionFailStreak = 0;
      activeChannel = 'usb-companion';
      try {
        const j = JSON.parse(r.body.toString('utf8'));
        if (j && j.name && !companionState.phoneName) {
          companionState.phoneName = j.name;
          saveCompanionState();
        }
      } catch (_) {}
      return true;
    }
    usbFwdActive = false;
    return false;
  }

  // ==================== USB TETHERING COMPANION (ZERO DEV OPTIONS) ====================
  async function probeUsbTetherCompanion() {
    const now = Date.now();
    if (now - lastUsbTetherProbeAt < 4000) return lastUsbTetherHit;
    lastUsbTetherProbeAt = now;

    const nets = os.networkInterfaces();
    const candidates = new Set();
    for (const [name, list] of Object.entries(nets)) {
      if (/vethernet|wsl|hyper-v|vmware|virtualbox|vbox|docker|loopback|tailscale|zerotier|wireguard|openvpn|bluetooth|pseudo/i.test(name)) continue;
      for (const ni of list || []) {
        if (ni.family !== 'IPv4' || ni.internal || !ni.address) continue;
        const m = /^(\d+\.\d+\.\d+)\.(\d+)$/.exec(ni.address);
        if (!m) continue;
        const prefix = m[1];
        const isUsbHint = /rndis|usb|ndis|tether|android|mobile|remote/i.test(name) || /^192\.168\.(42|43|44|137)\./.test(ni.address) || /^172\.20\.10\./.test(ni.address);
        if (!isUsbHint) continue;
        if (prefix === '192.168.42') candidates.add('192.168.42.129');
        candidates.add(`${prefix}.1`);
        candidates.add(`${prefix}.129`);
      }
    }
    if (!candidates.size) {
      lastUsbTetherHit = null;
      if (savedWifiIpBeforeUsb && companionState.phoneIp !== savedWifiIpBeforeUsb) {
        companionState.phoneIp = savedWifiIpBeforeUsb;
        savedWifiIpBeforeUsb = '';
      }
      return null;
    }
    const probeOne = (ip) => rawHttpReq({
      host: ip,
      port: 8790,
      path: '/ping',
      method: 'GET',
      headers: { 'X-Talqa-Token': companionState.token || '', 'Connection': 'close' },
      timeout: 700
    }).then(r => {
      if (!r.ok) return null;
      try {
        const j = JSON.parse(r.body.toString('utf8'));
        return (j && j.ok && j.name) ? { ip, ok: j, elapsed: r.elapsed } : null;
      } catch (_) { return null; }
    });
    const results = await Promise.all(Array.from(candidates).map(probeOne));
    const hit = results.find(Boolean);
    if (hit) {
      if (companionState.phoneIp && companionState.phoneIp !== hit.ip && !savedWifiIpBeforeUsb) {
        savedWifiIpBeforeUsb = companionState.phoneIp;
      }
      companionState.phoneIp = hit.ip;
      companionState.phonePort = 8790;
      if (hit.ok.name) companionState.phoneName = hit.ok.name;
      companionAlive = true;
      companionFailStreak = 0;
      activeChannel = 'usb-tether';
      lastLatencyMs = hit.elapsed;
      lastCompanionRxAt = Date.now();
      companionCheckedAt = Date.now();
      lastUsbTetherHit = companionState;
      return companionState;
    }
    lastUsbTetherHit = null;
    if (savedWifiIpBeforeUsb && companionState.phoneIp !== savedWifiIpBeforeUsb) {
      companionState.phoneIp = savedWifiIpBeforeUsb;
      savedWifiIpBeforeUsb = '';
    }
    return null;
  }

  // ==================== MTP CHANNEL (ZERO DEV OPTIONS USB) ====================
  function ensureMtpDaemon() {
    if (mtpDaemon && !mtpDaemon.killed && mtpDaemon.exitCode === null) return mtpDaemon;
    if (!fs.existsSync(mtpBridgeExe)) return null;
    mtpBuf = Buffer.alloc(0);
    const proc = spawn(mtpBridgeExe, [], { stdio: ['pipe', 'pipe', 'ignore'], windowsHide: true });
    proc.stdout.on('data', (chunk) => {
      mtpBuf = Buffer.concat([mtpBuf, chunk]);
      let nl;
      while ((nl = mtpBuf.indexOf(10)) >= 0) {
        const line = mtpBuf.subarray(0, nl).toString('utf8').trim();
        mtpBuf = mtpBuf.subarray(nl + 1);
        if (line && mtpPendingWaiter) {
          const w = mtpPendingWaiter;
          mtpPendingWaiter = null;
          w(line);
        }
      }
    });
    proc.on('error', () => {
      if (mtpDaemon !== proc) return;
      mtpDaemon = null;
      if (mtpPendingWaiter) { const w = mtpPendingWaiter; mtpPendingWaiter = null; w(''); }
    });
    proc.on('exit', () => {
      if (mtpDaemon !== proc) return;
      mtpDaemon = null;
      if (mtpPendingWaiter) { const w = mtpPendingWaiter; mtpPendingWaiter = null; w(''); }
    });
    mtpDaemon = proc;
    return mtpDaemon;
  }

  function sendMtpCmd(cmdLine, timeoutMs = 20000) {
    const run = () => new Promise((resolve) => {
      const d = ensureMtpDaemon();
      if (!d || !d.stdin || !d.stdin.writable) return resolve({ ok: false });
      let done = false;
      const finish = (obj) => { if (!done) { done = true; resolve(obj); } };
      const timer = setTimeout(() => {
        if (mtpPendingWaiter) mtpPendingWaiter = null;
        try { d.kill(); } catch (_) {}
        mtpDaemon = null;
        finish({ ok: false, error: 'MTP timeout' });
      }, timeoutMs);
      mtpPendingWaiter = (line) => {
        clearTimeout(timer);
        if (!line) return finish({ ok: false });
        try { finish(JSON.parse(line)); }
        catch (_) { finish({ ok: false }); }
      };
      try { d.stdin.write(cmdLine + '\n', 'utf8'); }
      catch (_) { clearTimeout(timer); mtpPendingWaiter = null; finish({ ok: false }); }
    });
    const p = mtpQueue.then(run, run);
    mtpQueue = p.catch(() => {});
    return p;
  }

  async function getMtpDevice(force = false) {
    const now = Date.now();
    if (!force && (now - mtpCheckedAt < 10000)) return mtpCachedDev;
    mtpCheckedAt = now;
    try {
      const r = await sendMtpCmd('PING', 1500);
      mtpCheckedAt = Date.now();
      mtpCachedDev = (r && r.ok) ? r : null;
      return mtpCachedDev;
    } catch (_) {}
    mtpCachedDev = null;
    return null;
  }

  function ensureWpdDaemon() {
    if (wpdDaemon && !wpdDaemon.killed && wpdDaemon.exitCode === null) return wpdDaemon;
    if (!fs.existsSync(wpdUsbExe)) return null;
    wpdBuf = '';
    const proc = spawn(wpdUsbExe, [], { stdio: ['pipe', 'pipe', 'ignore'], windowsHide: true });
    proc.stdout.on('data', (chunk) => {
      wpdBuf += chunk.toString('utf8');
      let nl;
      while ((nl = wpdBuf.indexOf('\n')) >= 0) {
        const line = wpdBuf.slice(0, nl).trim();
        wpdBuf = wpdBuf.slice(nl + 1);
        if (!line) continue;
        if (line.startsWith('PROG|')) {
          if (wpdProgressCb) {
            const parts = line.split('|');
            const delta = parseInt(parts[1] || '0', 10) || 0;
            const tot = parseInt(parts[2] || '0', 10) || 0;
            if (delta > 0) {
              try { wpdProgressCb(delta, tot, 0); } catch (_) {}
            }
          }
          continue;
        }
        if (wpdPendingWaiter) {
          const w = wpdPendingWaiter;
          wpdPendingWaiter = null;
          wpdProgressCb = null;
          w(line);
        }
      }
    });
    const onDie = () => {
      if (wpdDaemon !== proc) return;
      wpdDaemon = null;
      wpdUsbReady = false;
      if (wpdPendingWaiter) {
        const w = wpdPendingWaiter;
        wpdPendingWaiter = null;
        wpdProgressCb = null;
        w('');
      }
    };
    proc.on('error', onDie);
    proc.on('exit', onDie);
    wpdDaemon = proc;
    return wpdDaemon;
  }

  function sendWpdCmd(cmdLine, timeoutMs = 15000, onProgress = null) {
    const run = () => new Promise((resolve) => {
      const d = ensureWpdDaemon();
      if (!d || !d.stdin || !d.stdin.writable) return resolve({ ok: false });
      let done = false;
      const finish = (obj) => { if (!done) { done = true; resolve(obj); } };
      const timer = setTimeout(() => {
        if (wpdPendingWaiter) { wpdPendingWaiter = null; wpdProgressCb = null; }
        try { d.kill(); } catch (_) {}
        wpdDaemon = null;
        wpdUsbReady = false;
        finish({ ok: false, error: 'WPD timeout' });
      }, timeoutMs);
      wpdProgressCb = onProgress;
      wpdPendingWaiter = (line) => {
        clearTimeout(timer);
        if (!line) return finish({ ok: false });
        try { finish(JSON.parse(line)); }
        catch (_) { finish({ ok: false }); }
      };
      try { d.stdin.write(cmdLine + '\n', 'utf8'); }
      catch (_) { clearTimeout(timer); wpdPendingWaiter = null; wpdProgressCb = null; finish({ ok: false }); }
    });
    const p = wpdQueue.then(run, run);
    wpdQueue = p.catch(() => {});
    return p;
  }

  async function probeWpdUsb(force = false) {
    if (wpdBusyPulling) return wpdUsbReady;
    const now = Date.now();
    if (!force && (now - wpdCheckedAt < 3500)) return wpdUsbReady;
    wpdCheckedAt = now;
    const prev = wpdUsbReady;
    try {
      const r = await sendWpdCmd('PING', 1800);
      wpdUsbReady = !!(r && r.ok);
      if (wpdUsbReady && r.name) wpdUsbName = r.name;
    } catch (_) {
      wpdUsbReady = false;
    }
    if (wpdUsbReady !== prev) emitStatusIfChanged(true);
    return wpdUsbReady;
  }

  async function wpdPullFile(remotePath, localDst, onProgress) {
    if (!wpdUsbReady) return false;
    wpdBusyPulling = true;
    try {
      const cleanRemote = String(remotePath || '').replace(/[\r\n|]/g, '');
      const cleanDst = String(localDst || '').replace(/[\r\n|]/g, '');
      const r = await sendWpdCmd(`PULL|${cleanRemote}|${cleanDst}`, 300000, onProgress);
      if (r && r.ok && fs.existsSync(localDst) && fs.statSync(localDst).size > 0) {
        return true;
      }
      if (r && r.error && /No USB device/i.test(r.error)) {
        wpdUsbReady = false;
        emitStatusIfChanged(true);
      }
      return false;
    } catch (_) {
      return false;
    } finally {
      wpdBusyPulling = false;
    }
  }

  async function wpdDeleteFile(remotePath) {
    if (!wpdUsbReady) {
      await probeWpdUsb(true);
      if (!wpdUsbReady) return false;
    }
    try {
      const cleanRemote = String(remotePath || '').replace(/[\r\n|]/g, '');
      const r = await sendWpdCmd(`DELETE|${cleanRemote}`, 15000);
      return !!(r && r.ok);
    } catch (_) {
      return false;
    }
  }

  // ==================== LOW-LEVEL PHONE HTTP TRANSPORT ====================
  function rawHttpReq(opts, bodyBuf = null) {
    return new Promise((resolve) => {
      const startedAt = Date.now();
      const timeoutMs = opts.timeout || 5000;
      let settled = false;
      let timedOut = false;
      const finish = (val) => {
        if (!settled) {
          settled = true;
          clearTimeout(hardTimer);
          val.elapsed = Date.now() - startedAt;
          val.timedOut = timedOut;
          resolve(val);
        }
      };
      const req = http.request(opts, (res) => {
        const chunks = [];
        res.on('data', c => chunks.push(c));
        res.on('end', () => {
          finish({
            ok: res.statusCode >= 200 && res.statusCode < 300,
            status: res.statusCode,
            headers: res.headers,
            body: Buffer.concat(chunks)
          });
        });
        res.on('error', () => finish({ ok: false, status: 0, body: Buffer.alloc(0) }));
      });
      const hardTimer = setTimeout(() => {
        timedOut = true;
        try { req.destroy(); } catch (_) {}
        finish({ ok: false, status: 0, body: Buffer.alloc(0) });
      }, timeoutMs + 400);
      req.on('timeout', () => {
        timedOut = true;
        try { req.destroy(); } catch (_) {}
        finish({ ok: false, status: 0, body: Buffer.alloc(0) });
      });
      req.on('error', () => finish({ ok: false, status: 0, body: Buffer.alloc(0) }));
      if (bodyBuf && bodyBuf.length) req.write(bodyBuf);
      req.end();
    });
  }

  function makePhoneHttpOptions(urlPath, method, extraHeaders, timeoutMs, skipTunnel = false) {
    const hdrs = Object.assign(
      { 'X-Talqa-Token': companionState.token || '', 'Connection': 'keep-alive' },
      extraHeaders || {}
    );
    if (usbFwdActive) {
      return {
        opts: { host: '127.0.0.1', port: USB_FWD_PORT, path: urlPath, method, headers: hdrs, timeout: timeoutMs, agent: usbAgent },
        usedTunnel: false,
        usedUsb: true
      };
    }
    const useTunnel = !skipTunnel && getLiveTunnelCount() > 0 && (activeChannel === 'wifi-tunnel' || activeChannel === 'remote-cloud');
    const fallbackTunnel = !skipTunnel && (!companionState.phoneIp || companionState.phoneIp === 'remote') && getLiveTunnelCount() > 0;
    const pickedTunnel = useTunnel || fallbackTunnel;
    return {
      opts: {
        host: (companionState.phoneIp && companionState.phoneIp !== 'remote') ? companionState.phoneIp : '127.0.0.1',
        port: companionState.phonePort || 8790,
        path: urlPath,
        method,
        headers: hdrs,
        timeout: timeoutMs,
        agent: pickedTunnel ? tunnelAgent : companionAgent
      },
      usedTunnel: pickedTunnel,
      usedUsb: false
    };
  }

  async function companionReqOnce(method, urlPath, bodyBuf, extraHeaders, timeoutMs, skipTunnel) {
    const hasDirectIp = !!(companionState.phoneIp && companionState.phoneIp !== 'remote');
    if (!usbFwdActive && !hasDirectIp && (skipTunnel || getLiveTunnelCount() === 0)) {
      return { ok: false, status: 0, body: Buffer.alloc(0), usedTunnel: false, elapsed: 0, timedOut: false };
    }
    const hdrs = Object.assign({}, extraHeaders || {});
    if (bodyBuf && bodyBuf.length) hdrs['Content-Length'] = bodyBuf.length;
    const { opts, usedTunnel, usedUsb } = makePhoneHttpOptions(urlPath, method, hdrs, timeoutMs, skipTunnel);
    const r = await rawHttpReq(opts, bodyBuf);
    r.usedTunnel = usedTunnel;
    r.usedUsb = usedUsb;
    if (r.status >= 200) {
      lastCompanionRxAt = Date.now();
      lastLatencyMs = r.elapsed;
      companionAlive = true;
      companionFailStreak = 0;
      if (usedUsb) activeChannel = 'usb-companion';
      else if (usedTunnel) activeChannel = (activeChannel === 'remote-cloud' || !hasDirectIp) ? 'remote-cloud' : 'wifi-tunnel';
      else if (activeChannel !== 'usb-tether') activeChannel = 'wifi-direct';
    } else if (!r.ok && r.status === 0 && usedUsb) {
      usbFwdActive = false;
    }
    if (!r.ok && r.status === 0 && companionAlive && !manualDisconnected) {
      getCompanion(true).catch(() => {});
    }
    return r;
  }

  async function companionReq(method, urlPath, bodyBuf, extraHeaders, timeoutMs = 10000) {
    const hasDirectIp = !!(companionState.phoneIp && companionState.phoneIp !== 'remote');
    let res = await companionReqOnce(method, urlPath, bodyBuf, extraHeaders, timeoutMs, false);
    if (!res.ok && res.status === 0) {
      if (res.usedUsb && hasDirectIp) {
        res = await companionReqOnce(method, urlPath, bodyBuf, extraHeaders, Math.min(timeoutMs, 3000), true);
      } else if (res.usedTunnel && hasDirectIp && activeChannel !== 'remote-cloud') {
        res = await companionReqOnce(method, urlPath, bodyBuf, extraHeaders, Math.min(timeoutMs, res.timedOut ? 1200 : timeoutMs), true);
      } else if (!res.usedTunnel && getLiveTunnelCount() > 0) {
        // Direct LAN failed -> fail over to reverse/cloud tunnel!
        const prev = activeChannel;
        activeChannel = hasRemoteCloudTunnel() ? 'remote-cloud' : 'wifi-tunnel';
        res = await companionReqOnce(method, urlPath, bodyBuf, extraHeaders, Math.min(timeoutMs, 6000), false);
        if (!res.ok) activeChannel = prev;
      } else if (!res.timedOut && (res.elapsed || 0) < timeoutMs - 200 && hasDirectIp) {
        // Single retry for Keep-Alive ECONNRESET race
        res = await companionReqOnce(method, urlPath, bodyBuf, extraHeaders, timeoutMs, true);
      }
    }
    return res;
  }

  function companionJson(method, urlPath, obj, timeoutMs = 30000) {
    const buf = obj ? Buffer.from(JSON.stringify(obj), 'utf8') : null;
    return companionReq(method, urlPath, buf, obj ? { 'Content-Type': 'application/json' } : {}, timeoutMs)
      .then(r => {
        try { return JSON.parse(r.body.toString('utf8') || '{}'); }
        catch (_) { return { ok: false }; }
      });
  }

  function companionDownloadToFileOnce(remotePath, localDst, onProgress, skipTunnel) {
    return new Promise((resolve) => {
      if (!usbFwdActive && !companionState.phoneIp && (skipTunnel || getLiveTunnelCount() === 0)) {
        return resolve({ ok: false, retryDirect: false });
      }
      const partDst = `${localDst}.part_${crypto.randomBytes(4).toString('hex')}`;
      const fastFlag = (!skipTunnel && activeChannel === 'remote-cloud' && /\.(jpe?g|png|webp|mp4)$/i.test(remotePath)) ? '&fast=1' : '';
      const { opts, usedTunnel } = makePhoneHttpOptions(`/file?path=${encodeURIComponent(remotePath)}${fastFlag}`, 'GET', {}, 300000, skipTunnel);
      let settled = false;
      let ws = null;
      let gotHeaders = false;
      const cleanupPart = () => { try { fs.unlinkSync(partDst); } catch (_) {} };
      const finish = (ok) => {
        if (settled) return;
        settled = true;
        if (!ok) cleanupPart();
        resolve({ ok, retryDirect: !ok && !gotHeaders && usedTunnel });
      };
      const req = http.request(opts, (res) => {
        gotHeaders = true;
        if (res.statusCode !== 200) { res.resume(); return finish(false); }
        lastCompanionRxAt = Date.now();
        const total = parseInt(res.headers['content-length'] || '0', 10) || 0;
        let received = 0;
        ws = fs.createWriteStream(partDst, { highWaterMark: 4 * 1024 * 1024 });
        res.on('data', (chunk) => {
          received += chunk.length;
          if (onProgress) {
            try { onProgress(chunk.length, received, total); } catch (_) {}
          }
        });
        res.on('error', () => { try { ws.destroy(); } catch (_) {} finish(false); });
        res.on('aborted', () => { try { ws.destroy(); } catch (_) {} finish(false); });
        res.pipe(ws);
        ws.on('close', () => {
          const complete = !!res.complete && (total === 0 || received === total);
          if (!complete) return finish(false);
          try {
            if (fs.existsSync(localDst)) fs.unlinkSync(localDst);
            fs.renameSync(partDst, localDst);
            finish(true);
          } catch (_) {
            finish(false);
          }
        });
        ws.on('error', () => finish(false));
      });
      req.on('timeout', () => { try { if (ws) ws.destroy(); } catch (_) {} try { req.destroy(); } catch (_) {} finish(false); });
      req.on('error', () => finish(false));
      req.end();
    });
  }

  function hasRemoteCloudTunnel() {
    for (let i = 0; i < tunnelPool.length; i++) {
      if (tunnelPool[i] && tunnelPool[i].isRemoteCloud) return true;
    }
    try {
      const map = tunnelAgent.freeSockets || {};
      for (const k of Object.keys(map)) {
        for (const s of (map[k] || [])) {
          if (s && s.isRemoteCloud) return true;
        }
      }
    } catch (_) {}
    return false;
  }

  async function companionDownloadParallel(remotePath, localDst, onProgress, skipTunnel, streams = 3) {
    const fastFlag = (!skipTunnel && activeChannel === 'remote-cloud' && /\.(jpe?g|png|webp|mp4)$/i.test(remotePath)) ? '&fast=1' : '';
    const encodedPath = `/file?path=${encodeURIComponent(remotePath)}${fastFlag}`;
    const headTimeout = fastFlag ? (/\.mp4$/i.test(remotePath) ? 120000 : 25000) : 8000;
    const headInfo = makePhoneHttpOptions(encodedPath, 'HEAD', {}, headTimeout, skipTunnel);
    const headRes = await rawHttpReq(headInfo.opts);
    if (!headRes.ok || !headRes.headers) return { supported: false, ok: false };
    const total = parseInt(headRes.headers['content-length'] || '0', 10) || 0;
    const acceptRanges = String(headRes.headers['accept-ranges'] || '').toLowerCase();
    // Only engage multi-stream parallel Range mode for files >= 1 MB when server confirms byte ranges
    if (total < 1024 * 1024 || !acceptRanges.includes('bytes')) {
      return { supported: false, ok: false };
    }

    const partDst = `${localDst}.part_${crypto.randomBytes(4).toString('hex')}`;
    const isCloud = !skipTunnel && activeChannel === 'remote-cloud';
    const blockSize = isCloud ? (1024 * 1024) : (2 * 1024 * 1024);
    const blocks = [];
    for (let s = 0; s < total; s += blockSize) {
      blocks.push([s, Math.min(total - 1, s + blockSize - 1)]);
    }
    const numWorkers = Math.min(blocks.length, Math.max(2, Math.min(6, streams)));
    const reqTimeout = isCloud ? 35000 : 60000;
    let fd = null;
    let totalReceived = 0;
    let aborted = false;
    let nextIdx = 0;
    const activeReqs = new Set();

    const abortAll = () => {
      aborted = true;
      for (const r of activeReqs) { try { r.destroy(); } catch (_) {} }
      activeReqs.clear();
    };

    const downloadRange = (start, end, attempt = 0) => new Promise((resolve) => {
      if (aborted) return resolve(false);
      const rangeHdr = { 'Range': `bytes=${start}-${end}` };
      const { opts } = makePhoneHttpOptions(encodedPath, 'GET', rangeHdr, reqTimeout, skipTunnel);
      let pos = start;
      const expected = (end - start) + 1;
      let written = 0;
      let pendingWrites = 0;
      let ended = false;
      let settled = false;
      let req = null;

      const finish = (ok) => {
        if (settled) return;
        if (pendingWrites > 0) return;
        settled = true;
        if (req) activeReqs.delete(req);
        if (!ok && !aborted && attempt < 6) {
          if (written > 0) {
            totalReceived = Math.max(0, totalReceived - written);
            if (onProgress) { try { onProgress(-written, totalReceived, total); } catch (_) {} }
          }
          setTimeout(() => {
            downloadRange(start, end, attempt + 1).then(resolve);
          }, 300 * (attempt + 1));
          return;
        }
        resolve(ok);
      };

      const checkDone = () => {
        if (settled) return;
        if (aborted && pendingWrites === 0) return finish(false);
        if (ended && pendingWrites === 0) {
          finish(written === expected);
        }
      };

      req = http.request(opts, (res) => {
        if (res.statusCode !== 206) {
          res.resume();
          return finish(false);
        }
        lastCompanionRxAt = Date.now();
        res.on('data', (buf) => {
          if (aborted || settled) { try { res.destroy(); } catch (_) {} return; }
          const writeAt = pos;
          const len = buf.length;
          pos += len;
          written += len;
          totalReceived += len;
          lastCompanionRxAt = Date.now();
          if (onProgress) { try { onProgress(len, totalReceived, total); } catch (_) {} }
          pendingWrites++;
          if (pendingWrites >= 8) res.pause();
          fs.write(fd, buf, 0, len, writeAt, (err) => {
            pendingWrites--;
            if (pendingWrites < 4 && !res.destroyed) res.resume();
            if (err) {
              abortAll();
              if (pendingWrites === 0) return finish(false);
              return;
            }
            if (ended || aborted) checkDone();
          });
        });
        res.on('end', () => { ended = true; checkDone(); });
        res.on('close', () => { ended = true; if (pendingWrites === 0) finish(written === expected); });
        res.on('error', () => { ended = true; if (pendingWrites === 0) finish(false); });
        res.on('aborted', () => { ended = true; if (pendingWrites === 0) finish(false); });
      });
      activeReqs.add(req);
      req.on('timeout', () => { try { req.destroy(); } catch (_) {} ended = true; if (pendingWrites === 0) finish(false); });
      req.on('error', () => { ended = true; if (pendingWrites === 0) finish(false); });
      req.end();
    });

    try {
      fd = fs.openSync(partDst, 'w');
      const workers = Array.from({ length: numWorkers }, async () => {
        while (!aborted) {
          const idx = nextIdx++;
          if (idx >= blocks.length) return true;
          const [s, e] = blocks[idx];
          const ok = await downloadRange(s, e, 0);
          if (!ok) {
            abortAll();
            return false;
          }
        }
        return false;
      });
      const results = await Promise.all(workers);
      try { fs.closeSync(fd); } catch (_) {}
      fd = null;
      if (results.every(Boolean) && fs.existsSync(partDst) && fs.statSync(partDst).size === total) {
        if (fs.existsSync(localDst)) fs.unlinkSync(localDst);
        fs.renameSync(partDst, localDst);
        return { supported: true, ok: true };
      }
    } catch (_) {
      abortAll();
      if (fd !== null) { try { fs.closeSync(fd); } catch (__) {} }
    }
    try { if (fs.existsSync(partDst)) fs.unlinkSync(partDst); } catch (_) {}
    if (totalReceived > 0 && onProgress) {
      try { onProgress(-totalReceived, 0, total); } catch (_) {}
    }
    return { supported: true, ok: false };
  }

  async function companionDownloadToFile(remotePath, localDst, onProgress) {
    // 0. Highest-speed zero-Dev-Options USB Turbo: Native WPD Bulk Pipe (31+ MB/s!) whenever USB cable is plugged in!
    if (wpdUsbReady && !usbFwdActive && activeChannel !== 'usb-tether') {
      const okWpd = await wpdPullFile(remotePath, localDst, onProgress);
      if (okWpd) return true;
    }

    // Use work-stealing parallel Range acceleration on USB (4), Direct LAN (3), AND Remote Cloud (1 MB resumable blocks!)
    const hasDirectIp = !!(companionState.phoneIp && companionState.phoneIp !== 'remote');
    const isUsbFast = usbFwdActive || activeChannel === 'usb-tether';
    const preferDirect = !usbFwdActive && hasDirectIp && activeChannel !== 'remote-cloud';

    if (isUsbFast || preferDirect) {
      const streams = isUsbFast ? 4 : 3;
      const par = await companionDownloadParallel(remotePath, localDst, onProgress, preferDirect, streams);
      if (par.ok) return true;
    } else if (getLiveTunnelCount() >= 1) {
      const streams = Math.max(2, Math.min(6, getLiveTunnelCount()));
      const par = await companionDownloadParallel(remotePath, localDst, onProgress, false, streams);
      if (par.ok) return true;
    }

    const r = await companionDownloadToFileOnce(remotePath, localDst, onProgress, preferDirect);
    if (r.ok) return true;
    if (preferDirect && getLiveTunnelCount() > 0) {
      const r2 = await companionDownloadToFileOnce(remotePath, localDst, onProgress, false);
      return !!r2.ok;
    }
    if (r.retryDirect && hasDirectIp) {
      const r2 = await companionDownloadToFileOnce(remotePath, localDst, onProgress, true);
      return !!r2.ok;
    }
    return false;
  }

  function companionUploadLegacy(localPath, remoteDir, remoteName, skipTunnel, onProgress) {
    return new Promise((resolve) => {
      let total = 0;
      try { total = fs.statSync(localPath).size; } catch (_) { return resolve({ ok: false, status: 0 }); }
      const hdrs = { 'Content-Type': 'application/octet-stream', 'Content-Length': total };
      const { opts } = makePhoneHttpOptions(
        `/upload?dir=${encodeURIComponent(remoteDir)}&name=${encodeURIComponent(remoteName)}`,
        'POST',
        hdrs,
        300000,
        skipTunnel
      );
      let settled = false;
      const finish = (ok, status = 0) => {
        if (settled) return;
        settled = true;
        resolve({ ok, status });
      };
      const req = http.request(opts, (res) => {
        res.resume();
        lastCompanionRxAt = Date.now();
        finish(res.statusCode >= 200 && res.statusCode < 300, res.statusCode || 0);
      });
      req.on('timeout', () => { try { req.destroy(); } catch (_) {} finish(false, 0); });
      req.on('error', () => finish(false, 0));
      const rs = fs.createReadStream(localPath, { highWaterMark: 256 * 1024 });
      let sent = 0;
      rs.on('data', (c) => {
        sent += c.length;
        if (onProgress) { try { onProgress(c.length, sent, total); } catch (_) {} }
      });
      rs.on('error', () => { try { req.destroy(); } catch (_) {} finish(false, 0); });
      rs.pipe(req);
    });
  }

  async function companionUploadFile(localPath, remoteDir, remoteName, onProgress) {
    let total = 0;
    try { total = fs.statSync(localPath).size; } catch (_) { return false; }
    const isCloud = (activeChannel === 'remote-cloud');
    const hasDirectIp = !!(companionState.phoneIp && companionState.phoneIp !== 'remote');
    const preferDirect = !usbFwdActive && hasDirectIp && !isCloud;

    if (total === 0 || (total < 512 * 1024 && !isCloud)) {
      const r = await companionUploadLegacy(localPath, remoteDir, remoteName, preferDirect, onProgress);
      if (r.ok) return true;
      const r2 = await companionUploadLegacy(localPath, remoteDir, remoteName, !preferDirect, onProgress);
      return !!r2.ok;
    }

    const blockSize = isCloud ? (1024 * 1024) : (2 * 1024 * 1024);
    const uploadId = crypto.randomBytes(8).toString('hex');
    const blocks = [];
    for (let s = 0; s < total; s += blockSize) {
      blocks.push([s, Math.min(blockSize, total - s)]);
    }
    const numWorkers = Math.min(
      blocks.length,
      isCloud ? Math.max(2, Math.min(6, getLiveTunnelCount() || 4)) : (usbFwdActive ? 4 : 3)
    );
    const reqTimeout = isCloud ? 40000 : 60000;
    let fd = null;
    let aborted = false;
    let chunkUnsupported = false;
    let nextIdx = 0;
    let totalSent = 0;
    const activeReqs = new Set();

    const abortAll = () => {
      aborted = true;
      for (const r of activeReqs) { try { r.destroy(); } catch (_) {} }
      activeReqs.clear();
    };

    const sendChunk = (offset, len, buf, attempt = 0) => new Promise((resolve) => {
      if (aborted) return resolve(false);
      const urlPath = `/upload-chunk?id=${uploadId}&dir=${encodeURIComponent(remoteDir)}&name=${encodeURIComponent(remoteName)}&offset=${offset}&total=${total}`;
      const { opts } = makePhoneHttpOptions(
        urlPath,
        'POST',
        { 'Content-Type': 'application/octet-stream', 'Content-Length': len },
        reqTimeout,
        preferDirect
      );
      let settled = false;
      let req = null;
      const finish = (ok, status = 0) => {
        if (settled) return;
        settled = true;
        if (req) activeReqs.delete(req);
        if (status === 404) {
          chunkUnsupported = true;
          abortAll();
          return resolve(false);
        }
        if (!ok && !aborted && attempt < 6) {
          setTimeout(() => {
            sendChunk(offset, len, buf, attempt + 1).then(resolve);
          }, 300 * (attempt + 1));
          return;
        }
        resolve(ok);
      };
      req = http.request(opts, (res) => {
        res.resume();
        lastCompanionRxAt = Date.now();
        finish(res.statusCode >= 200 && res.statusCode < 300, res.statusCode || 0);
      });
      activeReqs.add(req);
      req.on('timeout', () => { try { req.destroy(); } catch (_) {} finish(false, 0); });
      req.on('error', () => finish(false, 0));
      req.end(buf);
    });

    try {
      fd = fs.openSync(localPath, 'r');
      const workers = Array.from({ length: numWorkers }, async () => {
        while (!aborted) {
          const idx = nextIdx++;
          if (idx >= blocks.length) return true;
          const [start, len] = blocks[idx];
          const buf = Buffer.allocUnsafe(len);
          let readPos = 0;
          while (readPos < len) {
            const n = fs.readSync(fd, buf, readPos, len - readPos, start + readPos);
            if (n <= 0) throw new Error('Short read on upload');
            readPos += n;
          }
          const ok = await sendChunk(start, len, buf, 0);
          if (!ok) {
            abortAll();
            return false;
          }
          totalSent += len;
          if (onProgress) { try { onProgress(len, totalSent, total); } catch (_) {} }
        }
        return false;
      });
      const results = await Promise.all(workers);
      try { fs.closeSync(fd); } catch (_) {}
      fd = null;

      if (chunkUnsupported) {
        const legacy = await companionUploadLegacy(localPath, remoteDir, remoteName, preferDirect, onProgress);
        return !!legacy.ok;
      }

      if (results.every(Boolean)) {
        const commitPath = `/upload-commit?id=${uploadId}&dir=${encodeURIComponent(remoteDir)}&name=${encodeURIComponent(remoteName)}&total=${total}`;
        for (let a = 0; a < 3; a++) {
          const { opts } = makePhoneHttpOptions(commitPath, 'POST', { 'Content-Length': 0 }, 30000, preferDirect);
          const cr = await rawHttpReq(opts);
          if (cr.ok) return true;
          await new Promise((r) => setTimeout(r, 350));
        }
      }
    } catch (_) {
      abortAll();
      if (fd !== null) { try { fs.closeSync(fd); } catch (__) {} }
    }
    try {
      const abortPath = `/upload-abort?id=${uploadId}&dir=${encodeURIComponent(remoteDir)}`;
      const { opts } = makePhoneHttpOptions(abortPath, 'POST', { 'Content-Length': 0 }, 8000, preferDirect);
      rawHttpReq(opts).catch(() => {});
    } catch (_) {}
    return false;
  }

  // ==================== UNIFIED HEALTH CHECK & DISCOVERY ====================
  function getCompanion(force = false) {
    if (manualDisconnected) {
      companionAlive = false;
      activeChannel = 'none';
      return Promise.resolve(null);
    }
    const now = Date.now();
    // Fast passive freshness: if we got a valid response < 5s ago, return immediately (0ms!)
    if (!force && companionAlive && (now - lastCompanionRxAt < 5000)) {
      return Promise.resolve(companionState);
    }
    if (!force && !companionAlive && companionCheckedAt > 0 && (now - companionCheckedAt < 1800)) {
      return Promise.resolve(null);
    }
    if (companionCheckInFlight) return companionCheckInFlight;
    companionCheckInFlight = (async () => {
      // 1. Highest priority: USB cable fast companion (skip frequent ADB probing when already healthy on Wi-Fi Direct)
      const shouldProbeUsb = force || !companionAlive || activeChannel !== 'wifi-direct' || (Date.now() - lastUsbCompanionProbeAt > 12000);
      if (shouldProbeUsb) {
        lastUsbCompanionProbeAt = Date.now();
        if (await probeUsbCompanion()) {
          directLanFailStreak = 0;
          companionCheckedAt = Date.now();
          emitStatusIfChanged();
          return companionState;
        }
        // 1.5. Second highest priority: USB Tethering (RNDIS Ethernet over USB — ZERO Dev Options, 35-40 MB/s!)
        const usbComp = await probeUsbTetherCompanion();
        if (usbComp) {
          directLanFailStreak = 0;
          companionCheckedAt = Date.now();
          emitStatusIfChanged();
          return usbComp;
        }
      }

      // 2. Direct LAN Wi-Fi Companion (fastest wireless, 1-5ms) — generous timeout + retry so busy Wi-Fi never flaps to Cloud/ADB!
      if (companionState.phoneIp && companionState.phoneIp !== 'remote') {
        const pingLanOnce = (toMs) => rawHttpReq({
          host: companionState.phoneIp,
          port: companionState.phonePort || 8790,
          path: '/ping',
          method: 'GET',
          headers: { 'X-Talqa-Token': companionState.token || '', 'Connection': 'keep-alive' },
          timeout: toMs,
          agent: companionAgent
        });
        let r = await pingLanOnce(1800);
        if (!r.ok && activeChannel === 'wifi-direct') {
          r = await pingLanOnce(1500);
        }
        if (r.ok) {
          lastCompanionRxAt = Date.now();
          lastLatencyMs = r.elapsed;
          companionAlive = true;
          companionFailStreak = 0;
          directLanFailStreak = 0;
          activeChannel = 'wifi-direct';
          companionCheckedAt = Date.now();
          emitStatusIfChanged();
          return companionState;
        }
        directLanFailStreak++;
        // Hysteresis: keep wifi-direct sticky on a single transient miss instead of flapping to Cloud/ADB
        if (companionAlive && activeChannel === 'wifi-direct' && directLanFailStreak < 2) {
          companionCheckedAt = Date.now();
          return companionState;
        }
      }

      // 3. Reverse Wi-Fi OR Remote Internet Cloud Tunnel (works from ANY 4G/5G / Wi-Fi!)
      if (getLiveTunnelCount() > 0) {
        const isCloud = hasRemoteCloudTunnel();
        const prev = activeChannel;
        activeChannel = isCloud ? 'remote-cloud' : 'wifi-tunnel';
        const rt = await companionReqOnce('GET', '/ping', null, {}, isCloud ? 3000 : 1400, false);
        if (rt.ok) {
          companionFailStreak = 0;
          companionCheckedAt = Date.now();
          emitStatusIfChanged();
          return companionState;
        }
        activeChannel = prev;
        if (!isCloud || companionFailStreak >= 2) {
          purgeTunnelPool();
        }
      }

      companionFailStreak++;
      // Hysteresis: require 3 consecutive failed health checks before dropping companionAlive (prevents flashing wifi-adb!)
      if (companionAlive && companionFailStreak < 3) {
        companionCheckedAt = Date.now();
        return companionState;
      }
      companionAlive = false;
      if (activeChannel === 'usb-companion' || activeChannel === 'wifi-direct' || activeChannel === 'wifi-tunnel' || activeChannel === 'remote-cloud' || activeChannel === 'usb-tether') {
        activeChannel = 'none';
      }
      companionCheckedAt = Date.now();
      emitStatusIfChanged();
      return null;
    })().finally(() => { companionCheckInFlight = null; });
    return companionCheckInFlight;
  }

  function getStatusSnapshot(extra = {}) {
    const savedIp = readSavedIp();
    if (manualDisconnected) {
      return Object.assign({
        connected: false,
        mode: 'none',
        channel: 'none',
        latencyMs: 0,
        serial: null,
        savedIp: '',
        pairCount: companionPairCount
      }, extra);
    }
    if (companionAlive && (usbFwdActive || companionState.phoneIp || getLiveTunnelCount() > 0)) {
      const ch = usbFwdActive ? 'usb-companion' : (activeChannel !== 'none' ? activeChannel : 'wifi-direct');
      return Object.assign({
        connected: true,
        mode: 'companion',
        channel: ch,
        usbTurbo: !!wpdUsbReady,
        latencyMs: lastLatencyMs,
        serial: (ch === 'usb-companion' ? 'usb-companion:' : 'wifi-companion:') + (companionState.phoneIp || 'tunnel'),
        phoneName: companionState.phoneName || 'Android',
        savedIp: companionState.phoneIp || savedIp,
        pairCount: companionPairCount
      }, extra);
    }
    if (cachedSerial) {
      return Object.assign({
        connected: true,
        mode: 'adb',
        channel: isUsbSerial(cachedSerial) ? 'usb-adb' : 'wifi-adb',
        latencyMs: 0,
        serial: cachedSerial,
        savedIp,
        pairCount: companionPairCount
      }, extra);
    }
    if (mtpCachedDev) {
      return Object.assign({
        connected: true,
        mode: 'mtp',
        channel: 'usb-mtp',
        latencyMs: 0,
        serial: 'usb-mtp:' + mtpCachedDev.name,
        phoneName: mtpCachedDev.name,
        savedIp,
        pairCount: companionPairCount
      }, extra);
    }
    return Object.assign({
      connected: false,
      mode: 'none',
      channel: 'none',
      latencyMs: 0,
      serial: null,
      savedIp: companionState.phoneIp || savedIp,
      pairCount: companionPairCount
    }, extra);
  }

  async function probeAll(force = false) {
    if (manualDisconnected) {
      emitStatusIfChanged();
      return getStatusSnapshot();
    }
    await Promise.all([
      getCompanion(force).catch(() => null),
      getActiveSerial(force).catch(() => null),
      probeWpdUsb(force).catch(() => false),
      Promise.race([getMtpDevice(force).catch(() => null), new Promise(r => setTimeout(() => r(null), 900))])
    ]);
    emitStatusIfChanged();
    return getStatusSnapshot();
  }

  async function forceReconnect() {
    manualDisconnected = false;
    companionCheckedAt = 0;
    lastCompanionRxAt = 0;
    companionFailStreak = 0;
    cachedSerialTs = 0;
    mtpCheckedAt = 0;
    purgeTunnelPool();
    broadcastFindPhone();
    await new Promise(r => setTimeout(r, 250));
    return probeAll(true);
  }

  // ==================== BIDIRECTIONAL UDP LAN AUTO-DISCOVERY ====================
  let udpSock = null;
  let lastFindBroadcastAt = 0;
  const issuedUdpNonces = new Map();

  function pruneUdpNonces() {
    const cutoff = Date.now() - 25000;
    for (const [k, ts] of issuedUdpNonces) {
      if (ts < cutoff) issuedUdpNonces.delete(k);
    }
  }

  function broadcastFindPhone() {
    if (!udpSock || !companionState.token) return;
    const now = Date.now();
    if (now - lastFindBroadcastAt < 1500) return;
    lastFindBroadcastAt = now;
    try {
      const pcIp = getPcLanIp();
      if (!pcIp || pcIp === '127.0.0.1') return;
      pruneUdpNonces();
      const nonce = crypto.randomBytes(6).toString('hex');
      issuedUdpNonces.set(nonce, now);
      const mac = udpMac(companionState.token, `FIND|${port}|${pcIp}|${nonce}`);
      const msg = Buffer.from(`TALQA_FIND_PHONE|${tokenHash16()}|${port}|${pcIp}|${nonce}|${mac}`, 'utf8');
      for (const bcast of getLanBroadcastAddresses()) {
        udpSock.send(msg, UDP_PHONE_PORT, bcast, () => {});
      }
    } catch (_) {}
  }

  function startUdpDiscovery() {
    try {
      const s = dgram.createSocket({ type: 'udp4', reuseAddr: true });
      s.on('error', () => {});
      s.on('message', (msg, rinfo) => {
        if (!isPrivateLanIp(rinfo && rinfo.address)) return;
        const txt = msg.toString('utf8').trim();
        // 1. Phone searching for PC: TALQA_DISCOVER|<tokenHash16>|<nonce>|<mac>
        if (txt.startsWith('TALQA_DISCOVER|')) {
          const parts = txt.split('|');
          const hash = (parts[1] || '').trim();
          const nonce = (parts[2] || '').trim();
          const mac = (parts[3] || '').trim();
          if (!nonce || !mac || !safeTokenEqual(hash, tokenHash16())) return;
          const expectedMac = udpMac(companionState.token, `DISCOVER|${nonce}`);
          if (!safeTokenEqual(mac, expectedMac)) return;
          const pcIp = getPcLanIp();
          if (rinfo.address && rinfo.address !== '127.0.0.1' && rinfo.address !== companionState.phoneIp) {
            companionState.phoneIp = rinfo.address;
            saveCompanionState();
          }
          const replyMac = udpMac(companionState.token, `HERE|${port}|${pcIp}|${nonce}`);
          const reply = Buffer.from(`TALQA_HERE|${port}|${getPcDisplayName()}|${pcIp}|${nonce}|${replyMac}`, 'utf8');
          s.send(reply, rinfo.port, rinfo.address, () => {});
          return;
        }
        // 2. Phone replying to PC's TALQA_FIND_PHONE: TALQA_PHONE_HERE|<port>|<phoneName>|<phoneIp>|<nonce>|<mac>
        if (txt.startsWith('TALQA_PHONE_HERE|')) {
          const parts = txt.split('|');
          if (parts.length < 6) return;
          const pPort = parseInt(parts[1] || '8790', 10) || 8790;
          const pName = (parts[2] || '').trim();
          const pIp = (parts[3] || rinfo.address || '').trim();
          const nonce = (parts[4] || '').trim();
          const mac = (parts[5] || '').trim();
          if (!isPrivateLanIp(pIp) || !nonce || !issuedUdpNonces.has(nonce)) return;
          const expectedMac = udpMac(companionState.token, `PHONE|${pPort}|${pIp}|${nonce}`);
          if (!safeTokenEqual(mac, expectedMac)) return;
          issuedUdpNonces.delete(nonce);
          if (pIp && pIp !== '127.0.0.1' && pIp !== '::1') {
            let changed = false;
            if (companionState.phoneIp !== pIp || companionState.phonePort !== pPort) {
              companionState.phoneIp = pIp;
              companionState.phonePort = pPort;
              changed = true;
            }
            if (pName && companionState.phoneName !== pName) {
              companionState.phoneName = pName;
              changed = true;
            }
            if (changed) saveCompanionState();
            companionCheckedAt = 0;
            getCompanion(true).catch(() => {});
          }
        }
      });
      s.bind(UDP_PC_PORT, '0.0.0.0', () => {
        try { s.setBroadcast(true); } catch (_) {}
      });
      udpSock = s;
    } catch (_) {}
  }

  // Rocket-fast liveness watchdog (1.5s): detects Wi-Fi drop, 4G switch, or unplug in ~1.5s!
  let livenessTick = 0;
  const livenessTimer = setInterval(() => {
    if (manualDisconnected) return;
    livenessTick++;
    const now = Date.now();
    if (companionAlive) {
      // If currently on Remote Cloud, periodically probe LAN UDP so returning to home Wi-Fi upgrades instantly!
      if (activeChannel === 'remote-cloud' && companionState.token && (livenessTick % 4 === 0)) {
        broadcastFindPhone();
      }
      // Check every 3s if user plugged/unplugged USB cable (USB Debugging, USB Tethering, OR plain USB MTP File Transfer!)
      if (livenessTick % 2 === 0) {
        (async () => {
          if (activeChannel !== 'usb-companion' && activeChannel !== 'usb-tether') {
            if (await probeUsbCompanion()) { emitStatusIfChanged(true); return; }
            if (await probeUsbTetherCompanion()) { emitStatusIfChanged(true); return; }
          }
          await probeWpdUsb(true);
        })().catch(() => {});
      }
      if (now - lastCompanionRxAt > 1800) {
        getCompanion(true).catch(() => {});
      }
    } else {
      if (cachedSerial) {
        getActiveSerial(true).then(() => emitStatusIfChanged()).catch(() => {});
      }
      if (mtpCachedDev) {
        getMtpDevice(true).then(() => emitStatusIfChanged()).catch(() => {});
      }
      if (companionState.token && (livenessTick % 2 === 0)) {
        broadcastFindPhone();
      }
      if (companionState.phoneIp || getLiveTunnelCount() > 0 || (livenessTick % 2 === 0)) {
        getCompanion(true).catch(() => {});
      }
    }
  }, 1500);
  if (livenessTimer.unref) livenessTimer.unref();

  startUdpDiscovery();

  // ==================== HTTP ENDPOINT HANDLERS ====================
  function handleTunnelUpgrade(req, socket) {
    const tok = req.headers['x-talqa-token'] || '';
    if (!safeTokenEqual(tok, companionState.token)) {
      try { socket.write('HTTP/1.1 401 Unauthorized\r\n\r\n'); } catch (_) {}
      socket.destroy();
      return;
    }
    const remoteIp = String((socket && socket.remoteAddress) || '').replace(/^::ffff:/, '').trim();
    if (remoteIp && remoteIp !== '127.0.0.1' && remoteIp !== '::1' && remoteIp !== companionState.phoneIp) {
      companionState.phoneIp = remoteIp;
      saveCompanionState();
    }
    const pName = req.headers['x-talqa-name'];
    if (pName && !companionState.phoneName) {
      companionState.phoneName = String(pName).slice(0, 64);
      saveCompanionState();
    }
    manualDisconnected = false;
    companionAlive = true;
    companionFailStreak = 0;
    companionCheckedAt = Date.now();
    lastCompanionRxAt = Date.now();
    if (!usbFwdActive && activeChannel === 'none') activeChannel = 'wifi-tunnel';

    socket.setNoDelay(true);
    socket.setKeepAlive(true, 10000);
    socket.write(
      'HTTP/1.1 101 Switching Protocols\r\n' +
      'Upgrade: talqa-tunnel\r\n' +
      'Connection: Upgrade\r\n\r\n'
    );
    const removeSock = () => {
      const idx = tunnelPool.indexOf(socket);
      if (idx >= 0) tunnelPool.splice(idx, 1);
      if (getLiveTunnelCount() === 0 && !manualDisconnected && (activeChannel === 'wifi-tunnel' || activeChannel === 'remote-cloud')) {
        setTimeout(() => getCompanion(true).catch(() => {}), 50);
      }
    };
    socket.on('close', removeSock);
    socket.on('end', removeSock);
    socket.on('error', removeSock);
    lastTunnelSeenAt = Date.now();
    tunnelPool.push(socket);
    while (tunnelPool.length > 10) {
      const old = tunnelPool.shift();
      try { if (old) old.destroy(); } catch (_) {}
    }
    emitStatusIfChanged();
  }

  function handleWsTunnelUpgrade(req, rawSocket, upgradeToWsDuplex) {
    const tok = req.headers['x-talqa-token'] || '';
    if (!safeTokenEqual(tok, companionState.token)) {
      try { rawSocket.write('HTTP/1.1 401 Unauthorized\r\n\r\n'); } catch (_) {}
      rawSocket.destroy();
      return;
    }
    const duplex = upgradeToWsDuplex(req, rawSocket);
    if (!duplex) return;
    const pName = req.headers['x-talqa-name'];
    if (pName && !companionState.phoneName) {
      companionState.phoneName = String(pName).slice(0, 64);
      saveCompanionState();
    }
    const viaCloud = !!(req.headers['cf-connecting-ip'] || req.headers['cf-ray'] || req.headers['x-talqa-remote'] === '1');
    duplex.isRemoteCloud = viaCloud;
    manualDisconnected = false;
    companionAlive = true;
    companionFailStreak = 0;
    companionCheckedAt = Date.now();
    lastCompanionRxAt = Date.now();
    if (!usbFwdActive && activeChannel === 'none') {
      activeChannel = viaCloud ? 'remote-cloud' : 'wifi-tunnel';
    }
    const removeSock = () => {
      const idx = tunnelPool.indexOf(duplex);
      if (idx >= 0) tunnelPool.splice(idx, 1);
      if (getLiveTunnelCount() === 0 && !manualDisconnected && (activeChannel === 'remote-cloud' || activeChannel === 'wifi-tunnel')) {
        setTimeout(() => getCompanion(true).catch(() => {}), 50);
      }
    };
    duplex.on('close', removeSock);
    duplex.on('end', removeSock);
    duplex.on('error', removeSock);
    lastTunnelSeenAt = Date.now();
    tunnelPool.push(duplex);
    while (tunnelPool.length > 10) {
      const old = tunnelPool.shift();
      try { if (old) old.destroy(); } catch (_) {}
    }
    emitStatusIfChanged();
  }

  async function handleHeartbeat(req, res, readJsonBody, extraInfo) {
    const tok = req.headers['x-talqa-token'] || '';
    if (!safeTokenEqual(tok, companionState.token)) {
      res.writeHead(401); res.end(); return;
    }
    const body = await readJsonBody(req).catch(() => ({}));
    const viaCloud = !!(req.headers['cf-connecting-ip'] || req.headers['cf-ray'] || (body && body.remote));
    const remoteIp = viaCloud
      ? ''
      : String((body && body.phoneIp) || (req.socket && req.socket.remoteAddress) || '').replace(/^::ffff:/, '').trim();
    if (remoteIp && remoteIp !== '127.0.0.1' && remoteIp !== '::1' && remoteIp !== companionState.phoneIp) {
      companionState.phoneIp = remoteIp;
      saveCompanionState();
    }
    const wasDown = !companionAlive || manualDisconnected;
    manualDisconnected = false;
    companionAlive = true;
    companionFailStreak = 0;
    companionCheckedAt = Date.now();
    lastCompanionRxAt = Date.now();
    if (!usbFwdActive) {
      if (viaCloud) activeChannel = 'remote-cloud';
      else if (activeChannel === 'none' || activeChannel === 'remote-cloud') activeChannel = 'wifi-direct';
    }
    emitStatusIfChanged(wasDown);
    let pcMac = '';
    try {
      const lanIp = getPcLanIp();
      const nets = os.networkInterfaces();
      for (const nm of Object.keys(nets)) {
        for (const n of (nets[nm] || [])) {
          if (!n || n.internal || !n.mac || n.mac === '00:00:00:00:00:00') continue;
          if (n.family === 'IPv4' && n.address === lanIp) { pcMac = n.mac.toUpperCase(); break; }
          if (n.family === 'IPv4' && !pcMac) pcMac = n.mac.toUpperCase();
        }
        if (pcMac && nets[nm] && nets[nm].some(x => x.address === lanIp)) break;
      }
    } catch (_) {}
    const out = Object.assign({ ok: true, pcMac }, extraInfo || {});
    res.writeHead(200, { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store' });
    res.end(JSON.stringify(out));
  }

  async function handlePair(req, res, readJsonBody) {
    const body = await readJsonBody(req);
    if (!safeTokenEqual(body && body.token, companionState.token)) {
      res.writeHead(200, { 'Content-Type': 'application/json; charset=utf-8' });
      res.end(JSON.stringify({ ok: false, error: 'Invalid pairing token' }));
      return;
    }
    const viaCloud = !!(req.headers['cf-connecting-ip'] || req.headers['cf-ray'] || body.remote);
    const pIp = String(body.phoneIp || (viaCloud ? 'remote' : '')).trim();
    if (!pIp) {
      res.writeHead(200, { 'Content-Type': 'application/json; charset=utf-8' });
      res.end(JSON.stringify({ ok: false, error: 'Missing phoneIp' }));
      return;
    }
    companionState.phoneIp = pIp;
    companionState.phonePort = Number(body.phonePort) || 8790;
    companionState.phoneName = String(body.phoneName || 'Android Phone');
    saveCompanionState();
    companionPairCount++;
    manualDisconnected = false;
    companionAlive = true;
    companionFailStreak = 0;
    activeChannel = viaCloud ? 'remote-cloud' : 'wifi-direct';
    companionCheckedAt = Date.now();
    lastCompanionRxAt = Date.now();
    try { onInvalidateCache(); } catch (_) {}
    emitStatusIfChanged(true);
    res.writeHead(200, { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store' });
    res.end(JSON.stringify({ ok: true, pcName: getPcDisplayName(), phoneName: companionState.phoneName, phoneIp: companionState.phoneIp }));
  }

  async function handleUnpair(req, res, isLocal) {
    if (!isLocal) {
      const tok = req.headers['x-talqa-token'] || '';
      if (!safeTokenEqual(tok, companionState.token)) {
        res.writeHead(401); res.end(); return;
      }
    }
    if (companionState.phoneIp && isLocal) {
      try { await companionJson('POST', '/disconnect', {}, 1500); } catch (_) {}
    }
    manualDisconnected = true;
    purgeTunnelPool();
    usbFwdActive = false;
    usbFwdSerial = '';
    savedWifiIpBeforeUsb = '';
    cachedSerial = null;
    cachedSerialTs = Date.now();
    mtpCachedDev = null;
    companionState.phoneIp = '';
    companionState.phoneName = '';
    companionState.token = crypto.randomBytes(12).toString('hex');
    companionAlive = false;
    activeChannel = 'none';
    companionCheckedAt = 0;
    lastCompanionRxAt = 0;
    saveCompanionState();
    try { onTokenChanged(companionState.token); } catch (_) {}
    try { onInvalidateCache(); } catch (_) {}
    emitStatusIfChanged(true);
    res.writeHead(200, { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store' });
    res.end(JSON.stringify({ ok: true }));
  }

  function openCompanionStream(urlPath, extraHeaders, onResponse, onError) {
    const hdrs = Object.assign(
      { 'X-Talqa-Token': companionState.token || '', 'Connection': 'close' },
      extraHeaders || {}
    );
    const hasDirectIp = !!(companionState.phoneIp && companionState.phoneIp !== 'remote');
    let reqOpts;
    let channelUsed = activeChannel || 'wifi-direct';

    if (usbFwdActive) {
      channelUsed = 'usb-companion';
      reqOpts = {
        host: '127.0.0.1',
        port: USB_FWD_PORT,
        path: urlPath,
        method: 'GET',
        headers: hdrs,
        agent: false
      };
    } else if (
      (activeChannel === 'remote-cloud' || activeChannel === 'wifi-tunnel' || !hasDirectIp)
      && getLiveTunnelCount() > 0
    ) {
      const ts = popTunnelSocket(true);
      if (ts) {
        channelUsed = (activeChannel === 'remote-cloud' || !hasDirectIp) ? 'remote-cloud' : 'wifi-tunnel';
        const oneShotAgent = new http.Agent({ keepAlive: false });
        oneShotAgent.createConnection = () => ts;
        reqOpts = {
          host: '127.0.0.1',
          port: companionState.phonePort || 8790,
          path: urlPath,
          method: 'GET',
          headers: hdrs,
          agent: oneShotAgent
        };
      } else if (hasDirectIp) {
        channelUsed = activeChannel === 'usb-tether' ? 'usb-tether' : 'wifi-direct';
        reqOpts = {
          host: companionState.phoneIp,
          port: companionState.phonePort || 8790,
          path: urlPath,
          method: 'GET',
          headers: hdrs,
          agent: false
        };
      } else {
        if (onError) onError(new Error('No live tunnel socket'));
        return { abort: () => {} };
      }
    } else if (hasDirectIp) {
      channelUsed = activeChannel === 'usb-tether' ? 'usb-tether' : 'wifi-direct';
      reqOpts = {
        host: companionState.phoneIp,
        port: companionState.phonePort || 8790,
        path: urlPath,
        method: 'GET',
        headers: hdrs,
        agent: false
      };
    } else {
      if (onError) onError(new Error('Phone not connected'));
      return { abort: () => {} };
    }

    let aborted = false;
    let gotResponse = false;
    let activeRes = null;
    const req = http.request(reqOpts, (res) => {
      activeRes = res;
      gotResponse = true;
      clearTimeout(hdrTimer);
      lastCompanionRxAt = Date.now();
      if (aborted) { try { res.destroy(); } catch (_) {} return; }
      if (onResponse) onResponse(res, { channel: channelUsed });
    });
    const hdrTimer = setTimeout(() => {
      if (!gotResponse && !aborted) {
        aborted = true;
        try { req.destroy(); } catch (_) {}
        if (onError) onError(new Error('Stream header timeout'));
      }
    }, 12000);
    req.on('socket', (s) => {
      try { if (s && typeof s.setNoDelay === 'function') s.setNoDelay(true); } catch (_) {}
    });
    req.on('error', (err) => {
      clearTimeout(hdrTimer);
      if (!aborted && onError) onError(err);
    });
    req.end();

    return {
      abort: () => {
        aborted = true;
        clearTimeout(hdrTimer);
        try { if (activeRes && !activeRes.destroyed) activeRes.destroy(); } catch (_) {}
        try { req.destroy(); } catch (_) {}
      }
    };
  }

  function openCompanionRawBridge(urlPath, timeoutMs = 8000) {
    return new Promise((resolve) => {
      const hasDirectIp = !!(companionState.phoneIp && companionState.phoneIp !== 'remote');
      let rawSock = null;
      let channelUsed = activeChannel || 'wifi-direct';

      if (
        (activeChannel === 'remote-cloud' || activeChannel === 'wifi-tunnel' || !hasDirectIp)
        && getLiveTunnelCount() > 0
      ) {
        rawSock = popTunnelSocket(true);
        channelUsed = (activeChannel === 'remote-cloud' || !hasDirectIp) ? 'remote-cloud' : 'wifi-tunnel';
      }
      if (!rawSock && usbFwdActive) {
        rawSock = net.connect(USB_FWD_PORT, '127.0.0.1');
        channelUsed = 'usb-companion';
      } else if (!rawSock && hasDirectIp) {
        rawSock = net.connect(companionState.phonePort || 8790, companionState.phoneIp);
        channelUsed = activeChannel === 'usb-tether' ? 'usb-tether' : 'wifi-direct';
      } else if (!rawSock && getLiveTunnelCount() > 0) {
        rawSock = popTunnelSocket(true);
        channelUsed = 'remote-cloud';
      }

      if (!rawSock) return resolve({ ok: false, error: 'Phone not connected' });

      let settled = false;
      let headerBuf = Buffer.alloc(0);
      const finish = (resObj) => {
        if (settled) return;
        settled = true;
        clearTimeout(timer);
        rawSock.removeListener('data', onData);
        rawSock.removeListener('error', onErr);
        rawSock.removeListener('close', onClose);
        resolve(resObj);
      };
      const timer = setTimeout(() => {
        try { rawSock.destroy(); } catch (_) {}
        finish({ ok: false, error: 'Bridge handshake timeout' });
      }, timeoutMs);

      const onErr = (e) => {
        try { rawSock.destroy(); } catch (_) {}
        finish({ ok: false, error: e ? e.message : 'Bridge socket error' });
      };
      const onClose = () => finish({ ok: false, error: 'Bridge closed during handshake' });
      const onData = (chunk) => {
        headerBuf = Buffer.concat([headerBuf, chunk]);
        const idx = headerBuf.indexOf('\r\n\r\n');
        if (idx < 0) {
          if (headerBuf.length > 8192) {
            try { rawSock.destroy(); } catch (_) {}
            finish({ ok: false, error: 'Bridge response too large' });
          }
          return;
        }
        const hdrText = headerBuf.subarray(0, idx).toString('latin1');
        const extra = headerBuf.subarray(idx + 4);
        const firstLine = (hdrText.split('\r\n')[0] || '').trim();
        if (firstLine.startsWith('HTTP/1.1 101')) {
          try { if (typeof rawSock.setNoDelay === 'function') rawSock.setNoDelay(true); } catch (_) {}
          lastCompanionRxAt = Date.now();
          finish({ ok: true, socket: rawSock, extraBytes: extra, channel: channelUsed });
        } else {
          const m = firstLine.match(/HTTP\/1\.\d\s+(\d+)/);
          const status = m ? parseInt(m[1], 10) : 500;
          try { rawSock.destroy(); } catch (_) {}
          finish({ ok: false, status, error: firstLine || 'Bridge rejected' });
        }
      };

      rawSock.on('data', onData);
      rawSock.on('error', onErr);
      rawSock.on('close', onClose);

      const sendUpgrade = () => {
        try {
          if (typeof rawSock.setNoDelay === 'function') rawSock.setNoDelay(true);
          rawSock.write(
            `GET ${urlPath} HTTP/1.1\r\n` +
            `Host: 127.0.0.1\r\n` +
            `X-Talqa-Token: ${companionState.token || ''}\r\n` +
            `Connection: Upgrade\r\n` +
            `Upgrade: talqa-adb\r\n\r\n`
          );
        } catch (e) {
          onErr(e);
        }
      };

      if (rawSock.connecting) {
        rawSock.once('connect', sendUpgrade);
      } else {
        sendUpgrade();
      }
    });
  }

  function shutdown() {
    clearInterval(livenessTimer);
    purgeTunnelPool();
    try { companionAgent.destroy(); } catch (_) {}
    try { usbAgent.destroy(); } catch (_) {}
    try { if (udpSock) udpSock.close(); } catch (_) {}
    try { if (mtpDaemon && !mtpDaemon.killed) mtpDaemon.kill(); } catch (_) {}
    try { if (wpdDaemon && !wpdDaemon.killed) wpdDaemon.kill(); } catch (_) {}
  }

  return {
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
    isWpdUsbReady: () => wpdUsbReady,
    openCompanionStream,
    openCompanionRawBridge,
    getCompanion,
    getLiveTunnelCount,
    getStatusSnapshot,
    probeAll,
    forceReconnect,
    broadcastFindPhone,
    handleTunnelUpgrade,
    handleWsTunnelUpgrade,
    handleHeartbeat,
    handlePair,
    handleUnpair,
    isCompanionAlive: () => companionAlive,
    getCachedSerial: () => cachedSerial,
    getPairCount: () => companionPairCount,
    getMtpCachedDev: () => mtpCachedDev,
    shutdown
  };
}

module.exports = { createConnectionManager };
