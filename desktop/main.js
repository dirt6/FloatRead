'use strict';

const { app, BrowserWindow, ipcMain, dialog, Menu, nativeTheme, Notification, shell, screen } = require('electron');
const path = require('path');
const fs = require('fs');
const { createLibrary } = require('./lib/library');
const { createReaderServer } = require('./lib/reader-server');
const { createSync } = require('./lib/sync');

app.setName('FloatRead');
try {
  app.setPath('userData', path.join(app.getPath('appData'), 'FloatRead'));
} catch (err) {}
try {
  app.setAppUserModelId('com.floatread.desktop');
} catch (err) {}

const gotLock = app.requestSingleInstanceLock();
if (!gotLock) {
  app.quit();
} else {
  const iconPath = path.join(__dirname, 'icon.ico');
  let mainWindow = null;
  let library = null;
  let readerServer = null;
  let readerPort = 0;
  let syncManager = null;
  let pendingPair = null;
  let pairTimer = null;
  let stateTimer = null;
  let appInitializing = false;
  let windowConfig = {};
  const readerWindows = new Map();
  const READER_PIN_LEVEL = process.platform === 'win32' ? 'screen-saver' : 'floating';
  const windowsConfigPath = () => path.join(app.getPath('userData'), 'windows.json');

  function readWindowConfig() {
    try {
      if (fs.existsSync(windowsConfigPath())) {
        windowConfig = JSON.parse(fs.readFileSync(windowsConfigPath(), 'utf8')) || {};
      }
    } catch (err) {
      windowConfig = {};
    }
  }

  function boundsVisible(bounds) {
    try {
      return screen.getAllDisplays().some(display => {
        const area = display.bounds;
        return bounds.x < area.x + area.width && bounds.x + bounds.width > area.x &&
          bounds.y < area.y + area.height && bounds.y + bounds.height > area.y;
      });
    } catch (err) {
      return true;
    }
  }

  function boundsForKey(key, defaults) {
    const saved = windowConfig[key];
    if (saved && Number.isFinite(saved.width) && Number.isFinite(saved.height) && boundsVisible(saved)) {
      const result = { width: saved.width, height: saved.height };
      if (Number.isFinite(saved.x) && Number.isFinite(saved.y)) {
        result.x = saved.x;
        result.y = saved.y;
      }
      return result;
    }
    return { width: defaults.width, height: defaults.height };
  }

  function saveBounds(key, win) {
    try {
      const bounds = win.getNormalBounds();
      windowConfig[key] = bounds;
      fs.writeFileSync(windowsConfigPath(), JSON.stringify(windowConfig, null, 2), 'utf8');
    } catch (err) {}
  }

  function background() {
    return nativeTheme.shouldUseDarkColors ? '#1b1814' : '#f5f0e5';
  }

  function buildState() {
    return {
      ...(library ? library.getState() : { files: [], lastId: null, defaultMode: 'float', deviceName: '', deviceId: '' }),
      sync: syncManager ? syncManager.syncState() : { peers: [], pairing: null, transfer: null, address: '', httpPort: 0 },
      platform: 'windows',
      version: app.getVersion(),
      dataDir: library ? library.dataDir : '',
    };
  }

  function sendState() {
    if (!mainWindow || mainWindow.isDestroyed()) return;
    try {
      mainWindow.webContents.send('app:state', buildState());
    } catch (err) {}
  }

  function scheduleState(delay = 450) {
    if (stateTimer) return;
    stateTimer = setTimeout(() => {
      stateTimer = null;
      sendState();
    }, delay);
  }

  function sendToast(message) {
    if (!mainWindow || mainWindow.isDestroyed()) return;
    try {
      mainWindow.webContents.send('app:toast', message);
    } catch (err) {}
  }

  function showMainWindow() {
    if (!mainWindow || mainWindow.isDestroyed()) {
      if (library) createMainWindow();
    }
    if (mainWindow && !mainWindow.isDestroyed()) {
      if (mainWindow.isMinimized()) mainWindow.restore();
      mainWindow.show();
      mainWindow.focus();
    }
  }

  function notify(title, body) {
    sendToast(`${title}：${body}`);
    try {
      if (Notification.isSupported()) {
        const notification = new Notification({ title, body });
        notification.on('click', () => showMainWindow());
        notification.show();
      }
    } catch (err) {}
  }

  function finishPair(accept) {
    const pending = pendingPair;
    pendingPair = null;
    if (pairTimer) {
      clearTimeout(pairTimer);
      pairTimer = null;
    }
    if (mainWindow && !mainWindow.isDestroyed()) {
      try { mainWindow.webContents.send('sync:pair-request', null); } catch (err) {}
    }
    if (pending) pending.resolve(!!accept);
  }

  function handlePairRequest(request) {
    return new Promise(resolve => {
      if (!mainWindow || mainWindow.isDestroyed() || pendingPair) {
        resolve(false);
        return;
      }
      pendingPair = { request, resolve };
      if (mainWindow.isMinimized()) mainWindow.restore();
      mainWindow.show();
      mainWindow.focus();
      sendState();
      try {
        mainWindow.webContents.send('sync:pair-request', request);
      } catch (err) {
        finishPair(false);
        return;
      }
      if (pairTimer) clearTimeout(pairTimer);
      pairTimer = setTimeout(() => {
        if (pendingPair && pendingPair.request === request) finishPair(false);
      }, 60000);
    });
  }

  function readerFileUrl(file) {
    const name = file.storedName || (file.ext ? `${file.id}.${file.ext}` : file.id);
    return `http://127.0.0.1:${readerPort}/files/${encodeURIComponent(name)}`;
  }

  function buildReaderUrl(file, mode) {
    const isFloat = mode === 'float';
    const isPdf = String(file.ext || '').toLowerCase() === 'pdf';
    const theme = nativeTheme.shouldUseDarkColors ? 'dark' : 'light';
    const query = [
      'file=' + encodeURIComponent(readerFileUrl(file)),
      'ext=' + encodeURIComponent(file.ext || ''),
      'theme=' + theme,
      'compact=' + (isFloat ? '1' : '0'),
    ].join('&');
    let hash = '';
    if (file.progress) {
      try {
        const p = JSON.parse(file.progress);
        if (isPdf) {
          if (Number(p.page) > 1) hash = '#page=' + Number(p.page);
        } else {
          const ratio = Number(p.ratio) || 0;
          const sheet = Number(p.sheet) || 0;
          if (ratio > 0 || sheet > 0) hash = '#p=' + ratio + '&sheet=' + sheet;
        }
      } catch (err) {}
    }
    return `http://127.0.0.1:${readerPort}/reader/${isPdf ? 'pdf.html' : 'viewer.html'}?${query}${hash}`;
  }

  function openReader(fileId, mode) {
    const file = library.getFile(fileId);
    if (!file) return;
    const wantFloat = mode !== 'fullscreen';
    library.markOpened(fileId);
    sendState();

    const existing = readerWindows.get(fileId);
    if (existing && !existing.isDestroyed()) {
      setReaderPin(existing, wantFloat);
      if (wantFloat) {
        if (existing.isMaximized()) existing.unmaximize();
      } else if (!existing.isMaximized()) {
        existing.maximize();
      }
      if (existing.isMinimized()) existing.restore();
      existing.show();
      existing.focus();
      if (wantFloat) scheduleReassertReaderPins();
      return;
    }

    const key = wantFloat ? 'reader-float' : 'reader-fullscreen';
    const defaults = wantFloat ? { width: 510, height: 780 } : { width: 1180, height: 840 };
    const bounds = boundsForKey(key, defaults);
    const win = new BrowserWindow({
      width: bounds.width,
      height: bounds.height,
      ...(bounds.x != null ? { x: bounds.x, y: bounds.y } : {}),
      minWidth: wantFloat ? 320 : 700,
      minHeight: wantFloat ? 360 : 480,
      title: file.name,
      icon: fs.existsSync(iconPath) ? iconPath : undefined,
      show: false,
      autoHideMenuBar: true,
      alwaysOnTop: wantFloat,
      backgroundColor: background(),
      webPreferences: {
        preload: path.join(__dirname, 'preload-reader.js'),
        contextIsolation: true,
        nodeIntegration: false,
        sandbox: false,
        spellcheck: false,
        additionalArguments: [
          '--floatread-file-id-b64=' + Buffer.from(fileId, 'utf8').toString('base64'),
        ],
      },
    });
    if (wantFloat) {
      try { win.setAlwaysOnTop(true, READER_PIN_LEVEL); } catch (err) {}
    }
    win.on('page-title-updated', event => {
      event.preventDefault();
      try { win.setTitle(file.name); } catch (err) {}
    });
    readerWindows.set(fileId, win);

    const readerBase = `http://127.0.0.1:${readerPort}/reader/`;
    win.webContents.on('will-navigate', (event, url) => {
      if (!url.startsWith(readerBase)) {
        event.preventDefault();
        if (/^https?:/i.test(url)) shell.openExternal(url).catch(() => {});
      }
    });
    win.webContents.setWindowOpenHandler(({ url }) => {
      if (/^https?:/i.test(url)) shell.openExternal(url).catch(() => {});
      return { action: 'deny' };
    });

    let allowClose = false;
    let closing = false;
    win.on('close', event => {
      saveBounds(key, win);
      if (allowClose) return;
      event.preventDefault();
      if (closing) return;
      closing = true;
      win.webContents.executeJavaScript('(function(){try{if(window.__frFlush)window.__frFlush();}catch(e){}})()')
        .catch(() => {})
        .finally(() => {
          setTimeout(() => {
            allowClose = true;
            if (!win.isDestroyed()) win.close();
          }, 140);
        });
    });
    win.on('closed', () => {
      readerWindows.delete(fileId);
      sendState();
    });
    win.on('blur', () => scheduleReassertReaderPins());
    win.once('ready-to-show', () => {
      win.show();
      win.focus();
      if (!wantFloat) {
        try { win.maximize(); } catch (err) {}
      }
      if (wantFloat) {
        applyReaderTopMost(win, true);
        scheduleReassertReaderPins();
      }
    });
    win.loadURL(buildReaderUrl(file, wantFloat ? 'float' : 'fullscreen')).catch(err => {
      console.error('打开阅读窗口失败', err);
      if (!win.isDestroyed()) win.close();
      notify('浮读 · 打开失败', err.message || '无法打开阅读窗口');
    });
  }

  async function importFilesFromDialog() {
    if (!library) return [];
    const parent = BrowserWindow.getFocusedWindow() || (mainWindow && !mainWindow.isDestroyed() ? mainWindow : null);
    const options = { title: '导入文件', properties: ['openFile', 'multiSelections'] };
    const result = parent ? await dialog.showOpenDialog(parent, options) : await dialog.showOpenDialog(options);
    if (result.canceled || !result.filePaths.length) return [];
    const imported = await library.importMany(result.filePaths);
    sendState();
    if (imported.length === 1) {
      const state = library.getState();
      openReader(imported[0].file.id, state.defaultMode === 'fullscreen' ? 'fullscreen' : 'float');
    }
    return imported;
  }

  async function sendLocalFilesFromDialog(peerId) {
    if (!library) return { ok: false, error: '尚未就绪' };
    const parent = BrowserWindow.getFocusedWindow() || (mainWindow && !mainWindow.isDestroyed() ? mainWindow : null);
    const options = { title: '选择要发送的文件', properties: ['openFile', 'multiSelections'] };
    const result = parent ? await dialog.showOpenDialog(parent, options) : await dialog.showOpenDialog(options);
    if (result.canceled || !result.filePaths.length) return { ok: true, count: 0 };
    const imported = await library.importMany(result.filePaths);
    sendState();
    if (imported.length) {
      syncManager.sendFiles(peerId, imported.map(item => item.file.id))
        .catch(err => notify('浮读 · 发送失败', err.message || '发送失败'));
    }
    return { ok: true, count: imported.length };
  }

  function registerIpc() {
    ipcMain.handle('app:get-state', () => buildState());
    ipcMain.handle('library:import', async () => {
      const imported = await importFilesFromDialog();
      return { ok: true, count: imported.length };
    });
    ipcMain.handle('library:import-paths', async (event, paths) => {
      if (!library || !Array.isArray(paths) || !paths.length) return { ok: false, count: 0 };
      const imported = await library.importMany(paths.map(String));
      sendState();
      if (imported.length === 1) {
        const state = library.getState();
        openReader(imported[0].file.id, state.defaultMode === 'fullscreen' ? 'fullscreen' : 'float');
      }
      return { ok: true, count: imported.length };
    });
    ipcMain.handle('library:delete', (event, id) => {
      library.deleteFile(String(id));
      sendState();
      return { ok: true };
    });
    ipcMain.handle('library:open', (event, payload) => {
      if (!payload || !payload.id) return { ok: false };
      openReader(String(payload.id), payload.mode === 'fullscreen' ? 'fullscreen' : 'float');
      return { ok: true };
    });
    ipcMain.handle('settings:set-default-mode', (event, mode) => {
      library.setDefaultMode(mode === 'fullscreen' ? 'fullscreen' : 'float');
      sendState();
      return { ok: true };
    });
    ipcMain.handle('settings:set-device-name', (event, name) => {
      library.setDeviceName(String(name || ''));
      sendState();
      return { ok: true };
    });
    ipcMain.handle('sync:request-pair', async (event, payload) => {
      if (!syncManager) return { ok: false, error: '尚未就绪' };
      try {
        await syncManager.requestPair(payload && payload.host, payload && payload.port);
        sendState();
        return { ok: true };
      } catch (err) {
        return { ok: false, error: err.message || '配对失败' };
      }
    });
    ipcMain.handle('sync:respond-pair', (event, accept) => {
      finishPair(!!accept);
      return { ok: true };
    });
    ipcMain.handle('sync:send-files', (event, payload) => {
      if (!syncManager || !payload || !payload.peerId) return { ok: false, error: '参数错误' };
      syncManager.sendFiles(String(payload.peerId), Array.isArray(payload.ids) ? payload.ids.map(String) : [])
        .catch(err => notify('浮读 · 发送失败', err.message || '发送失败'));
      return { ok: true };
    });
    ipcMain.handle('sync:send-local', (event, peerId) => {
      return sendLocalFilesFromDialog(String(peerId));
    });
    ipcMain.handle('sync:clear-transfer', () => {
      if (syncManager) syncManager.clearTransfer();
      return { ok: true };
    });

    ipcMain.on('reader:progress', (event, fileId, json) => {
      if (!library) return;
      library.updateProgress(String(fileId), String(json || ''));
      scheduleState(500);
    });
    ipcMain.on('reader:error', (event, fileId, message) => {
      console.error('reader error', fileId, message);
      notify('浮读 · 阅读器提示', String(message || '未知错误'));
    });
    ipcMain.on('reader:notes:save', (event, fileId, text) => {
      if (!library) return;
      library.updateNotes(String(fileId), String(text == null ? '' : text));
      scheduleState(400);
    });
    ipcMain.handle('reader:notes:get', (event, fileId) => {
      const file = library && library.getFile(String(fileId));
      return file ? (file.notes || '') : '';
    });
    ipcMain.on('reader:annotations:get', (event, fileId) => {
      const file = library && library.getFile(String(fileId));
      event.returnValue = file && file.annotations ? String(file.annotations) : '[]';
    });
    ipcMain.on('reader:annotations:save', (event, fileId, json) => {
      if (!library) return;
      library.updateAnnotations(String(fileId), String(json == null ? '[]' : json));
      scheduleState(400);
    });
    ipcMain.handle('reader:get-pin', event => {
      const win = BrowserWindow.fromWebContents(event.sender);
      return !!(win && !win.isDestroyed() && win.isAlwaysOnTop());
    });
    ipcMain.handle('reader:toggle-pin', event => {
      const win = BrowserWindow.fromWebContents(event.sender);
      if (!win || win.isDestroyed()) return false;
      return setReaderPin(win, !win.isAlwaysOnTop());
    });
    ipcMain.handle('reader:get-selection', async event => {
      try {
        return await event.sender.executeJavaScript(
          "(function(){try{var s=window.getSelection();return s?s.toString():'';}catch(e){return '';}})()",
          false
        );
      } catch (err) {
        return '';
      }
    });
  }

  function togglePinFocused() {
    const win = BrowserWindow.getFocusedWindow();
    if (!win) return;
    const isReader = Array.from(readerWindows.values()).includes(win);
    if (!isReader) return;
    const next = !win.isAlwaysOnTop();
    setReaderPin(win, next);
    sendToast(next ? '已置顶当前阅读窗口（Ctrl+T 再次取消）' : '已取消置顶');
  }

  function broadcastReaderPinStates() {
    for (const win of readerWindows.values()) {
      if (win && !win.isDestroyed()) {
        try { win.webContents.send('reader:pin-state', win.isAlwaysOnTop()); } catch (err) {}
      }
    }
  }

  function applyReaderTopMost(win, force = false) {
    if (!win || win.isDestroyed()) return;
    try {
      if (force) win.setAlwaysOnTop(false);
      win.setAlwaysOnTop(true, READER_PIN_LEVEL);
      if (typeof win.moveTop === 'function') win.moveTop();
    } catch (err) {
      try { win.setAlwaysOnTop(true); } catch (inner) {}
    }
  }

  function reassertPinnedReaders() {
    for (const win of readerWindows.values()) {
      if (!win || win.isDestroyed() || !win.isAlwaysOnTop() || win.isMinimized()) continue;
      applyReaderTopMost(win, true);
    }
  }

  function scheduleReassertReaderPins() {
    for (const delay of [0, 90, 320]) {
      setTimeout(reassertPinnedReaders, delay);
    }
  }

  function setReaderPin(win, pinned) {
    if (!win || win.isDestroyed()) return false;
    try {
      if (pinned) applyReaderTopMost(win);
      else win.setAlwaysOnTop(false);
    } catch (err) {
      try { win.setAlwaysOnTop(!!pinned); } catch (inner) {}
    }
    broadcastReaderPinStates();
    return win.isAlwaysOnTop();
  }

  function toggleFullScreenFocused() {
    const win = BrowserWindow.getFocusedWindow();
    if (!win) return;
    win.setFullScreen(!win.isFullScreen());
  }

  function toggleDevToolsFocused() {
    const win = BrowserWindow.getFocusedWindow();
    if (win) win.webContents.toggleDevTools();
  }

  function buildMenu() {
    const isDev = !app.isPackaged;
    const template = [
      {
        label: '文件',
        submenu: [
          {
            label: '导入文件…',
            accelerator: 'CmdOrCtrl+O',
            click: () => {
              importFilesFromDialog().catch(err => notify('浮读 · 导入失败', (err && err.message) || '导入失败'));
            },
          },
          { type: 'separator' },
          { label: '回到书库', accelerator: 'CmdOrCtrl+Shift+B', click: () => showMainWindow() },
          { type: 'separator' },
          { label: '退出', role: 'quit' },
        ],
      },
      {
        label: '编辑',
        submenu: [
          { label: '撤销', role: 'undo' },
          { label: '重做', role: 'redo' },
          { type: 'separator' },
          { label: '剪切', role: 'cut' },
          { label: '复制', role: 'copy' },
          { label: '粘贴', role: 'paste' },
          { label: '全选', role: 'selectAll' },
        ],
      },
      {
        label: '阅读',
        submenu: [
          { label: '切换当前阅读窗口置顶', accelerator: 'CmdOrCtrl+T', click: togglePinFocused },
          { label: '全屏 / 还原 (F11)', accelerator: 'F11', click: toggleFullScreenFocused },
          { type: 'separator' },
          { label: '切换开发者工具', accelerator: 'F12', click: toggleDevToolsFocused },
        ],
      },
      {
        label: '帮助',
        submenu: [
          { label: '打开数据目录', click: () => { if (library) shell.openPath(library.dataDir); } },
          {
            label: '关于浮读',
            click: () => {
              dialog.showMessageBox({
                type: 'info',
                title: '关于浮读',
                message: '浮读 ' + app.getVersion(),
                detail: '把文件挂在屏幕上。\n支持 PDF、DOCX、XLSX/XLS/CSV、PPTX、EPUB、TXT/Markdown 与图片。\n支持多条气泡批注和图钉置顶；文件只保存在本机，同一 Wi-Fi 下可与手机端互传。',
                buttons: ['好'],
              });
            },
          },
        ],
      },
    ];
    if (isDev) {
      template.push({
        label: '开发',
        submenu: [
          { label: '刷新主窗口', accelerator: 'CmdOrCtrl+R', click: () => { if (mainWindow) mainWindow.reload(); } },
        ],
      });
    }
    Menu.setApplicationMenu(Menu.buildFromTemplate(template));
  }

  function createMainWindow() {
    if (mainWindow && !mainWindow.isDestroyed()) {
      mainWindow.show();
      mainWindow.focus();
      return;
    }
    readWindowConfig();
    const bounds = boundsForKey('main', { width: 1120, height: 760 });
    mainWindow = new BrowserWindow({
      width: bounds.width,
      height: bounds.height,
      ...(bounds.x != null ? { x: bounds.x, y: bounds.y } : {}),
      minWidth: 900,
      minHeight: 600,
      title: '浮读',
      icon: fs.existsSync(iconPath) ? iconPath : undefined,
      show: false,
      autoHideMenuBar: true,
      backgroundColor: background(),
      webPreferences: {
        preload: path.join(__dirname, 'preload-main.js'),
        contextIsolation: true,
        nodeIntegration: false,
        sandbox: false,
        spellcheck: false,
      },
    });
    mainWindow.once('ready-to-show', () => {
      if (mainWindow && !mainWindow.isDestroyed()) mainWindow.show();
    });
    mainWindow.on('focus', () => {
      sendState();
      scheduleReassertReaderPins();
    });
    mainWindow.on('close', () => {
      saveBounds('main', mainWindow);
      finishPair(false);
    });
    mainWindow.on('closed', () => {
      mainWindow = null;
      finishPair(false);
    });
    mainWindow.webContents.setWindowOpenHandler(({ url }) => {
      if (/^https?:/i.test(url)) shell.openExternal(url).catch(() => {});
      return { action: 'deny' };
    });
    mainWindow.loadFile(path.join(__dirname, 'renderer', 'index.html')).catch(err => {
      console.error('加载主界面失败', err);
    });
  }

  app.on('second-instance', () => {
    if (app.isReady() && library) showMainWindow();
  });

  app.whenReady().then(async () => {
    if (appInitializing) return;
    appInitializing = true;
    try {
      fs.mkdirSync(app.getPath('userData'), { recursive: true });
      readWindowConfig();
      library = createLibrary(app.getPath('userData'));
      const bundledShared = path.join(__dirname, 'shared');
      const repoShared = path.join(__dirname, '..', 'shared');
      const sharedDir = fs.existsSync(path.join(bundledShared, 'reader')) ? bundledShared : repoShared;
      readerServer = createReaderServer(sharedDir, library.libraryDir);
      readerPort = await readerServer.listen();
      syncManager = createSync({
        library,
        onPairRequest: handlePairRequest,
        onNotify: notify,
        onState: () => sendState(),
        onLibraryChanged: () => sendState(),
      });
      try {
        await syncManager.start();
      } catch (err) {
        console.error('互传服务启动失败', err);
        sendToast('互传服务启动失败：' + (err.message || err));
      }
      registerIpc();
      buildMenu();
      createMainWindow();
    } catch (err) {
      dialog.showErrorBox('浮读启动失败', String((err && err.stack) || err));
      app.quit();
    }
  });

  app.on('activate', () => {
    if (library) showMainWindow();
  });

  app.on('window-all-closed', () => {
    if (process.platform !== 'darwin') app.quit();
  });

  app.on('before-quit', () => {
    try { if (library) library.flush(); } catch (err) {}
    try { if (syncManager) syncManager.stop(); } catch (err) {}
  });
}
