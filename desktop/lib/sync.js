'use strict';

const fs = require('fs');
const fsp = fs.promises;
const path = require('path');
const os = require('os');
const dgram = require('dgram');
const http = require('http');
const crypto = require('crypto');
const { timestampOfProgress } = require('./library');

const DEFAULT_HTTP_PORT = 42800;
const DEFAULT_UDP_PORT = 42801;
const PEER_STALE_MS = 8000;
const PAIR_TIMEOUT_MS = 60000;

function stripV4(addr) {
  if (!addr) return '';
  return String(addr).replace(/^::ffff:/, '');
}

function ipv4ToInt(ip) {
  return ip.split('.').reduce((acc, part) => ((acc << 8) | (parseInt(part, 10) & 255)) >>> 0, 0);
}

function intToIpv4(value) {
  return [24, 16, 8, 0].map(shift => (value >>> shift) & 255).join('.');
}

function broadcastAddress(ip, netmask) {
  try {
    const ipInt = ipv4ToInt(ip);
    const maskInt = ipv4ToInt(netmask);
    return intToIpv4(((ipInt & maskInt) | (~maskInt >>> 0)) >>> 0);
  } catch {
    return null;
  }
}

function localIpv4() {
  const interfaces = os.networkInterfaces();
  let fallback = null;
  for (const name of Object.keys(interfaces)) {
    for (const info of interfaces[name] || []) {
      const family = info.family === 4 || info.family === 'IPv4';
      if (!family || info.internal) continue;
      if (info.address && info.address.startsWith('169.254.')) continue;
      if (info.address && info.address.startsWith('192.168.')) return info.address;
      if (!fallback) fallback = info.address;
    }
  }
  return fallback;
}

function localBroadcasts() {
  const targets = new Set(['255.255.255.255']);
  const interfaces = os.networkInterfaces();
  for (const name of Object.keys(interfaces)) {
    for (const info of interfaces[name] || []) {
      const family = info.family === 4 || info.family === 'IPv4';
      if (!family || info.internal) continue;
      if (!info.address || !info.netmask) continue;
      const broadcast = broadcastAddress(info.address, info.netmask);
      if (broadcast) targets.add(broadcast);
    }
  }
  return Array.from(targets);
}

function randomToken() {
  return crypto.randomBytes(16).toString('hex');
}

