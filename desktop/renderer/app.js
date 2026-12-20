'use strict';

const api = window.floatRead;
const $ = id => document.getElementById(id);

const state = {
  files: [],
  lastId: null,
  defaultMode: 'float',
  deviceName: '',
  deviceId: '',
  sync: { peers: [], pairing: null, transfer: null, address: '', httpPort: 0 },
  platform: 'windows',
  version: '1.0.0',
  dataDir: '',
};

let activeTab = 'library';
let searchQuery = '';
let popMenu = null;
let popMenuAnchor = null;
let dragDepth = 0;
let pairRequest = null;

function esc(value) {
  return String(value == null ? '' : value)
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;');
}

function extGroup(ext) {
  ext = String(ext || '').toLowerCase();
  if (ext === 'pdf') return 'pdf';
  if (['doc', 'docx', 'wps'].includes(ext)) return 'doc';
  if (['xls', 'xlsx', 'xlsm', 'csv', 'tsv'].includes(ext)) return 'xls';
  if (['ppt', 'pptx', 'dps'].includes(ext)) return 'ppt';
  if (ext === 'epub') return 'epub';
  if (['png', 'jpg', 'jpeg', 'gif', 'webp', 'bmp', 'svg', 'ico'].includes(ext)) return 'img';
  if (['md', 'markdown', 'txt', 'log', 'json', 'xml', 'yaml', 'yml', 'ini', 'conf', 'html', 'htm', 'css', 'js', 'ts', 'jsx', 'tsx', 'py', 'java', 'kt', 'kts', 'c', 'cpp', 'h', 'hpp', 'cs', 'go', 'rs', 'rb', 'php', 'sh', 'bat', 'sql', 'toml'].includes(ext)) return 'txt';
  return 'other';
}

function typeLabel(ext) {
  ext = String(ext || '').toLowerCase();
  if (ext === 'pdf') return 'PDF';
  if (['doc', 'docx', 'wps'].includes(ext)) return 'DOC';
  if (['xls', 'xlsx', 'xlsm', 'csv', 'tsv'].includes(ext)) return 'XLS';
  if (['ppt', 'pptx', 'dps'].includes(ext)) return 'PPT';
  if (ext === 'epub') return 'EPUB';
  if (ext === 'md' || ext === 'markdown') return 'MD';
  if (['png', 'jpg', 'jpeg', 'gif', 'webp', 'bmp', 'svg', 'ico'].includes(ext)) return 'IMG';
  if (['txt', 'log'].includes(ext)) return 'TXT';
  if (['json', 'xml', 'yaml', 'yml', 'ini', 'conf'].includes(ext)) return 'TEXT';
  if (!ext) return 'FILE';
  return ext.toUpperCase().slice(0, 4);
}

function formatSize(bytes) {
  const n = Number(bytes) || 0;
  if (n < 1024) return `${n} B`;
  const kb = n / 1024;
  if (kb < 1024) return `${Math.round(kb)} KB`;
  const mb = kb / 1024;
  if (mb < 1024) return `${mb.toFixed(1)} MB`;
  return `${(mb / 1024).toFixed(2)} GB`;
}

function timeAgo(ts) {
  const time = Number(ts) || 0;
  if (!time) return '';
  const diff = Date.now() - time;
  if (diff < 60000) return '刚刚';
  if (diff < 3600000) return `${Math.floor(diff / 60000)} 分钟前`;
  if (diff < 86400000) return `${Math.floor(diff / 3600000)} 小时前`;
  if (diff < 172800000) return '昨天';
  if (diff < 604800000) return `${Math.floor(diff / 86400000)} 天前`;
  const d = new Date(time);
  return `${d.getMonth() + 1}月${d.getDate()}日`;
}

function parseProgress(json) {
  if (!json) return { fraction: null, label: '' };
  try {
    const p = typeof json === 'string' ? JSON.parse(json) : json;
    if (p.kind === 'pdf') {
      const page = Number(p.page) || 0;
      const pages = Number(p.pages) || 0;
      const fraction = pages > 0 ? Math.max(0, Math.min(1, page / pages)) : null;
      const label = pages > 0 ? `第 ${page} / ${pages} 页` : (page > 0 ? `第 ${page} 页` : '');
      return { fraction, label };
    }
    const ratio = Math.max(0, Math.min(1, Number(p.ratio) || 0));
    return { fraction: ratio, label: ratio >= 0.995 ? '已读完' : `已读 ${Math.round(ratio * 100)}%` };
  } catch (err) {
    return { fraction: null, label: '' };
  }
}

