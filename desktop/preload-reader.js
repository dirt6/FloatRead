'use strict';

const { contextBridge, ipcRenderer } = require('electron');

function argValue(prefix) {
  const arg = process.argv.find(item => String(item).startsWith(prefix));
  if (!arg) return '';
  try {
    return Buffer.from(arg.slice(prefix.length), 'base64').toString('utf8');
  } catch (err) {
    return '';
  }
}

const fileId = argValue('--floatread-file-id-b64=');
let panel = null;
let textarea = null;
let saveTimer = null;

function saveNotesNow() {
  if (saveTimer) {
    clearTimeout(saveTimer);
    saveTimer = null;
  }
  if (textarea && fileId) {
    ipcRenderer.send('reader:notes:save', fileId, textarea.value);
  }
}

function scheduleSave() {
  if (saveTimer) clearTimeout(saveTimer);
  saveTimer = setTimeout(() => {
    saveTimer = null;
    saveNotesNow();
  }, 350);
}

function injectStyle() {
  if (document.getElementById('fr-notes-style')) return;
  const style = document.createElement('style');
  style.id = 'fr-notes-style';
  style.textContent = `
    #fr-notes-panel {
      position: fixed;
      right: 12px;
      top: 54px;
      z-index: 2147483000;
      width: min(350px, calc(100vw - 24px));
      max-height: calc(100vh - 84px);
      display: flex;
      flex-direction: column;
      box-sizing: border-box;
      padding: 12px;
      border: 1px solid var(--line, #e4dccd);
      border-radius: 16px;
      background: var(--paper, #f5f0e5);
      color: var(--ink, #211e18);
      box-shadow: 0 14px 40px rgba(30, 20, 10, .22);
      font-family: var(--ui-font, "Microsoft YaHei", "Segoe UI", system-ui, sans-serif);
    }
    #fr-notes-panel .fr-notes-head {
      display: flex;
      align-items: center;
      gap: 4px;
      flex: 0 0 auto;
      margin-bottom: 8px;
    }
    #fr-notes-panel .fr-notes-title {
      flex: 1 1 auto;
      font-family: var(--serif-font, Georgia, "SimSun", serif);
      font-size: 15px;
      font-weight: 700;
    }
    #fr-notes-panel button {
      appearance: none;
      border: 0;
      background: transparent;
      color: var(--accent, #c0583a);
      font: inherit;
      font-size: 12px;
      padding: 5px 7px;
      border-radius: 8px;
      cursor: pointer;
    }
    #fr-notes-panel button:hover { background: var(--accent-soft, #f0d9cd); }
    #fr-notes-panel textarea {
      flex: 1 1 auto;
      width: 100%;
      min-height: 180px;
      box-sizing: border-box;
      resize: vertical;
      border: 0;
      outline: none;
      background: transparent;
      color: var(--ink, #211e18);
      font: inherit;
      font-size: 14px;
      line-height: 1.7;
    }
    #fr-notes-panel textarea::placeholder { color: var(--muted, #7d7566); }
  `;
  document.head.appendChild(style);
}

