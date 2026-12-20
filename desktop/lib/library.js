'use strict';

const fs = require('fs');
const fsp = fs.promises;
const path = require('path');
const os = require('os');
const crypto = require('crypto');

function extensionOf(name) {
  const match = /\.([A-Za-z0-9]{1,8})$/.exec(name || '');
  return match ? match[1].toLowerCase() : '';
}

function sanitizeName(raw) {
  const base = String(raw || '').split('/').pop().split('\\').pop().replace(/[\u0000-\u001f]/g, ' ').trim();
  return (base || '未命名').slice(0, 180);
}

function timestampOfProgress(progress) {
  if (!progress) return 0;
  try {
    const obj = typeof progress === 'string' ? JSON.parse(progress) : progress;
    return Number(obj.updatedAt || obj.ts || 0) || 0;
  } catch {
    return 0;
  }
}

function mergeAnnotations(currentRaw, incomingRaw) {
  if (!incomingRaw) return currentRaw;
  const parse = value => {
    try {
      const array = JSON.parse(value || '[]');
      return Array.isArray(array) ? array : [];
    } catch {
      return [];
    }
  };
  const map = new Map();
  for (const item of parse(currentRaw)) {
    if (item && typeof item.id === 'string' && item.id) map.set(item.id, item);
  }
  let changed = false;
  for (const item of parse(incomingRaw)) {
    if (!item || typeof item.id !== 'string' || !item.id) continue;
    const existing = map.get(item.id);
    if (!existing || Number(item.updatedAt || 0) > Number(existing.updatedAt || 0)) {
      map.set(item.id, item);
      changed = true;
    }
  }
  if (!changed) return currentRaw;
  return JSON.stringify(Array.from(map.values()).sort((a, b) => Number(a.createdAt || 0) - Number(b.createdAt || 0)));
}