function badge(file, small) {
  return `<div class="type-badge type-${extGroup(file.ext)}${small ? ' small' : ''}">${esc(typeLabel(file.ext))}</div>`;
}

function fileMeta(file) {
  const ts = (file.lastOpenedAt > 0) ? file.lastOpenedAt : file.addedAt;
  return [typeLabel(file.ext), formatSize(file.size), timeAgo(ts)].filter(Boolean).join(' · ');
}

function progressRow(progress) {
  if (progress.fraction == null) return '';
  const pct = Math.max(0, Math.min(100, progress.fraction * 100));
  return `<div class="progress-row"><div class="progress"><i style="width:${pct.toFixed(1)}%"></i></div><span>${esc(progress.label)}</span></div>`;
}

function platformLabel(platform) {
  const p = String(platform || '').toLowerCase();
  if (['windows', 'macos', 'linux'].includes(p)) return '电脑';
  if (p === 'android') return '手机';
  return '设备';
}

function showToast(message) {
  const host = $('toastHost');
  if (!host) return;
  const toast = document.createElement('div');
  toast.className = 'toast';
  toast.textContent = String(message || '');
  host.appendChild(toast);
  setTimeout(() => {
    toast.style.transition = 'opacity .25s';
    toast.style.opacity = '0';
    setTimeout(() => toast.remove(), 280);
  }, 3200);
}

async function openFile(id, mode) {
  try {
    const result = await api.openFile(id, mode);
    if (result && result.ok === false) showToast('打开失败');
  } catch (err) {
    showToast('打开失败：' + (err.message || err));
  }
}

function closePopMenu() {
  if (popMenu) {
    popMenu.remove();
    popMenu = null;
  }
  popMenuAnchor = null;
}

function toggleFileMenu(button) {
  const fileId = button.dataset.id;
  if (popMenu && popMenuAnchor === button) {
    closePopMenu();
    return;
  }
  closePopMenu();
  const file = state.files.find(item => item.id === fileId);
  if (!file) return;
  const menu = document.createElement('div');
  menu.className = 'pop-menu';
  menu.innerHTML = `
    <button type="button" data-action="open-float" data-id="${esc(file.id)}">悬浮阅读</button>
    <button type="button" data-action="open-fullscreen" data-id="${esc(file.id)}">全屏阅读</button>
    <button type="button" class="danger" data-action="delete-file" data-id="${esc(file.id)}">删除</button>
  `;
  document.body.appendChild(menu);
  popMenu = menu;
  popMenuAnchor = button;
  const rect = button.getBoundingClientRect();
  const mw = menu.offsetWidth;
  const mh = menu.offsetHeight;
  let left = Math.max(10, Math.min(rect.right - mw, window.innerWidth - mw - 10));
  let top = rect.bottom + 6;
  if (top + mh > window.innerHeight - 10) top = Math.max(10, rect.top - mh - 6);
  menu.style.left = `${left}px`;
  menu.style.top = `${top}px`;
}

/* ---------- 渲染 ---------- */

function renderSidebar() {
  $('sideDevice').textContent = state.deviceName || '—';
  const address = state.sync && state.sync.address ? state.sync.address : '未连接到局域网';
  $('sideAddress').textContent = `本机 ${address}`;
  $('sideVersion').textContent = `v${state.version || '1.0.0'}`;
}