function createSync(options) {
  const {
    library,
    onPairRequest,
    onNotify,
    onState,
    onLibraryChanged,
    httpPort = DEFAULT_HTTP_PORT,
    udpPort = DEFAULT_UDP_PORT,
  } = options;

  const peersFile = path.join(library.dataDir, 'peers.json');
  const uploads = new Map();
  const discovered = new Map();
  let paired = {};
  let server = null;
  let udpSocket = null;
  let actualHttpPort = httpPort;
  let timers = [];
  let started = false;
  let pairingState = null;
  let transferState = null;
  let stateTimer = null;

  try {
    if (fs.existsSync(peersFile)) {
      const parsed = JSON.parse(fs.readFileSync(peersFile, 'utf8'));
      if (parsed && typeof parsed === 'object') paired = parsed;
    }
  } catch (err) {
    console.error('读取配对记录失败', err);
  }

  function savePaired() {
    try {
      fs.writeFileSync(peersFile + '.tmp', JSON.stringify(paired, null, 2), 'utf8');
      fs.renameSync(peersFile + '.tmp', peersFile);
    } catch (err) {
      console.error('保存配对记录失败', err);
    }
  }

  function deviceInfo() {
    return library.getDevice();
  }

  function peersSnapshot() {
    const result = new Map();
    for (const [id, info] of discovered.entries()) {
      result.set(id, {
        id,
        name: info.name,
        platform: info.platform,
        host: info.host,
        port: info.port,
        paired: !!paired[id],
        online: true,
      });
    }
    for (const [id, info] of Object.entries(paired)) {
      if (result.has(id)) continue;
      result.set(id, {
        id,
        name: info.name || '设备',
        platform: info.platform || '',
        host: info.host || '',
        port: info.port || DEFAULT_HTTP_PORT,
        paired: true,
        online: false,
      });
    }
    return Array.from(result.values()).sort((a, b) => {
      if (a.online !== b.online) return a.online ? -1 : 1;
      if (a.paired !== b.paired) return a.paired ? -1 : 1;
      return String(a.name).localeCompare(String(b.name), 'zh-CN');
    });
  }

  function syncState() {
    return {
      peers: peersSnapshot(),
      pairing: pairingState,
      transfer: transferState,
      address: `${localIpv4() || ''}:${actualHttpPort}`,
      httpPort: actualHttpPort,
    };
  }

  function emitState() {
    if (!onState) return;
    if (stateTimer) return;
    stateTimer = setTimeout(() => {
      stateTimer = null;
      try { onState(syncState()); } catch (err) { console.error('onState error', err); }
    }, 60);
  }

  function setPairing(value) {
    pairingState = value;
    emitState();
  }

  function setTransfer(value) {
    transferState = value;
    emitState();
  }

  function pruneDiscovered() {
    const now = Date.now();
    let changed = false;
    for (const [id, info] of discovered.entries()) {
      if (now - info.lastSeen > PEER_STALE_MS) {
        discovered.delete(id);
        changed = true;
      }
    }
    if (changed) emitState();
  }

  function onAnnouncement(msg, rinfo) {
    try {
      if (!msg || msg.app !== 'floatread') return;
      const id = String(msg.id || '');
      if (!id || id === deviceInfo().id) return;
      const host = stripV4(rinfo.address);
      const name = String(msg.name || '未知设备');
      const platform = String(msg.platform || '');
      const port = Number.isFinite(msg.port) ? Number(msg.port) : DEFAULT_HTTP_PORT;
      const prev = discovered.get(id);
      const changed = !prev || prev.name !== name || prev.platform !== platform || prev.host !== host || prev.port !== port;
      discovered.set(id, { id, name, platform, host, port, lastSeen: Date.now() });
      if (changed) emitState();
    } catch (err) {
      console.error('发现消息解析失败', err);
    }
  }

  function sendAnnouncement() {
    if (!udpSocket) return;
    const info = deviceInfo();
    const payload = Buffer.from(JSON.stringify({
      app: 'floatread',
      v: 1,
      id: info.id,
      name: info.name,
      platform: 'windows',
      port: actualHttpPort,
    }), 'utf8');
    for (const address of localBroadcasts()) {
      try {
        udpSocket.send(payload, 0, payload.length, udpPort, address, () => {});
      } catch (err) {
        // 某些网络接口可能不允许广播
      }
    }
  }

  function startUdp() {
    try {
      const socket = dgram.createSocket({ type: 'udp4', reuseAddr: true });
      socket.on('error', err => {
        console.error('UDP 发现错误', err);
      });
      socket.on('message', (msg, rinfo) => {
        try {
          onAnnouncement(JSON.parse(msg.toString('utf8')), rinfo);
        } catch (err) {
          // 忽略非本协议广播
        }
      });
      socket.bind(udpPort, '0.0.0.0', () => {
        try { socket.setBroadcast(true); } catch (err) {}
        sendAnnouncement();
      });
      udpSocket = socket;
      const announceTimer = setInterval(sendAnnouncement, 1500);
      const pruneTimer = setInterval(pruneDiscovered, 2000);
      timers.push(announceTimer, pruneTimer);
    } catch (err) {
      console.error('无法启动局域网发现', err);
    }
  }

  /* -------------------- HTTP 服务端 -------------------- */

  function header(req, name) {
    const value = req.headers[name.toLowerCase()];
    if (Array.isArray(value)) return value[0];
    return value;
  }

  function sendJson(res, status, obj) {
    const body = Buffer.from(JSON.stringify(obj), 'utf8');
    res.writeHead(status, {
      'Content-Type': 'application/json; charset=utf-8',
      'Content-Length': body.length,
    });
    res.end(body);
  }

  function sendError(res, status, message, close) {
    if (close) res.setHeader('Connection', 'close');
    const body = Buffer.from(JSON.stringify({ ok: false, error: message }), 'utf8');
    res.writeHead(status, {
      'Content-Type': 'application/json; charset=utf-8',
      'Content-Length': body.length,
      ...(close ? { Connection: 'close' } : {}),
    });
    res.end(body);
  }

  function readJson(req, limit = 2 * 1024 * 1024) {
    return new Promise((resolve, reject) => {
      let total = 0;
      const chunks = [];
      req.on('data', chunk => {
        total += chunk.length;
        if (total > limit) {
          reject(new Error('请求内容过大'));
          req.destroy();
          return;
        }
        chunks.push(chunk);
      });
      req.on('end', () => {
        try {
          const text = Buffer.concat(chunks).toString('utf8');
          resolve(text ? JSON.parse(text) : null);
        } catch (err) {
          reject(new Error('请求内容不是合法 JSON'));
        }
      });
      req.on('error', reject);
    });
  }

  function authorized(req) {
    const from = header(req, 'x-floatread-from');
    const token = header(req, 'x-floatread-token');
    if (!from || !token) return null;
    if (!paired[from] || paired[from].token !== token) return null;
    return from;
  }

  function peerName(id) {
    return (paired[id] && paired[id].name) || (discovered.get(id) && discovered.get(id).name) || '附近设备';
  }

  function handleInfo(req, res) {
    const info = deviceInfo();
    sendJson(res, 200, {
      app: 'floatread',
      version: 1,
      id: info.id,
      name: info.name,
      platform: 'windows',
      port: actualHttpPort,
    });
  }

  async function handlePair(req, res) {
    if (req.method !== 'POST') {
      sendError(res, 405, '仅支持 POST', true);
      return;
    }
    let body;
    try {
      body = await readJson(req, 64 * 1024);
    } catch (err) {
      sendError(res, 400, err.message);
      return;
    }
    if (!body || !body.id) {
      sendError(res, 400, '请求内容无效');
      return;
    }
    const info = deviceInfo();
    const requesterId = String(body.id);
    if (requesterId === info.id) {
      sendJson(res, 200, { accepted: false, error: '无效设备' });
      return;
    }
    const requesterName = String(body.name || '未知设备');
    const requesterPlatform = String(body.platform || '');
    const host = stripV4(req.socket.remoteAddress) || String(body.host || '');
    const port = Number.isFinite(body.port) ? Number(body.port) : DEFAULT_HTTP_PORT;
    let accepted = false;
    try {
      accepted = await onPairRequest({
        id: requesterId,
        name: requesterName,
        platform: requesterPlatform,
        host,
        port,
      });
    } catch (err) {
      accepted = false;
    }
    if (!accepted) {
      sendJson(res, 200, { accepted: false, error: '已拒绝或超时' });
      return;
    }
    const token = randomToken();
    paired[requesterId] = {
      token,
      id: requesterId,
      name: requesterName,
      platform: requesterPlatform,
      host,
      port,
    };
    savePaired();
    emitState();
    sendJson(res, 200, {
      accepted: true,
      token,
      id: info.id,
      name: info.name,
      platform: 'windows',
      port: actualHttpPort,
    });
  }

  async function handlePrepare(req, res) {
    if (req.method !== 'POST') {
      sendError(res, 405, '仅支持 POST', true);
      return;
    }
    const from = authorized(req);
    if (!from) {
      sendError(res, 403, '未配对或令牌无效', true);
      return;
    }
    let body;
    try {
      body = await readJson(req);
    } catch (err) {
      sendError(res, 400, err.message);
      return;
    }
    if (!body || !body.name) {
      sendError(res, 400, '缺少文件名');
      return;
    }
    const uploadId = crypto.randomUUID();
    uploads.set(uploadId, {
      fromId: from,
      name: String(body.name).slice(0, 200),
      ext: String(body.ext || '').toLowerCase(),
      size: Number(body.size) || 0,
      sha256: body.sha256 ? String(body.sha256) : null,
      progress: body.progress != null ? String(body.progress) : null,
      notes: body.notes != null ? String(body.notes) : null,
      annotations: body.annotations != null ? String(body.annotations) : null,
    });
    sendJson(res, 200, { ok: true, uploadId });
  }

  async function handleUpload(req, res, url) {
    if (req.method !== 'POST') {
      sendError(res, 405, '仅支持 POST', true);
      return;
    }
    const from = authorized(req);
    if (!from) {
      sendError(res, 403, '未配对或令牌无效', true);
      return;
    }
    const uploadId = url.searchParams.get('uploadId');
    const pending = uploadId ? uploads.get(uploadId) : null;
    if (!pending || pending.fromId !== from) {
      sendError(res, 404, '上传任务不存在', true);
      return;
    }
    const contentLength = Number(header(req, 'content-length'));
    if (!Number.isFinite(contentLength) || contentLength < 0) {
      sendError(res, 400, '缺少文件大小', true);
      return;
    }
    const temp = path.join(os.tmpdir(), `floatread_in_${uploadId}.part`);
    const hash = crypto.createHash('sha256');
    const peer = peerName(from);
    setTransferStatus(peer, pending.name, 'receive', 0, false);
    let handle = null;
    let received = 0;
    let lastUpdate = 0;
    try {
      handle = await fsp.open(temp, 'w');
      for await (const chunk of req) {
        await handle.write(chunk);
        hash.update(chunk);
        received += chunk.length;
        if (contentLength > 0 && (received - lastUpdate > 512 * 1024 || received === contentLength)) {
          lastUpdate = received;
          setTransferStatus(peer, pending.name, 'receive', Math.min(1, received / contentLength), false);
        }
      }
      await handle.close();
      handle = null;
      if (received !== contentLength) throw new Error('文件接收不完整');
      const sha = hash.digest('hex');
      if (pending.sha256 && pending.sha256.toLowerCase() !== sha) throw new Error('文件校验失败');
      const imported = await library.importTemp(temp, pending.name, pending.ext);
      library.mergeReceived(imported.file.id, pending.progress, pending.notes, pending.annotations);
      library.saveSoon();
      if (onLibraryChanged) onLibraryChanged();
      setTransferStatus(peer, pending.name, 'receive', 1, true);
      sendJson(res, 200, { ok: true, id: imported.file.id, name: imported.file.name });
      if (onNotify) onNotify('浮读 · 收到文件', pending.name);
    } catch (err) {
      console.error('接收文件失败', err);
      if (handle) {
        try { await handle.close(); } catch (e) {}
      }
      setTransferStatus(peer, pending.name, 'receive', 0, true, err.message || '接收失败');
      sendError(res, 500, err.message || '接收失败', true);
    } finally {
      uploads.delete(uploadId);
      fsp.unlink(temp).catch(() => {});
    }
  }

  function setTransferStatus(peerNameValue, fileName, direction, fraction, done, error) {
    setTransfer({
      peerName: peerNameValue,
      fileName,
      direction,
      fraction: Math.max(0, Math.min(1, Number(fraction) || 0)),
      done: !!done,
      error: error || null,
    });
  }

  async function handleRequest(req, res) {
    let url;
    try {
      url = new URL(req.url, 'http://127.0.0.1');
    } catch (err) {
      sendError(res, 400, '请求地址无效', true);
      return;
    }
    try {
      if (url.pathname === '/api/info' && req.method === 'GET') return handleInfo(req, res);
      if (url.pathname === '/api/pair') return await handlePair(req, res);
      if (url.pathname === '/api/prepare') return await handlePrepare(req, res);
      if (url.pathname === '/api/upload') return await handleUpload(req, res, url);
      sendError(res, 404, '未知接口', true);
    } catch (err) {
      console.error('HTTP 处理失败', err);
      if (!res.headersSent) sendError(res, 500, err.message || '服务器错误', true);
      else {
        try { res.destroy(); } catch (e) {}
      }
    }
  }

  function startHttp() {
    return new Promise((resolve, reject) => {
      function listen(port, fallback) {
        const srv = http.createServer(handleRequest);
        srv.on('error', err => {
          if (err && err.code === 'EADDRINUSE' && !fallback) {
            listen(0, true);
            return;
          }
          reject(err);
        });
        srv.listen(port, '0.0.0.0', () => {
          server = srv;
          actualHttpPort = srv.address().port;
          resolve();
        });
      }
      listen(httpPort, false);
    });
  }

  /* -------------------- 配对与发送 -------------------- */

  function postJson(urlString, payload, token, timeoutMs) {
    return new Promise((resolve, reject) => {
      const body = Buffer.from(JSON.stringify(payload), 'utf8');
      const url = new URL(urlString);
      const headers = {
        'Content-Type': 'application/json; charset=utf-8',
        'Content-Length': body.length,
      };
      if (token) {
        headers['X-FloatRead-Token'] = token;
        headers['X-FloatRead-From'] = deviceInfo().id;
      }
      const req = http.request({
        hostname: url.hostname,
        port: url.port,
        path: url.pathname + url.search,
        method: 'POST',
        headers,
        timeout: timeoutMs,
      }, res => {
        const chunks = [];
        res.on('data', c => chunks.push(c));
        res.on('end', () => {
          const text = Buffer.concat(chunks).toString('utf8');
          if (res.statusCode < 200 || res.statusCode >= 300) {
            reject(new Error(parseError(text, `HTTP ${res.statusCode}`)));
            return;
          }
          try {
            resolve(text ? JSON.parse(text) : {});
          } catch (err) {
            reject(new Error('对方返回了无法解析的内容'));
          }
        });
      });
      req.on('timeout', () => {
        req.destroy(new Error('连接超时'));
      });
      req.on('error', reject);
      req.end(body);
    });
  }

  function parseError(text, fallback) {
    if (!text) return fallback;
    try {
      const obj = JSON.parse(text);
      return obj.error || fallback;
    } catch (err) {
      return String(text).slice(0, 120) || fallback;
    }
  }

  async function requestPair(hostInput, portInput, targetName) {
    if (pairingState) throw new Error('正在配对中，请稍候');
    const ctx = library.getDevice();
    const info = deviceInfo();
    let host = String(hostInput || '').trim().replace(/^https?:\/\//, '').replace(/\/.*$/, '');
    let port = Number(portInput) || DEFAULT_HTTP_PORT;
    if (!portInput && host.split(':').length === 2) {
      const parts = host.split(':');
      const parsedPort = parseInt(parts[1], 10);
      if (parsedPort > 0 && parsedPort < 65536) {
        host = parts[0];
        port = parsedPort;
      }
    }
    if (!host) throw new Error('请输入对方地址');
    setPairing({ targetName: targetName || host, host });
    try {
      const response = await postJson(`http://${host}:${port}/api/pair`, {
        id: info.id,
        name: info.name,
        platform: 'windows',
        host: localIpv4() || '',
        port: actualHttpPort,
      }, null, PAIR_TIMEOUT_MS + 10000);
      if (!response.accepted) throw new Error(response.error || '对方未确认');
      if (!response.token || !response.id) throw new Error('对方返回的信息不完整');
      paired[response.id] = {
        token: response.token,
        id: response.id,
        name: response.name || host,
        platform: response.platform || '',
        host,
        port: Number(response.port) || port,
      };
      savePaired();
      emitState();
      return response;
    } finally {
      setPairing(null);
    }
  }

  function requestUpload(target, file, progress) {
    return new Promise((resolve, reject) => {
      const url = new URL(`http://${target.host}:${target.port}/api/upload?uploadId=${encodeURIComponent(progress.uploadId)}`);
      const stat = fs.statSync(file);
      const req = http.request({
        hostname: url.hostname,
        port: url.port,
        path: url.pathname + url.search,
        method: 'POST',
        timeout: 30 * 60 * 1000,
        headers: {
          'Content-Type': 'application/octet-stream',
          'Content-Length': stat.size,
          'X-FloatRead-Token': target.token,
          'X-FloatRead-From': deviceInfo().id,
        },
      }, res => {
        const chunks = [];
        res.on('data', c => chunks.push(c));
        res.on('end', () => {
          const text = Buffer.concat(chunks).toString('utf8');
          if (res.statusCode < 200 || res.statusCode >= 300) {
            reject(new Error(parseError(text, `HTTP ${res.statusCode}`)));
            return;
          }
          resolve(text ? JSON.parse(text) : {});
        });
      });
      req.on('timeout', () => req.destroy(new Error('上传超时')));
      req.on('error', reject);
      const stream = fs.createReadStream(file);
      let sent = 0;
      let lastUpdate = 0;
      stream.on('data', chunk => {
        sent += chunk.length;
        if (stat.size > 0 && (sent - lastUpdate > 512 * 1024 || sent === stat.size)) {
          lastUpdate = sent;
          if (progress.onProgress) progress.onProgress(Math.min(1, sent / stat.size));
        }
      });
      stream.on('error', err => req.destroy(err));
      stream.pipe(req);
    });
  }

  async function sendFiles(peerId, fileIds) {
    const target = paired[peerId];
    if (!target) throw new Error('请先配对这台设备');
    const discoveredInfo = discovered.get(peerId);
    const host = (discoveredInfo && discoveredInfo.host) || target.host;
    const port = (discoveredInfo && discoveredInfo.port) || target.port;
    if (!host) throw new Error('找不到设备地址，请等待对方出现在附近设备中');
    const info = deviceInfo();
    for (const id of fileIds || []) {
      const file = library.getFile(id);
      if (!file) continue;
      const stored = library.storedPath(file);
      if (!fs.existsSync(stored)) {
        setTransferStatus(discoveredInfo ? discoveredInfo.name : target.name, file.name, 'send', 0, true, '文件不存在');
        continue;
      }
      const name = discoveredInfo ? discoveredInfo.name : target.name;
      setTransferStatus(name, file.name, 'send', 0, false);
      try {
        const prepared = await postJson(`http://${host}:${port}/api/prepare`, {
          from: info.id,
          name: file.name,
          ext: file.ext,
          size: file.size,
          sha256: file.sha256 || undefined,
          progress: file.progress || undefined,
          notes: file.notes || undefined,
          annotations: file.annotations || undefined,
        }, target.token, 20000);
        const uploadId = prepared.uploadId;
        if (!uploadId) throw new Error('对方没有返回上传编号');
        await requestUpload({ host, port, token: target.token }, stored, {
          uploadId,
          onProgress: fraction => setTransferStatus(name, file.name, 'send', fraction, false),
        });
        setTransferStatus(name, file.name, 'send', 1, true);
        if (onNotify) onNotify('浮读 · 文件已发送', `${file.name} → ${name}`);
      } catch (err) {
        setTransferStatus(name, file.name, 'send', 0, true, err.message || '发送失败');
        if (onNotify) onNotify('浮读 · 发送失败', err.message || '发送失败');
      }
    }
  }

  function clearTransfer() {
    setTransfer(null);
  }

  function clearPairing() {
    if (pairingState) setPairing(null);
  }

  async function start() {
    if (started) return;
    started = true;
    await startHttp();
    startUdp();
  }

  async function stop() {
    for (const timer of timers) clearInterval(timer);
    timers = [];
    if (udpSocket) {
      try { udpSocket.close(); } catch (err) {}
      udpSocket = null;
    }
    if (server) {
      await new Promise(resolve => {
        try { if (typeof server.closeAllConnections === 'function') server.closeAllConnections(); } catch (err) {}
        server.close(() => resolve());
      });
      server = null;
    }
    started = false;
  }

  return {
    start,
    stop,
    syncState,
    requestPair,
    sendFiles,
    clearTransfer,
    clearPairing,
    getPaired: () => paired,
    getPeers: peersSnapshot,
    getLocalAddress: () => `${localIpv4() || ''}:${actualHttpPort}`,
    getHttpPort: () => actualHttpPort,
  };
}

module.exports = { createSync };