function createLibrary(dataDir) {
  const libraryDir = path.join(dataDir, 'library');
  fs.mkdirSync(libraryDir, { recursive: true });
  const dataFile = path.join(dataDir, 'data.json');
  const deviceFile = path.join(dataDir, 'device.json');

  let data = { version: 1, files: [], lastId: null, defaultMode: 'float' };
  let device = { id: null, name: null };

  try {
    if (fs.existsSync(dataFile)) {
      const parsed = JSON.parse(fs.readFileSync(dataFile, 'utf8'));
      if (parsed && Array.isArray(parsed.files)) {
        data.files = parsed.files.filter(item => item && typeof item.id === 'string');
        data.lastId = typeof parsed.lastId === 'string' ? parsed.lastId : null;
        data.defaultMode = parsed.defaultMode === 'fullscreen' ? 'fullscreen' : 'float';
      }
    }
  } catch (err) {
    console.error('读取书库数据失败', err);
  }
  try {
    if (fs.existsSync(deviceFile)) {
      const parsed = JSON.parse(fs.readFileSync(deviceFile, 'utf8'));
      if (parsed && typeof parsed.id === 'string') device.id = parsed.id;
      if (parsed && typeof parsed.name === 'string') device.name = parsed.name;
    }
  } catch (err) {
    console.error('读取设备信息失败', err);
  }
  if (!device.id) device.id = crypto.randomBytes(8).toString('hex');
  if (!device.name) device.name = os.hostname() || '我的电脑';

  let saveTimer = null;
  let deviceSaveTimer = null;

  function writeJsonAtomic(file, value) {
    try {
      const tmp = file + '.tmp';
      fs.writeFileSync(tmp, JSON.stringify(value, null, 2), 'utf8');
      fs.renameSync(tmp, file);
    } catch (err) {
      console.error('保存失败', file, err);
    }
  }

  function saveNow() {
    if (saveTimer) {
      clearTimeout(saveTimer);
      saveTimer = null;
    }
    writeJsonAtomic(dataFile, data);
  }

  function saveSoon() {
    if (saveTimer) return;
    saveTimer = setTimeout(() => {
      saveTimer = null;
      writeJsonAtomic(dataFile, data);
    }, 300);
  }

  function saveDeviceNow() {
    if (deviceSaveTimer) {
      clearTimeout(deviceSaveTimer);
      deviceSaveTimer = null;
    }
    writeJsonAtomic(deviceFile, device);
  }

  function saveDeviceSoon() {
    if (deviceSaveTimer) return;
    deviceSaveTimer = setTimeout(() => {
      deviceSaveTimer = null;
      writeJsonAtomic(deviceFile, device);
    }, 300);
  }

  function getFile(id) {
    return data.files.find(item => item.id === id) || null;
  }

  function listFiles() {
    return data.files.slice().sort((a, b) => {
      const ta = (a.lastOpenedAt || 0) || a.addedAt || 0;
      const tb = (b.lastOpenedAt || 0) || b.addedAt || 0;
      return tb - ta;
    });
  }

  function getState() {
    return {
      files: listFiles(),
      lastId: data.lastId,
      defaultMode: data.defaultMode,
      deviceName: device.name,
      deviceId: device.id,
      libraryDir,
    };
  }

  function storedPath(file) {
    return path.join(libraryDir, file.storedName || (file.ext ? `${file.id}.${file.ext}` : file.id));
  }

  async function hashFile(filePath) {
    return new Promise((resolve, reject) => {
      const hash = crypto.createHash('sha256');
      const stream = fs.createReadStream(filePath);
      stream.on('error', reject);
      stream.on('data', chunk => hash.update(chunk));
      stream.on('end', () => resolve(hash.digest('hex')));
    });
  }

  async function importPath(sourcePath, preferredName) {
    const stat = await fsp.stat(sourcePath);
    if (!stat.isFile()) throw new Error('不是文件');
    const name = sanitizeName(preferredName || path.basename(sourcePath));
    let ext = extensionOf(name);
    const id = crypto.randomUUID();
    const temp = path.join(libraryDir, 'tmp_' + id);
    const hash = crypto.createHash('sha256');
    let size = 0;

    const reader = fs.createReadStream(sourcePath);
    const writer = fs.createWriteStream(temp);
    await new Promise((resolve, reject) => {
      reader.on('error', reject);
      writer.on('error', reject);
      writer.on('finish', resolve);
      reader.on('data', chunk => {
        hash.update(chunk);
        size += chunk.length;
      });
      reader.pipe(writer);
    });

    const sha256 = hash.digest('hex');
    const existing = data.files.find(item => item.sha256 === sha256);
    if (existing) {
      await fsp.unlink(temp).catch(() => {});
      return { file: existing, duplicate: true };
    }

    const storedName = ext ? `${id}.${ext}` : id;
    const target = path.join(libraryDir, storedName);
    await fsp.rename(temp, target);
    const now = Date.now();
    const file = {
      id,
      name,
      ext,
      size,
      addedAt: now,
      lastOpenedAt: 0,
      progress: null,
      notes: null,
      annotations: null,
      sha256,
      storedName,
    };
    data.files.push(file);
    saveSoon();
    return { file, duplicate: false };
  }

  async function importMany(paths) {
    const results = [];
    for (const filePath of paths) {
      try {
        results.push(await importPath(filePath));
      } catch (err) {
        console.error('导入失败', filePath, err);
      }
    }
    if (results.length) saveSoon();
    return results;
  }

  async function importTemp(tempPath, name, ext) {
    const cleanName = sanitizeName(name);
    let finalName = cleanName;
    const targetExt = (ext || '').toLowerCase();
    if (targetExt && !/\.[A-Za-z0-9]{1,8}$/.test(cleanName)) finalName = `${cleanName}.${targetExt}`;
    return importPath(tempPath, finalName);
  }

  function markOpened(id) {
    const file = getFile(id);
    if (!file) return;
    const now = Date.now();
    file.lastOpenedAt = now;
    data.lastId = id;
    saveSoon();
  }

  function updateProgress(id, progressJson) {
    const file = getFile(id);
    if (!file) return;
    try {
      const obj = JSON.parse(progressJson);
      obj.updatedAt = Date.now();
      file.progress = JSON.stringify(obj);
      saveSoon();
    } catch (err) {
      console.warn('进度格式错误', err);
    }
  }

  function updateNotes(id, notes) {
    const file = getFile(id);
    if (!file) return;
    file.notes = String(notes == null ? '' : notes);
    saveSoon();
  }

  function updateAnnotations(id, annotations) {
    const file = getFile(id);
    if (!file) return;
    file.annotations = String(annotations == null ? '' : annotations);
    saveSoon();
  }

  function mergeReceived(id, incomingProgress, incomingNotes, incomingAnnotations) {
    const file = getFile(id);
    if (!file) return null;
    if (incomingProgress) {
      const curTs = timestampOfProgress(file.progress);
      const newTs = timestampOfProgress(incomingProgress);
      if (!file.progress || newTs >= curTs) {
        file.progress = typeof incomingProgress === 'string' ? incomingProgress : JSON.stringify(incomingProgress);
      }
    }
    if (incomingNotes && String(incomingNotes).trim() && !(file.notes || '').trim()) {
      file.notes = String(incomingNotes);
    }
    if (incomingAnnotations) {
      const merged = mergeAnnotations(file.annotations, incomingAnnotations);
      if (merged != null) file.annotations = merged;
    }
    saveSoon();
    return file;
  }

  function deleteFile(id) {
    const index = data.files.findIndex(item => item.id === id);
    if (index < 0) return;
    const file = data.files[index];
    data.files.splice(index, 1);
    if (data.lastId === id) data.lastId = null;
    try {
      fs.unlinkSync(storedPath(file));
    } catch (err) {
      // 文件可能已被删除
    }
    saveNow();
  }

  function setDefaultMode(mode) {
    data.defaultMode = mode === 'fullscreen' ? 'fullscreen' : 'float';
    saveNow();
  }

  function setDeviceName(name) {
    const trimmed = String(name || '').trim();
    device.name = trimmed || os.hostname() || '我的电脑';
    saveDeviceSoon();
  }

  function getDevice() {
    return { id: device.id, name: device.name, platform: 'windows' };
  }

  function flush() {
    saveNow();
    saveDeviceNow();
  }

  return {
    libraryDir,
    dataDir,
    dataFile,
    deviceFile,
    getState,
    getFile,
    listFiles,
    storedPath,
    hashFile,
    importPath,
    importMany,
    importTemp,
    markOpened,
    updateProgress,
    updateNotes,
    updateAnnotations,
    mergeReceived,
    deleteFile,
    setDefaultMode,
    setDeviceName,
    getDevice,
    flush,
    saveNow,
    saveSoon,
  };
}

module.exports = { createLibrary, timestampOfProgress };