function renderLibrary() {
  const continueArea = $('continueArea');
  const body = $('libraryBody');
  const lastFile = state.files.find(file => file.id === state.lastId);
  const query = searchQuery.trim();

  if (lastFile && !query) {
    const progress = parseProgress(lastFile.progress);
    const meta = [progress.label, timeAgo(lastFile.lastOpenedAt || lastFile.addedAt)].filter(Boolean).join(' · ');
    continueArea.innerHTML = `
      <div class="card continue-card">
        ${badge(lastFile)}
        <div class="continue-info">
          <div class="continue-label">继续阅读</div>
          <div class="continue-name">${esc(lastFile.name)}</div>
          <div class="continue-meta">${esc(meta)}</div>
          ${progressRow(progress)}
        </div>
        <div class="continue-actions">
          <button class="btn btn-ghost btn-small" data-action="open-fullscreen" data-id="${esc(lastFile.id)}">全屏阅读</button>
          <button class="btn btn-primary btn-small" data-action="open-float" data-id="${esc(lastFile.id)}">悬浮阅读</button>
        </div>
      </div>`;
  } else {
    continueArea.innerHTML = '';
  }

  const queryLower = query.toLowerCase();
  const filtered = queryLower
    ? state.files.filter(file => file.name.toLowerCase().includes(queryLower))
    : state.files;

  if (!state.files.length && !query) {
    body.innerHTML = `
      <div class="empty">
        <div class="empty-mark">浮</div>
        <h2>把文件交给浮读</h2>
        <p>把文件拖到这里，或者点击右上角「导入文件」。<br>导入后点一下文件，就能用悬浮小窗阅读；阅读窗口右上角的钉子（或 Ctrl+T）可以固定/取消置顶。</p>
        <div class="empty-actions">
          <button class="btn btn-primary" data-action="import">导入文件</button>
        </div>
        <div class="import-hint">文件只保存在本机，不会上传到服务器。</div>
      </div>`;
    return;
  }

  if (!filtered.length) {
    body.innerHTML = `<div class="no-results">没有找到「${esc(query)}」。</div>`;
    return;
  }

  const cards = filtered.map(file => {
    const progress = parseProgress(file.progress);
    return `
      <div class="file-card" data-action="open-file" data-id="${esc(file.id)}">
        <div class="file-top">
          ${badge(file)}
          <button class="menu-btn" type="button" data-action="file-menu" data-id="${esc(file.id)}" aria-label="更多操作">⋯</button>
        </div>
        <div class="file-name">${esc(file.name)}</div>
        <div class="file-meta">${esc(fileMeta(file))}</div>
        ${progressRow(progress)}
      </div>`;
  }).join('');

  body.innerHTML = `
    <div class="section-title">
      <h2>书库</h2>
      <span>${query ? `${filtered.length} 个匹配` : `${state.files.length} 个文件`}</span>
    </div>
    <div class="file-grid">${cards}</div>`;
}

function renderTransfer() {
  const body = $('transferBody');
  if (!body) return;
  const sync = state.sync || {};
  const peers = sync.peers || [];
  const pairing = sync.pairing;
  const transfer = sync.transfer;
  const pairingActive = !!pairing;

  let html = `
    <div class="card">
      <div class="card-label">这台设备</div>
      <div class="device-row">
        <div class="device-avatar">浮</div>
        <div>
          <div class="device-name">${esc(state.deviceName || '—')}</div>
          <div class="device-address">地址 ${esc(sync.address || '正在获取…')}</div>
        </div>
      </div>
      <p class="note">在同一 Wi-Fi 下打开手机端浮读的「传输」页，像文件传输助手一样互传文件。传文件时两端 App 都需要开着。首次启动 Windows 可能会弹出防火墙提示，请勾选「专用网络」并允许访问。</p>
    </div>`;

  if (pairing) {
    html += `
      <div class="card pairing-card">
        <div class="card-label">配对中</div>
        <div class="transfer-title">正在等待「${esc(pairing.targetName)}」确认配对…</div>
        <p class="note">请让对方在浮读里点「允许」。</p>
      </div>`;
  }

  if (transfer) {
    const receiving = transfer.direction === 'receive';
    let title;
    if (transfer.error) title = receiving ? '接收失败' : '发送失败';
    else if (transfer.done) title = receiving ? '已接收' : '已发送';
    else title = receiving ? '正在接收' : '正在发送';
    const sub = transfer.error ? `${title}：${transfer.error}` : title;
    const pct = Math.max(0, Math.min(100, (Number(transfer.fraction) || 0) * 100));
    html += `
      <div class="card transfer-card">
        <div class="card-label">${receiving ? `来自 ${esc(transfer.peerName)}` : `发送到 ${esc(transfer.peerName)}`}</div>
        <div class="transfer-top">
          <div style="min-width:0;flex:1 1 auto">
            <div class="transfer-title">${esc(transfer.fileName)}</div>
            <div class="transfer-sub">${esc(sub)}</div>
          </div>
          ${transfer.done ? '<button class="btn btn-ghost btn-small" data-action="clear-transfer">关闭</button>' : ''}
        </div>
        ${transfer.done && !transfer.error ? '' : `<div class="progress-row"><div class="progress"><i style="width:${pct.toFixed(1)}%"></i></div><span>${Math.round(pct)}%</span></div>`}
      </div>`;
  }

  html += `
    <div class="section-title">
      <h2>附近设备</h2>
      <span>${peers.length} 台</span>
    </div>`;

  if (!peers.length) {
    html += `
      <div class="card">
        <div class="card-label">没有发现设备</div>
        <p class="note">确保手机和电脑连接同一个 Wi-Fi，并都已打开浮读，然后等几秒。若路由器关闭了广播，可以用下面的手动连接。</p>
      </div>`;
  } else {
    html += '<div class="peer-list">';
    for (const peer of peers) {
      const pairBtn = peer.paired
        ? `<button class="btn btn-soft btn-small" data-action="send-library" data-id="${esc(peer.id)}">从书库发送</button>
           <button class="btn btn-primary btn-small" data-action="send-local" data-id="${esc(peer.id)}">发送本机文件</button>`
        : `<button class="btn btn-primary btn-small" data-action="pair" data-id="${esc(peer.id)}" ${pairingActive ? 'disabled' : ''}>配对</button>`;
      html += `
        <div class="card peer-card">
          <div class="peer-platform">${esc(platformLabel(peer.platform))}</div>
          <div class="peer-main">
            <div class="peer-name">${esc(peer.name)}</div>
            <div class="peer-status">${peer.paired ? '已配对' : '未配对'} · ${peer.online ? '在线' : '离线'}</div>
            ${peer.host ? `<div class="peer-host">${esc(peer.host)}:${esc(peer.port)}</div>` : ''}
          </div>
          <div class="peer-actions">${pairBtn}</div>
        </div>`;
    }
    html += '</div>';
  }

  html += `
    <div class="transfer-foot">
      <button class="btn btn-ghost btn-small" data-action="manual-connect">手动连接（输入 IP 地址）</button>
      <span class="note">传输时会自动带上阅读进度和笔记。</span>
    </div>`;

  body.innerHTML = html;
}