async function toggleNotes() {
  if (panel) {
    saveNotesNow();
    panel.remove();
    panel = null;
    textarea = null;
    return;
  }
  if (!document.body) return;
  injectStyle();
  let notes = '';
  let initialSelection = '';
  try { initialSelection = await ipcRenderer.invoke('reader:get-selection'); } catch (err) { initialSelection = ''; }
  try { notes = await ipcRenderer.invoke('reader:notes:get', fileId); } catch (err) { notes = ''; }
  panel = document.createElement('div');
  panel.id = 'fr-notes-panel';

  const head = document.createElement('div');
  head.className = 'fr-notes-head';
  const title = document.createElement('div');
  title.className = 'fr-notes-title';
  title.textContent = '笔记';
  head.appendChild(title);

  const quoteBtn = document.createElement('button');
  quoteBtn.type = 'button';
  quoteBtn.textContent = '引用选中';
  quoteBtn.addEventListener('click', async () => {
    let selected = '';
    try { selected = await ipcRenderer.invoke('reader:get-selection'); } catch (err) { selected = ''; }
    if (!selected || !selected.trim()) selected = initialSelection;
    if (!selected || !selected.trim()) return;
    initialSelection = '';
    const quoted = selected.trim().split(/\r?\n/).map(line => '> ' + line).join('\n');
    if (textarea.value.trim()) textarea.value += '\n\n';
    textarea.value += quoted + '\n';
    textarea.focus();
    textarea.selectionStart = textarea.selectionEnd = textarea.value.length;
    scheduleSave();
  });
  head.appendChild(quoteBtn);

  const doneBtn = document.createElement('button');
  doneBtn.type = 'button';
  doneBtn.textContent = '完成';
  doneBtn.addEventListener('click', () => {
    saveNotesNow();
    panel.remove();
    panel = null;
    textarea = null;
  });
  head.appendChild(doneBtn);
  panel.appendChild(head);

  textarea = document.createElement('textarea');
  textarea.value = notes || '';
  textarea.placeholder = '在这里记下想法…';
  textarea.spellcheck = false;
  textarea.addEventListener('input', scheduleSave);
  textarea.addEventListener('blur', saveNotesNow);
  textarea.addEventListener('keydown', event => {
    if (event.key === 'Escape') {
      event.preventDefault();
      saveNotesNow();
      panel.remove();
      panel = null;
      textarea = null;
    }
  });
  panel.appendChild(textarea);
  document.body.appendChild(panel);
  textarea.focus();
  textarea.selectionStart = textarea.selectionEnd = textarea.value.length;
}

function injectPinButton() {
  if (document.getElementById('fr-pin-btn')) return;
  const toolbar = document.querySelector('#toolbar');
  if (!toolbar) return;
  const button = document.createElement('button');
  button.id = 'fr-pin-btn';
  button.type = 'button';
  button.className = 'tb-btn fr-pin-btn';
  button.title = '置顶阅读窗口 (Ctrl+T)';
  button.setAttribute('aria-label', '置顶阅读窗口');
  button.setAttribute('aria-pressed', 'false');
  button.innerHTML = '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M9 3h6l-1 6 3 3v2H7v-2l3-3-1-6z"/><path d="M12 14v7"/></svg>';
  toolbar.appendChild(button);

  const update = pinned => {
    button.classList.toggle('pinned', !!pinned);
    button.setAttribute('aria-pressed', pinned ? 'true' : 'false');
    button.title = pinned ? '取消置顶阅读窗口 (Ctrl+T)' : '置顶阅读窗口 (Ctrl+T)';
  };

  button.addEventListener('click', async () => {
    try {
      const pinned = await ipcRenderer.invoke('reader:toggle-pin');
      update(pinned);
    } catch (err) {
      console.error('切换置顶失败', err);
    }
  });
  ipcRenderer.on('reader:pin-state', (event, pinned) => update(!!pinned));
  ipcRenderer.invoke('reader:get-pin').then(pinned => update(!!pinned)).catch(() => {});
}

if (document.readyState === 'loading') {
  document.addEventListener('DOMContentLoaded', injectPinButton, { once: true });
} else {
  injectPinButton();
}

contextBridge.exposeInMainWorld('FloatReadNative', {
  onProgress: data => {
    try { ipcRenderer.send('reader:progress', fileId, String(data || '')); } catch (err) {}
  },
  onError: message => {
    try { ipcRenderer.send('reader:error', fileId, String(message || '')); } catch (err) {}
  },
  openNotes: () => {
    toggleNotes().catch(err => console.error('openNotes', err));
  },
  getAnnotations: () => {
    try {
      return String(ipcRenderer.sendSync('reader:annotations:get', fileId) || '[]');
    } catch (err) {
      return '[]';
    }
  },
  saveAnnotations: json => {
    try {
      ipcRenderer.send('reader:annotations:save', fileId, String(json || '[]'));
    } catch (err) {}
  },
});
