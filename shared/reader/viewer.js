/* 浮读 · 文档查看器（DOCX / XLSX / CSV / PPTX / EPUB / TXT / MD / 图片） */

import { installInputFocusBridge } from './focus.js';
import { initAnnotations, refreshAnnotations } from './annotations.js';

const $ = id => document.getElementById(id);
const content = $('content');
const scroll = $('scroll');
const loading = $('loading');
const loadingText = $('loadingText');
const errorBox = $('error');
const errorText = $('errorText');

const params = new URLSearchParams(location.search);
const fileUrl = params.get('file') || '';
const queryExt = (params.get('ext') || '').toLowerCase();
const ext = resolveExt();
const hashParams = new URLSearchParams(location.hash.replace(/^#/, ''));
const initialRatio = parseFloat(hashParams.get('p') || '0') || 0;
const initialSheet = parseInt(hashParams.get('sheet') || '0', 10) || 0;
const compact = params.get('compact') === '1';

let ready = false;
let reportTimer = null;
let zoom = 1;
let currentType = 'scroll';
let sheetNames = [];
let activeSheet = 0;
let zoomLabel = null;

function resolveExt() {
  if (queryExt) return queryExt;
  try {
    const base = decodeURIComponent(fileUrl.split('?')[0].split('/').pop() || '');
    const m = /\.([a-zA-Z0-9]+)$/.exec(base);
    return m ? m[1].toLowerCase() : '';
  } catch {
    return '';
  }
}

function native(method, ...args) {
  try {
    const bridge = window.FloatReadNative;
    if (bridge && typeof bridge[method] === 'function') {
      return bridge[method](...args);
    }
  } catch (err) {
    console.warn('native bridge', err);
  }
  return undefined;
}

function showError(message) {
  console.error(message);
  loading.hidden = true;
  errorText.textContent = String(message || '未知错误');
  errorBox.hidden = false;
}

function fail(err) {
  const message = err && err.message ? err.message : String(err);
  showError(message);
  native('onError', message);
}

window.addEventListener('error', e => {
  if (!errorBox.hidden) return;
  native('onError', e.message || 'script error');
});
window.addEventListener('unhandledrejection', e => {
  if (!errorBox.hidden) return;
  native('onError', (e.reason && e.reason.message) || String(e.reason || 'unhandled rejection'));
});

/* ---------------- 进度 ---------------- */

function scrollRatio() {
  const max = scroll.scrollHeight - scroll.clientHeight;
  if (max <= 0) return 0;
  return Math.min(1, Math.max(0, scroll.scrollTop / max));
}

function currentProgress() {
  const p = {
    kind: 'scroll',
    ratio: Number(scrollRatio().toFixed(4)),
    ts: Date.now(),
  };
  if (queryExt === 'xlsx' || queryExt === 'xls' || queryExt === 'csv' || queryExt === 'tsv' || queryExt === 'xlsm') {
    p.sheet = activeSheet;
  }
  return p;
}

function reportProgress(force) {
  if (!ready) return;
  if (!force) {
    if (reportTimer) return;
    reportTimer = setTimeout(() => {
      reportTimer = null;
      reportProgress(true);
    }, 600);
    return;
  }
  if (reportTimer) {
    clearTimeout(reportTimer);
    reportTimer = null;
  }
  native('onProgress', JSON.stringify(currentProgress()));
}

function flush() {
  if (ready) reportProgress(true);
}
window.__frFlush = flush;
window.addEventListener('pagehide', flush);
document.addEventListener('visibilitychange', () => {
  if (document.visibilityState === 'hidden') flush();
});
scroll.addEventListener('scroll', () => reportProgress(false), { passive: true });

function restorePosition() {
  if (initialRatio > 0) {
    const max = scroll.scrollHeight - scroll.clientHeight;
    if (max > 0) scroll.scrollTop = Math.round(max * initialRatio);
  }
  ready = true;
  reportProgress(true);
}

function settleThenRestore() {
  const pending = Array.from(content.querySelectorAll('img')).filter(img => !img.complete);
  const waitImages = pending.length
    ? Promise.race([
        Promise.all(pending.map(img => new Promise(resolve => {
          img.addEventListener('load', resolve, { once: true });
          img.addEventListener('error', resolve, { once: true });
        }))),
        new Promise(resolve => setTimeout(resolve, 2500)),
      ])
    : Promise.resolve();
  waitImages.then(() => new Promise(resolve => {
    requestAnimationFrame(() => requestAnimationFrame(resolve));
  })).then(() => {
    restorePosition();
  });
}

/* ---------------- 缩放 ---------------- */

function applyZoom(next) {
  const beforeRatio = scrollRatio();
  zoom = Math.min(2.6, Math.max(0.6, Math.round(next * 20) / 20));
  if (window.CSS && CSS.supports && CSS.supports('zoom', '1.2')) {
    content.style.zoom = String(zoom);
  } else {
    content.style.fontSize = (16 * zoom) + 'px';
  }
  if (zoomLabel) zoomLabel.textContent = Math.round(zoom * 100) + '%';
  requestAnimationFrame(() => {
    const max = scroll.scrollHeight - scroll.clientHeight;
    if (max > 0) scroll.scrollTop = Math.round(max * beforeRatio);
    reportProgress(false);
    refreshAnnotations();
  });
}

function bindZoom() {
  zoomLabel = $('zoomLabel');
  $('btnZoomOut').addEventListener('click', () => applyZoom(zoom - 0.1));
  $('btnZoomIn').addEventListener('click', () => applyZoom(zoom + 0.1));
}

/* ---------------- 笔记 ---------------- */

function bindNotes() {
  const btn = $('btnNotes');
  if (btn) btn.addEventListener('click', () => native('openNotes'));
}

/* ---------------- 搜索 ---------------- */

const searchbar = $('searchbar');
const searchInput = $('searchInput');
const searchCount = $('searchCount');

const search = {
  query: '',
  ranges: [],
  index: -1,
  timer: null,
  supportsHighlight: typeof Highlight !== 'undefined' && !!(window.CSS && CSS.highlights),
};

function clearHighlights() {
  if (search.supportsHighlight) {
    try {
      CSS.highlights.delete('fr-search');
      CSS.highlights.delete('fr-current');
    } catch {}
  }
}

function paintHighlights() {
  if (!search.supportsHighlight) return;
  try {
    CSS.highlights.delete('fr-search');
    CSS.highlights.delete('fr-current');
    if (!search.ranges.length) return;
    const current = search.index;
    const others = search.ranges.filter((_, i) => i !== current);
    if (others.length) CSS.highlights.set('fr-search', new Highlight(...others));
    if (current >= 0 && search.ranges[current]) {
      CSS.highlights.set('fr-current', new Highlight(search.ranges[current]));
    }
  } catch (err) {
    console.warn('highlight', err);
  }
}

function updateSearchCount() {
  const total = search.ranges.length;
  if (!search.query) {
    searchCount.textContent = '';
  } else if (!total) {
    searchCount.textContent = '无结果';
  } else {
    searchCount.textContent = (search.index + 1) + ' / ' + total;
  }
}

function scrollRangeIntoView(range) {
  if (!range) return;
  const rect = range.getBoundingClientRect();
  const box = scroll.getBoundingClientRect();
  if (rect.top < box.top + 54 || rect.bottom > box.bottom - 24) {
    scroll.scrollTop += rect.top - box.top - box.height * 0.32;
  }
}

function collectText() {
  const nodes = [];
  const starts = [];
  let text = '';
  const walker = document.createTreeWalker(content, NodeFilter.SHOW_TEXT, {
    acceptNode(node) {
      if (!node.nodeValue) return NodeFilter.FILTER_REJECT;
      const parent = node.parentElement;
      if (parent && parent.closest('.no-search, .sheet-tabs, script, style')) return NodeFilter.FILTER_REJECT;
      return NodeFilter.FILTER_ACCEPT;
    },
  });
  let node;
  while ((node = walker.nextNode())) {
    starts.push(text.length);
    nodes.push(node);
    text += node.nodeValue;
  }
  return { nodes, starts, text };
}

function locatePosition(starts, nodes, position) {
  let lo = 0;
  let hi = starts.length - 1;
  while (lo < hi) {
    const mid = (lo + hi + 1) >> 1;
    if (starts[mid] <= position) lo = mid;
    else hi = mid - 1;
  }
  return lo;
}

function runSearch(query) {
  clearHighlights();
  search.query = query;
  search.ranges = [];
  search.index = -1;
  if (!query) {
    updateSearchCount();
    return;
  }
  const { nodes, starts, text } = collectText();
  const haystack = text.toLowerCase();
  const needle = query.toLowerCase();
  const matches = [];
  let from = 0;
  const MAX = 5000;
  while (matches.length < MAX) {
    const pos = haystack.indexOf(needle, from);
    if (pos < 0) break;
    matches.push({ start: pos, end: pos + needle.length });
    from = pos + Math.max(1, needle.length);
  }
  for (const match of matches) {
    try {
      const si = locatePosition(starts, nodes, match.start);
      const ei = locatePosition(starts, nodes, match.end - 1);
      const range = document.createRange();
      range.setStart(nodes[si], match.start - starts[si]);
      range.setEnd(nodes[ei], match.end - starts[ei]);
      search.ranges.push(range);
    } catch (err) {
      console.warn('range', err);
    }
  }
  if (search.ranges.length) {
    search.index = 0;
    paintHighlights();
    scrollRangeIntoView(search.ranges[0]);
  }
  updateSearchCount();
}

function moveSearch(delta) {
  if (!search.ranges.length) return;
  search.index = (search.index + delta + search.ranges.length) % search.ranges.length;
  paintHighlights();
  scrollRangeIntoView(search.ranges[search.index]);
  updateSearchCount();
}

function openSearch() {
  searchbar.hidden = false;
  searchInput.focus();
  searchInput.select();
  native('requestInputFocus');
  if (searchInput.value) runSearch(searchInput.value);
}

function closeSearch() {
  searchbar.hidden = true;
  clearHighlights();
  search.query = '';
  search.ranges = [];
  search.index = -1;
  updateSearchCount();
  searchInput.blur();
  native('releaseInputFocus');
}

function bindSearch() {
  $('btnSearch').addEventListener('click', () => {
    if (searchbar.hidden) openSearch();
    else closeSearch();
  });
  searchInput.addEventListener('input', () => {
    clearTimeout(search.timer);
    search.timer = setTimeout(() => runSearch(searchInput.value), 220);
  });
  searchInput.addEventListener('keydown', e => {
    if (e.key === 'Enter') {
      e.preventDefault();
      if (search.query !== searchInput.value) runSearch(searchInput.value);
      else moveSearch(e.shiftKey ? -1 : 1);
    } else if (e.key === 'Escape') {
      closeSearch();
    }
  });
  $('searchNext').addEventListener('click', () => moveSearch(1));
  $('searchPrev').addEventListener('click', () => moveSearch(-1));
  $('searchClose').addEventListener('click', closeSearch);
  window.addEventListener('keydown', e => {
    if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'f') {
      e.preventDefault();
      openSearch();
    } else if (e.key === 'Escape' && !searchbar.hidden) {
      closeSearch();
    }
  });
}

/* ---------------- 帮助函数 ---------------- */

function readTextSmart(buffer) {
  const bytes = new Uint8Array(buffer);
  if (bytes.length >= 3 && bytes[0] === 0xef && bytes[1] === 0xbb && bytes[2] === 0xbf) {
    return new TextDecoder('utf-8').decode(bytes.subarray(3));
  }
  if (bytes.length >= 2 && bytes[0] === 0xff && bytes[1] === 0xfe) {
    return new TextDecoder('utf-16le').decode(bytes.subarray(2));
  }
  if (bytes.length >= 2 && bytes[0] === 0xfe && bytes[1] === 0xff) {
    return new TextDecoder('utf-16be').decode(bytes.subarray(2));
  }
  try {
    return new TextDecoder('utf-8', { fatal: true }).decode(bytes);
  } catch {
    try {
      return new TextDecoder('gb18030').decode(bytes);
    } catch {
      return new TextDecoder('utf-8').decode(bytes);
    }
  }
}

function resolvePath(baseDir, href) {
  const clean = String(href || '').split('#')[0].split('?')[0];
  let decoded = clean;
  try { decoded = decodeURIComponent(clean); } catch {}
  const combined = (baseDir || '') + decoded;
  const parts = combined.replace(/\\/g, '/').split('/');
  const out = [];
  for (const part of parts) {
    if (!part || part === '.') continue;
    if (part === '..') out.pop();
    else out.push(part);
  }
  return out.join('/');
}

function dirname(path) {
  const i = path.lastIndexOf('/');
  return i >= 0 ? path.slice(0, i + 1) : '';
}

function mimeFromName(name) {
  const extension = (name.split('.').pop() || '').toLowerCase();
  const map = {
    png: 'image/png', jpg: 'image/jpeg', jpeg: 'image/jpeg', gif: 'image/gif',
    webp: 'image/webp', bmp: 'image/bmp', svg: 'image/svg+xml', ico: 'image/x-icon',
    ttf: 'font/ttf', otf: 'font/otf', woff: 'font/woff', woff2: 'font/woff2',
    css: 'text/css', html: 'application/xhtml+xml', xhtml: 'application/xhtml+xml',
    js: 'text/javascript', mp3: 'audio/mpeg', mp4: 'video/mp4',
  };
  return map[extension] || 'application/octet-stream';
}

function appendTextBlock(text, className) {
  const div = document.createElement('div');
  div.className = className;
  div.textContent = text;
  content.innerHTML = '';
  content.appendChild(div);
}

/* ---------------- 各类文件渲染 ---------------- */

async function renderDocx() {
  const buffer = await fetch(fileUrl).then(r => r.arrayBuffer());
  const convertOptions = mammoth.images && mammoth.images.imgElement
    ? {
        convertImage: mammoth.images.imgElement(async image => {
          const base64 = await image.read('base64');
          return { src: 'data:' + (image.contentType || 'image/png') + ';base64,' + base64 };
        }),
      }
    : {};
  const result = await mammoth.convertToHtml({ arrayBuffer: buffer }, convertOptions);
  const div = document.createElement('div');
  div.className = 'doc-word';
  div.innerHTML = result.value || '';
  content.innerHTML = '';
  content.appendChild(div);
  if (!result.value) throw new Error('这个 Word 文档没有可显示的内容');
}

async function renderTextDocument() {
  const buffer = await fetch(fileUrl).then(r => r.arrayBuffer());
  let text = readTextSmart(buffer);
  const extLower = ext;
  if (extLower === 'json') {
    try { text = JSON.stringify(JSON.parse(text), null, 2); } catch {}
  }
  if (extLower === 'md' || extLower === 'markdown') {
    content.innerHTML = '';
    const div = document.createElement('div');
    div.className = 'doc-markdown';
    div.innerHTML = window.marked && window.marked.parse ? window.marked.parse(text) : text;
    content.appendChild(div);
  } else {
    const codeLike = /^(json|xml|yaml|yml|ini|conf|log|html|htm|css|js|ts|jsx|tsx|py|java|kt|kts|c|cpp|h|hpp|cs|go|rs|rb|php|sh|bat|sql|toml)$/.test(extLower);
    appendTextBlock(text, codeLike ? 'doc-code' : 'doc-text');
  }
}

async function renderSheet() {
  const buffer = await fetch(fileUrl).then(r => r.arrayBuffer());
  let workbook;
  if (ext === 'csv' || ext === 'tsv') {
    const text = readTextSmart(buffer);
    workbook = XLSX.read(text, { type: 'string' });
  } else {
    workbook = XLSX.read(new Uint8Array(buffer), { type: 'array' });
  }
  sheetNames = (workbook.SheetNames || []).slice();
  if (!sheetNames.length) throw new Error('这个表格里没有工作表');
  activeSheet = Math.min(Math.max(initialSheet, 0), sheetNames.length - 1);

  content.innerHTML = '';
  const tabs = document.createElement('div');
  tabs.className = 'sheet-tabs no-search';
  const tableWrap = document.createElement('div');
  tableWrap.className = 'sheet-table';
  content.appendChild(tabs);
  content.appendChild(tableWrap);

  const showSheet = index => {
    activeSheet = index;
    tabs.querySelectorAll('button').forEach((b, i) => b.classList.toggle('active', i === index));
    const ws = workbook.Sheets[sheetNames[index]];
    const html = XLSX.utils.sheet_to_html(ws, { editable: false });
    const doc = new DOMParser().parseFromString(html, 'text/html');
    const table = doc.querySelector('table');
    tableWrap.innerHTML = '';
    if (table) {
      table.classList.add('xlsx-table');
      tableWrap.appendChild(document.importNode(table, true));
    } else {
      tableWrap.textContent = '（空工作表）';
    }
    if (ready) {
      scroll.scrollTop = 0;
      reportProgress(true);
    }
    refreshAnnotations({ contentChanged: true });
  };

  sheetNames.forEach((name, index) => {
    const btn = document.createElement('button');
    btn.type = 'button';
    btn.textContent = name || ('Sheet' + (index + 1));
    btn.addEventListener('click', () => {
      if (!searchbar.hidden) closeSearch();
      showSheet(index);
    });
    tabs.appendChild(btn);
  });
  showSheet(activeSheet);
}

async function normalizePptx(buffer) {
  if (!window.JSZip) return buffer;
  try {
    const zip = await JSZip.loadAsync(buffer);
    const contentTypes = zip.file('[Content_Types].xml');
    if (!contentTypes) return buffer;
    let xml = await contentTypes.async('string');
    let changed = false;
    xml = xml.replace(/<Override\b[^>]*\/>/g, tag => {
      const part = /PartName\s*=\s*["']([^"']+)["']/.exec(tag);
      if (!part) return tag;
      const path = part[1].replace(/^\//, '');
      if (!zip.file(path)) {
        changed = true;
        return '';
      }
      return tag;
    });
    if (!changed) return buffer;
    zip.file('[Content_Types].xml', xml);
    return await zip.generateAsync({ type: 'arraybuffer' });
  } catch (err) {
    console.warn('pptx normalize', err);
    return buffer;
  }
}

async function renderPptxFallback(buffer) {
  if (!window.JSZip) throw new Error('PPT 预览组件未加载');
  const zip = await JSZip.loadAsync(buffer);
  const parts = Object.keys(zip.files)
    .filter(name => /^ppt\/slides\/slide\d+\.xml$/i.test(name))
    .sort((a, b) => {
      const na = parseInt((a.match(/slide(\d+)\.xml$/) || [0, 0])[1], 10);
      const nb = parseInt((b.match(/slide(\d+)\.xml$/) || [0, 0])[1], 10);
      return na - nb;
    });
  if (!parts.length) throw new Error('这个 PPTX 里没有可显示的幻灯片');
  const root = document.createElement('div');
  root.className = 'doc-pptx-text';
  const hint = document.createElement('div');
  hint.className = 'pptx-fallback-hint';
  hint.textContent = '这份幻灯片的版式较复杂，已按纯文本方式显示。';
  root.appendChild(hint);
  for (let i = 0; i < parts.length; i++) {
    const xml = await zip.file(parts[i]).async('string');
    const lines = [];
    try {
      const doc = new DOMParser().parseFromString(xml, 'application/xml');
      const nodes = Array.from(doc.getElementsByTagNameNS('*', 't'));
      for (const node of nodes) {
        const text = (node.textContent || '').trim();
        if (text) lines.push(text);
      }
    } catch {}
    const section = document.createElement('section');
    section.className = 'pptx-fallback-slide';
    const heading = document.createElement('h3');
    heading.textContent = '幻灯片 ' + (i + 1);
    section.appendChild(heading);
    if (lines.length) {
      for (const line of lines) {
        const p = document.createElement('p');
        p.textContent = line;
        section.appendChild(p);
      }
    } else {
      const p = document.createElement('p');
      p.className = 'muted';
      p.textContent = '（这一页没有可提取的文字）';
      section.appendChild(p);
    }
    root.appendChild(section);
  }
  content.innerHTML = '';
  content.appendChild(root);
}

async function renderPptx() {
  if (!window.PptxPreview || !window.PptxPreview.init) throw new Error('PPT 预览组件未加载');
  const buffer = await fetch(fileUrl).then(r => r.arrayBuffer());
  const normalized = await normalizePptx(buffer);
  content.innerHTML = '';
  const style = getComputedStyle(content);
  const avail = Math.floor(content.clientWidth - parseFloat(style.paddingLeft) - parseFloat(style.paddingRight));
  const width = Math.max(240, Math.min(960, avail || 720));
  const wrap = document.createElement('div');
  wrap.className = 'pptx-wrap';
  content.appendChild(wrap);
  let previewer = null;
  try {
    previewer = window.PptxPreview.init(wrap, { width });
    await previewer.preview(normalized);
  } catch (err) {
    console.warn('pptx preview', err);
  }
  await new Promise(resolve => setTimeout(resolve, 80));
  if (!previewer || !previewer.slideCount || !previewer.wrapper || !previewer.wrapper.children.length) {
    await renderPptxFallback(buffer);
  }
}

async function renderEpub() {
  if (!window.JSZip) throw new Error('EPUB 组件未加载');
  const buffer = await fetch(fileUrl).then(r => r.arrayBuffer());
  const zip = await JSZip.loadAsync(buffer);
  const containerFile = zip.file('META-INF/container.xml');
  if (!containerFile) throw new Error('不是有效的 EPUB 文件');
  const containerText = await containerFile.async('string');
  const rootMatch = /full-path\s*=\s*["']([^"']+)["']/i.exec(containerText);
  if (!rootMatch) throw new Error('找不到 EPUB 内容清单');
  const opfPath = resolvePath('', rootMatch[1]);
  const opfFile = zip.file(opfPath);
  if (!opfFile) throw new Error('找不到 EPUB 内容清单');
  const opfText = await opfFile.async('string');
  const opf = new DOMParser().parseFromString(opfText, 'text/html');
  const baseDir = dirname(opfPath);

  const manifest = {};
  opf.querySelectorAll('manifest item').forEach(item => {
    const id = item.getAttribute('id');
    const href = item.getAttribute('href');
    if (id && href) manifest[id] = { href, media: item.getAttribute('media-type') || '' };
  });
  const spine = [];
  opf.querySelectorAll('spine itemref').forEach(ref => {
    const item = manifest[ref.getAttribute('idref')];
    if (item) spine.push(item);
  });
  if (!spine.length) throw new Error('这个 EPUB 没有可读的章节');

  let title = '';
  const titleNode = opf.querySelector('metadata title');
  if (titleNode) title = (titleNode.textContent || '').trim();

  const root = document.createElement('div');
  root.className = 'doc-epub';
  if (title) {
    const h1 = document.createElement('h1');
    h1.textContent = title;
    root.appendChild(h1);
  }

  for (const item of spine) {
    if (item.media && !/html|xml/i.test(item.media)) continue;
    const chapterPath = resolvePath(baseDir, item.href);
    const chapterFile = zip.file(chapterPath) || zip.file(decodeURIComponent(chapterPath));
    if (!chapterFile) continue;
    let html = await chapterFile.async('string');
    const doc = new DOMParser().parseFromString(html, 'text/html');
    const body = doc.body;
    if (!body) continue;

    body.querySelectorAll('script, style, link, iframe, object, embed, form').forEach(el => el.remove());
    body.querySelectorAll('*').forEach(el => {
      for (const attr of Array.from(el.attributes)) {
        if (/^on/i.test(attr.name)) el.removeAttribute(attr.name);
        if ((attr.name === 'href' || attr.name === 'src') && /^\s*javascript:/i.test(attr.value)) {
          el.removeAttribute(attr.name);
        }
      }
    });
    body.querySelectorAll('a').forEach(a => a.removeAttribute('href'));

    const imageNodes = Array.from(body.querySelectorAll('img, image'));
    for (const node of imageNodes) {
      const isImage = node.tagName.toLowerCase() === 'image';
      let src = isImage
        ? (node.getAttribute('xlink:href') || node.getAttribute('href'))
        : node.getAttribute('src');
      if (!src) continue;
      const resourcePath = resolvePath(dirname(chapterPath), src);
      const resource = zip.file(resourcePath) || zip.file(decodeURIComponent(resourcePath));
      if (!resource) continue;
      try {
        const blob = await resource.async('blob');
        const url = URL.createObjectURL(new Blob([blob], { type: mimeFromName(resourcePath) }));
        if (isImage) {
          if (node.hasAttribute('xlink:href')) node.setAttribute('xlink:href', url);
          else node.setAttribute('href', url);
        } else {
          node.setAttribute('src', url);
        }
      } catch (err) {
        console.warn('epub image', err);
      }
    }

    const section = document.createElement('section');
    section.className = 'epub-chapter';
    section.innerHTML = body.innerHTML;
    root.appendChild(section);
  }

  if (!root.querySelector('.epub-chapter')) throw new Error('这个 EPUB 没有可显示的章节');
  content.innerHTML = '';
  content.appendChild(root);
}

async function renderImage() {
  const wrap = document.createElement('div');
  wrap.className = 'image-wrap';
  const img = document.createElement('img');
  img.className = 'doc-image';
  img.alt = '';
  const loaded = new Promise(resolve => {
    img.addEventListener('load', resolve, { once: true });
    img.addEventListener('error', resolve, { once: true });
  });
  img.src = fileUrl;
  wrap.appendChild(img);
  const caption = document.createElement('div');
  caption.className = 'image-caption';
  try {
    caption.textContent = decodeURIComponent(fileUrl.split('?')[0].split('/').pop() || '');
  } catch {}
  content.innerHTML = '';
  content.appendChild(wrap);
  content.appendChild(caption);
  await loaded;
  if (!img.naturalWidth) throw new Error('图片加载失败');
}

/* ---------------- 调度 ---------------- */

async function renderForExt() {
  if (!fileUrl) throw new Error('文件地址无效');
  currentType = 'scroll';
  if (ext === 'pdf') {
    throw new Error('请用 PDF 查看页打开此文件');
  }
  if (ext === 'docx') {
    await renderDocx();
  } else if (ext === 'doc' || ext === 'wps') {
    throw new Error('暂不支持旧版 .' + ext + ' 格式。另存为 .docx 后即可阅读。');
  } else if (ext === 'xlsx' || ext === 'xls' || ext === 'xlsm' || ext === 'csv' || ext === 'tsv') {
    await renderSheet();
  } else if (ext === 'pptx') {
    await renderPptx();
  } else if (ext === 'ppt' || ext === 'dps') {
    throw new Error('暂不支持旧版 .' + ext + ' 格式。另存为 .pptx 后即可阅读。');
  } else if (ext === 'epub') {
    await renderEpub();
  } else if (ext === 'txt') {
    await renderTextDocument();
  } else if (ext === 'md' || ext === 'markdown') {
    await renderTextDocument();
  } else if (/^(png|jpe?g|gif|webp|bmp|svg|ico)$/.test(ext)) {
    await renderImage();
  } else if (/^(json|xml|yaml|yml|ini|conf|log|html|htm|css|js|ts|jsx|tsx|py|java|kt|kts|c|cpp|h|hpp|cs|go|rs|rb|php|sh|bat|sql|toml)$/.test(ext)) {
    await renderTextDocument();
  } else {
    throw new Error('暂不支持 .' + (ext || '未知') + ' 文件。当前支持 PDF、DOCX、XLSX/XLS/CSV、PPTX、EPUB、TXT/Markdown、图片和常见文本文件。');
  }
}

async function init() {
  loading.hidden = false;
  errorBox.hidden = true;
  installInputFocusBridge();
  bindZoom();
  bindNotes();
  bindSearch();
  $('retryBtn').addEventListener('click', () => location.reload());
  try {
    await renderForExt();
    loading.hidden = true;
    settleThenRestore();
    initAnnotations({
      mode: 'text',
      root: content,
      getContext: () => {
        const isSheet = /^(xlsx|xls|xlsm|csv|tsv)$/.test(ext);
        return isSheet ? { sheet: activeSheet } : null;
      },
    });
  } catch (err) {
    fail(err);
  }
}

init();