function renderSettings() {
  const body = $('settingsBody');
  if (!body) return;
  const defaultMode = state.defaultMode === 'fullscreen' ? 'fullscreen' : 'float';
  body.innerHTML = `
    <div class="card settings-card">
      <div class="card-label">阅读</div>
      <div class="form-label">点击文件时默认</div>
      <label class="radio-row"><input type="radio" name="defaultMode" value="float" ${defaultMode === 'float' ? 'checked' : ''}>悬浮小窗（置顶）</label>
      <label class="radio-row"><input type="radio" name="defaultMode" value="fullscreen" ${defaultMode === 'fullscreen' ? 'checked' : ''}>全屏阅读</label>
      <p class="note">悬浮小窗可以拖动、缩放；点阅读窗口工具栏的钉子（或按 Ctrl+T）切换置顶，固定后点击书库主界面也不会被盖下去。F11 切换全屏。也可以把文件直接拖进窗口导入。</p>
    </div>

    <div class="card settings-card">
      <div class="card-label">这台设备</div>
      <div class="form-label">同一 Wi-Fi 下互传、配对时显示的名字</div>
      <div class="input-row">
        <input class="text-input" id="deviceNameInput" type="text" maxlength="60" value="${esc(state.deviceName || '')}" spellcheck="false">
        <button class="btn btn-primary btn-small" data-action="save-device">保存</button>
      </div>
      <div class="kv"><b>本机地址</b><span>${esc((state.sync && state.sync.address) || '未连接到局域网')}</span></div>
      <p class="note">电脑之间、电脑与手机之间需要处于同一个局域网。首次启动时 Windows 防火墙可能询问是否允许网络访问，请选择允许「专用网络」。</p>
    </div>

    <div class="card settings-card">
      <div class="card-label">关于</div>
      <div style="font-size:14px;font-weight:600">浮读 ${esc(state.version || '1.0.0')}</div>
      <p class="note">文件只保存在这台电脑上，不会上传到服务器。<br>支持 PDF、DOCX、XLSX / XLS / CSV、PPTX、EPUB、TXT / Markdown、图片与常见文本文件。<br>旧版 .doc / .ppt / .wps 暂不支持，扫描版 PDF 可以查看但不支持 OCR。</p>
      <div class="kv"><b>数据目录</b><span>${esc(state.dataDir || '')}</span></div>
      <p class="note">外观跟随系统的浅色 / 深色模式。</p>
    </div>`;
}

function applyState(next) {
  if (!next) return;
  Object.assign(state, next);
  renderSidebar();
  renderLibrary();
  renderTransfer();
  const editingName = document.activeElement && document.activeElement.id === 'deviceNameInput';
  if (!editingName) renderSettings();
  closePopMenu();
}

/* ---------- 弹窗 ---------- */

function openModal(html) {
  $('modalRoot').innerHTML = `<div class="modal-backdrop">${html}</div>`;
}

function closeModal() {
  $('modalRoot').innerHTML = '';
}

function openDeleteConfirm(fileId) {
  const file = state.files.find(item => item.id === fileId);
  if (!file) return;
  openModal(`
    <div class="modal small">
      <div class="modal-head">
        <h3 class="modal-title">删除文件？</h3>
        <button class="modal-close" type="button" data-modal-close>×</button>
      </div>
      <div class="modal-body">
        <p>「${esc(file.name)}」会从浮读书库中移除，本机副本也会删除。</p>
      </div>
      <div class="modal-foot">
        <button class="btn btn-ghost" type="button" data-modal-close>取消</button>
        <button class="btn btn-primary" type="button" id="deleteConfirmBtn">删除</button>
      </div>
    </div>`);
  const confirmBtn = $('deleteConfirmBtn');
  if (confirmBtn) {
    confirmBtn.addEventListener('click', async () => {
      closeModal();
      try { await api.deleteFile(fileId); } catch (err) { showToast('删除失败'); }
    });
  }
}

function openLibraryPicker(peerId) {
  const peer = (state.sync.peers || []).find(item => item.id === peerId);
  if (!peer) return;
  const files = state.files;
  const list = files.length
    ? files.map(file => `
        <label class="pick-row">
          <input type="checkbox" value="${esc(file.id)}">
          <div class="pick-info">
            <div class="pick-name">${esc(file.name)}</div>
            <div class="pick-meta">${esc(typeLabel(file.ext))} · ${esc(formatSize(file.size))}</div>
          </div>
        </label>`).join('')
    : '<p class="no-results">书库还是空的，先导入一些文件吧。</p>';
  openModal(`
    <div class="modal">
      <div class="modal-head">
        <h3 class="modal-title">从书库发送到 ${esc(peer.name)}</h3>
        <button class="modal-close" type="button" data-modal-close>×</button>
      </div>
      <div class="modal-body">
        <div class="pick-list" id="pickList">${list}</div>
        <p class="modal-note">发送时会自动带上阅读进度和笔记；如果对方已有同一文件，会合并较新的进度。</p>
      </div>
      <div class="modal-foot">
        <button class="btn btn-ghost" type="button" data-modal-close>取消</button>
        <button class="btn btn-primary" type="button" id="pickSend" disabled>发送</button>
      </div>
    </div>`);
  const sendBtn = $('pickSend');
  const update = () => {
    if (!sendBtn) return;
    const count = document.querySelectorAll('#pickList input:checked').length;
    sendBtn.disabled = count === 0;
    sendBtn.textContent = count ? `发送 (${count})` : '发送';
  };
  const listEl = $('pickList');
  if (listEl) listEl.addEventListener('change', update);
  if (sendBtn) {
    sendBtn.addEventListener('click', async () => {
      const ids = Array.from(document.querySelectorAll('#pickList input:checked')).map(input => input.value);
      if (!ids.length) return;
      closeModal();
      try {
        const result = await api.sendFiles(peerId, ids);
        if (result && result.ok === false) showToast(result.error || '发送失败');
      } catch (err) {
        showToast('发送失败：' + (err.message || err));
      }
    });
  }
}

function openManualConnect() {
  openModal(`
    <div class="modal small">
      <div class="modal-head">
        <h3 class="modal-title">手动连接</h3>
        <button class="modal-close" type="button" data-modal-close>×</button>
      </div>
      <div class="modal-body">
        <p>输入手机端「传输」页显示的地址，例如 192.168.1.5 或 192.168.1.5:42800。对方会弹出配对确认。</p>
        <div class="form-label">对方地址</div>
        <input class="text-input" id="manualHostInput" type="text" placeholder="192.168.1.5:42800" spellcheck="false" autocomplete="off">
        <p class="modal-note">只有在同一 Wi-Fi 下并且对方打开了浮读时才能连接。</p>
      </div>
      <div class="modal-foot">
        <button class="btn btn-ghost" type="button" data-modal-close>取消</button>
        <button class="btn btn-primary" type="button" id="manualConnectBtn">连接</button>
      </div>
    </div>`);
  const input = $('manualHostInput');
  const button = $('manualConnectBtn');
  const submit = async () => {
    const host = input ? input.value.trim() : '';
    if (!host) return;
    closeModal();
    await requestPairFromInput(host);
  };
  if (button) button.addEventListener('click', submit);
  if (input) {
    input.focus();
    input.addEventListener('keydown', event => {
      if (event.key === 'Enter') submit();
    });
  }
}

async function requestPairFromInput(host) {
  try {
    const result = await api.requestPair(host, null);
    if (result && result.ok === false) showToast(result.error || '配对失败');
    else if (result && result.ok) showToast('配对成功');
  } catch (err) {
    showToast('配对失败：' + (err.message || err));
  }
}

function showPairRequest(request) {
  const root = $('pairModalRoot');
  if (!request) {
    pairRequest = null;
    root.innerHTML = '';
    return;
  }
  pairRequest = request;
  const platform = platformLabel(request.platform);
  root.innerHTML = `
    <div class="modal-backdrop">
      <div class="modal small">
        <div class="modal-head">
          <h3 class="modal-title">配对请求</h3>
        </div>
        <div class="modal-body">
          <p class="pair-card-text">${esc(request.name)}（${esc(platform)}）想和这台设备配对。配对后就可以互传文件。</p>
        </div>
        <div class="modal-foot">
          <button class="btn btn-ghost" type="button" id="pairRejectBtn">拒绝</button>
          <button class="btn btn-primary" type="button" id="pairAcceptBtn">允许</button>
        </div>
      </div>
    </div>`;
  const accept = $('pairAcceptBtn');
  const reject = $('pairRejectBtn');
  if (accept) accept.addEventListener('click', () => { api.respondPair(true); root.innerHTML = ''; pairRequest = null; });
  if (reject) reject.addEventListener('click', () => { api.respondPair(false); root.innerHTML = ''; pairRequest = null; });
}

/* ---------- 事件 ---------- */

function switchTab(tab) {
  if (!['library', 'transfer', 'settings'].includes(tab)) return;
  activeTab = tab;
  document.querySelectorAll('.nav-item').forEach(item => {
    item.classList.toggle('active', item.dataset.tab === tab);
  });
  for (const name of ['library', 'transfer', 'settings']) {
    const view = $(`view-${name}`);
    if (view) view.classList.toggle('hidden', name !== tab);
  }
  closePopMenu();
  if (tab === 'settings') renderSettings();
}

function showImportOverlay(show) {
  const overlay = $('dropOverlay');
  if (overlay) overlay.classList.toggle('hidden', !show);
}

async function importPaths(paths) {
  if (!paths || !paths.length) return;
  try {
    const result = await api.importPaths(paths);
    if (result && result.count === 0) showToast('没有导入任何文件');
  } catch (err) {
    showToast('导入失败：' + (err.message || err));
  }
}

function bindEvents() {
  const nav = $('nav');
  if (nav) {
    nav.addEventListener('click', event => {
      const item = event.target.closest('.nav-item');
      if (item) switchTab(item.dataset.tab);
    });
  }

  const searchInput = $('searchInput');
  if (searchInput) {
    searchInput.addEventListener('input', () => {
      searchQuery = searchInput.value || '';
      renderLibrary();
    });
  }

  const importBtn = $('btnImport');
  if (importBtn) {
    importBtn.addEventListener('click', () => {
      api.importFiles().catch(err => showToast('导入失败：' + (err.message || err)));
    });
  }

  const settingsView = $('view-settings');
  if (settingsView) {
    settingsView.addEventListener('change', event => {
      const target = event.target;
      if (target && target.name === 'defaultMode') {
        api.setDefaultMode(target.value).catch(err => showToast('保存失败：' + (err.message || err)));
      }
    });
    settingsView.addEventListener('keydown', event => {
      if (event.key === 'Enter' && event.target && event.target.id === 'deviceNameInput') {
        event.preventDefault();
        saveDeviceName();
      }
    });
  }

  document.addEventListener('click', event => {
    const target = event.target;
    if (!(target instanceof Element)) return;

    if (target.closest('[data-modal-close]')) {
      closeModal();
      return;
    }
    if (target.classList.contains('modal-backdrop') && target.closest('#modalRoot')) {
      closeModal();
      return;
    }

    const actionable = target.closest('[data-action]');
    if (!actionable) return;
    const action = actionable.dataset.action;
    const id = actionable.dataset.id;

    switch (action) {
      case 'import':
        api.importFiles().catch(err => showToast('导入失败：' + (err.message || err)));
        break;
      case 'open-file':
        openFile(id, state.defaultMode === 'fullscreen' ? 'fullscreen' : 'float');
        break;
      case 'file-menu':
        toggleFileMenu(actionable);
        break;
      case 'open-float':
        closePopMenu();
        openFile(id, 'float');
        break;
      case 'open-fullscreen':
        closePopMenu();
        openFile(id, 'fullscreen');
        break;
      case 'delete-file':
        closePopMenu();
        openDeleteConfirm(id);
        break;
      case 'save-device':
        saveDeviceName();
        break;
      case 'pair': {
        const peer = (state.sync.peers || []).find(item => item.id === id);
        if (peer) {
          api.requestPair(peer.host, peer.port).then(result => {
            if (result && result.ok === false) showToast(result.error || '配对失败');
            else if (result && result.ok) showToast('配对成功');
          }).catch(err => showToast('配对失败：' + (err.message || err)));
        }
        break;
      }
      case 'send-library':
        openLibraryPicker(id);
        break;
      case 'send-local':
        api.sendLocalFiles(id).then(result => {
          if (result && result.ok === false) showToast(result.error || '发送失败');
        }).catch(err => showToast('发送失败：' + (err.message || err)));
        break;
      case 'manual-connect':
        openManualConnect();
        break;
      case 'clear-transfer':
        api.clearTransfer().catch(() => {});
        break;
      default:
        break;
    }
  });

  document.addEventListener('pointerdown', event => {
    if (!popMenu) return;
    const target = event.target;
    if (!(target instanceof Element)) return;
    if (target.closest('.pop-menu') || target.closest('[data-action="file-menu"]')) return;
    closePopMenu();
  }, true);

  document.addEventListener('keydown', event => {
    if (event.key === 'Escape') {
      if (popMenu) closePopMenu();
      else if ($('modalRoot').innerHTML) closeModal();
    }
  });

  window.addEventListener('scroll', closePopMenu, true);
  window.addEventListener('resize', closePopMenu);

  window.addEventListener('dragenter', event => {
    if (!event.dataTransfer || !Array.from(event.dataTransfer.types || []).includes('Files')) return;
    event.preventDefault();
    dragDepth += 1;
    showImportOverlay(true);
  });
  window.addEventListener('dragover', event => {
    if (!event.dataTransfer || !Array.from(event.dataTransfer.types || []).includes('Files')) return;
    event.preventDefault();
    event.dataTransfer.dropEffect = 'copy';
  });
  window.addEventListener('dragleave', event => {
    if (!event.dataTransfer) return;
    dragDepth = Math.max(0, dragDepth - 1);
    if (dragDepth === 0) showImportOverlay(false);
  });
  window.addEventListener('drop', event => {
    if (!event.dataTransfer) return;
    event.preventDefault();
    dragDepth = 0;
    showImportOverlay(false);
    const files = Array.from(event.dataTransfer.files || []);
    if (!files.length) return;
    const paths = files.map(file => {
      try { return api.getPathForFile(file); } catch (err) { return ''; }
    }).filter(Boolean);
    if (!paths.length) {
      showToast('无法读取拖入文件的路径');
      return;
    }
    importPaths(paths);
  });
}

async function saveDeviceName() {
  const input = $('deviceNameInput');
  if (!input) return;
  const name = input.value.trim();
  try {
    await api.setDeviceName(name);
    showToast('设备名称已保存');
    renderSettings();
  } catch (err) {
    showToast('保存失败：' + (err.message || err));
  }
}

async function init() {
  if (!api) {
    document.body.innerHTML = '<div style="padding:40px;font-family:sans-serif">请在浮读桌面应用中打开此页面。</div>';
    return;
  }
  bindEvents();
  api.onState(applyState);
  api.onToast(showToast);
  api.onPairRequest(showPairRequest);
  try {
    const initial = await api.getState();
    applyState(initial);
  } catch (err) {
    console.error(err);
    showToast('读取书库失败');
  }
}

init();
