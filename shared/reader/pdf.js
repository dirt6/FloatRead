/* 浮读 · PDF 查看器（基于 pdf.js PDFViewer 组件） */
import * as pdfjsLib from './vendor/pdfjs/build/pdf.min.mjs';
import { installInputFocusBridge } from './focus.js';
import { initAnnotations, refreshAnnotations } from './annotations.js';

window.pdfjsLib = pdfjsLib;
pdfjsLib.GlobalWorkerOptions.workerSrc = new URL('./vendor/pdfjs/build/pdf.worker.min.mjs', import.meta.url).href;

const viewerModule = await import('./vendor/pdfjs/web/pdf_viewer.mjs');
const { PDFViewer, EventBus, PDFLinkService, PDFFindController, FindState } = viewerModule;

const $ = id => document.getElementById(id);
const params = new URLSearchParams(location.search);
const fileUrl = params.get('file') || '';
const hashParams = new URLSearchParams(location.hash.replace(/^#/, ''));
const initialPage = parseInt(hashParams.get('page') || '0', 10) || 1;

const loading = $('loading');
const errorBox = $('error');
const errorText = $('pdfErrorText');
const container = $('viewerContainer');
const viewerEl = $('viewer');
const pageInput = $('pdfPage');
const pagesLabel = $('pdfPages');
const zoomLabel = $('pdfZoom');
const searchbar = $('pdfSearchbar');
const searchInput = $('pdfSearchInput');
const searchCount = $('pdfSearchCount');

let viewer = null;
let eventBus = null;
let linkService = null;
let findController = null;
let ready = false;
let reportTimer = null;
let pagesCount = 0;
let searchTimer = null;
let lastQuery = '';

function native(method, ...args) {
  try {
    const bridge = window.FloatReadNative;
    if (bridge && typeof bridge[method] === 'function') return bridge[method](...args);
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

function reportProgress(force) {
  if (!ready || !viewer) return;
  if (!force) {
    if (reportTimer) return;
    reportTimer = setTimeout(() => {
      reportTimer = null;
      reportProgress(true);
    }, 700);
    return;
  }
  if (reportTimer) {
    clearTimeout(reportTimer);
    reportTimer = null;
  }
  native('onProgress', JSON.stringify({
    kind: 'pdf',
    page: viewer.currentPageNumber,
    pages: pagesCount,
    ts: Date.now(),
  }));
}

function flush() {
  if (ready) reportProgress(true);
}
window.__frFlush = flush;
window.addEventListener('pagehide', flush);
document.addEventListener('visibilitychange', () => {
  if (document.visibilityState === 'hidden') flush();
});

function updatePageUi(page) {
  const n = Math.max(1, Math.min(pagesCount || 1, page || 1));
  if (document.activeElement !== pageInput) pageInput.value = String(n);
  pageInput.max = String(pagesCount || 1);
}

function updateZoomUi(scale) {
  if (typeof scale !== 'number' || !isFinite(scale)) scale = viewer ? viewer.currentScale : 1;
  zoomLabel.textContent = Math.round(scale * 100) + '%';
}

function scrollToPage(page) {
  if (!viewer) return;
  const target = Math.max(1, Math.min(pagesCount || 1, page));
  viewer.currentPageNumber = target;
}

function dispatchFind(type, findPrevious) {
  if (!eventBus) return;
  eventBus.dispatch('find', {
    source: null,
    type,
    query: searchInput.value,
    caseSensitive: false,
    entireWord: false,
    highlightAll: true,
    findPrevious: !!findPrevious,
    matchDiacritics: false,
  });
}

function openSearch() {
  searchbar.hidden = false;
  searchInput.focus();
  searchInput.select();
  native('requestInputFocus');
  if (searchInput.value) {
    lastQuery = searchInput.value;
    dispatchFind('', false);
  }
}

function closeSearch() {
  searchbar.hidden = true;
  if (eventBus) eventBus.dispatch('findbarclose', { source: null });
  searchCount.textContent = '';
  lastQuery = '';
  searchInput.blur();
  native('releaseInputFocus');
}

function setupUi() {
  $('pdfPrev').addEventListener('click', () => scrollToPage(viewer.currentPageNumber - 1));
  $('pdfNext').addEventListener('click', () => scrollToPage(viewer.currentPageNumber + 1));
  pageInput.addEventListener('change', () => {
    const n = parseInt(pageInput.value, 10);
    if (!isNaN(n)) scrollToPage(n);
    else updatePageUi(viewer.currentPageNumber);
  });
  pageInput.addEventListener('keydown', e => {
    if (e.key === 'Enter') {
      e.preventDefault();
      pageInput.blur();
      const n = parseInt(pageInput.value, 10);
      if (!isNaN(n)) scrollToPage(n);
    }
  });
  $('pdfZoomOut').addEventListener('click', () => {
    if (viewer) viewer.currentScale = Math.max(0.2, viewer.currentScale * 0.9);
  });
  $('pdfZoomIn').addEventListener('click', () => {
    if (viewer) viewer.currentScale = Math.min(5, viewer.currentScale * 1.1);
  });
  $('pdfSearchBtn').addEventListener('click', () => {
    if (searchbar.hidden) openSearch();
    else closeSearch();
  });
  $('pdfNotesBtn').addEventListener('click', () => native('openNotes'));
  searchInput.addEventListener('input', () => {
    clearTimeout(searchTimer);
    searchTimer = setTimeout(() => {
      const q = searchInput.value;
      if (!q) {
        if (eventBus) eventBus.dispatch('findbarclose', { source: null });
        searchCount.textContent = '';
        lastQuery = '';
        return;
      }
      lastQuery = q;
      dispatchFind('', false);
    }, 240);
  });
  searchInput.addEventListener('keydown', e => {
    if (e.key === 'Enter') {
      e.preventDefault();
      if (lastQuery !== searchInput.value) {
        lastQuery = searchInput.value;
        dispatchFind('', false);
      } else {
        dispatchFind('again', e.shiftKey);
      }
    } else if (e.key === 'Escape') {
      closeSearch();
    }
  });
  $('pdfSearchNext').addEventListener('click', () => {
    if (lastQuery !== searchInput.value) {
      lastQuery = searchInput.value;
      dispatchFind('', false);
    } else {
      dispatchFind('again', false);
    }
  });
  $('pdfSearchPrev').addEventListener('click', () => {
    if (lastQuery !== searchInput.value) {
      lastQuery = searchInput.value;
      dispatchFind('', false);
    } else {
      dispatchFind('again', true);
    }
  });
  $('pdfSearchClose').addEventListener('click', closeSearch);
  window.addEventListener('keydown', e => {
    if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'f') {
      e.preventDefault();
      openSearch();
    } else if (e.key === 'Escape' && !searchbar.hidden) {
      closeSearch();
    }
  });
  $('pdfRetryBtn').addEventListener('click', () => location.reload());
}

async function init() {
  installInputFocusBridge();
  loading.hidden = false;
  errorBox.hidden = true;
  setupUi();
  try {
    if (!fileUrl) throw new Error('文件地址无效');
    eventBus = new EventBus();
    linkService = new PDFLinkService({ eventBus });
    findController = new PDFFindController({ eventBus, linkService });
    viewer = new PDFViewer({
      container,
      viewer: viewerEl,
      eventBus,
      linkService,
      findController,
    });
    linkService.setViewer(viewer);

    eventBus.on('pagesinit', () => {
      pagesCount = viewer.pagesCount;
      pagesLabel.textContent = String(pagesCount);
      pageInput.max = String(pagesCount);
      viewer.currentScaleValue = 'page-width';
      updateZoomUi(viewer.currentScale);
      const target = initialPage > 0 ? Math.min(initialPage, pagesCount) : 1;
      setTimeout(() => {
        if (target > 1) scrollToPage(target);
        updatePageUi(viewer.currentPageNumber);
        updateZoomUi(viewer.currentScale);
        loading.hidden = true;
        requestAnimationFrame(() => {
          ready = true;
          reportProgress(true);
        });
      }, 60);
      initAnnotations({ mode: 'pdf' });
      eventBus.on('pagerendered', () => refreshAnnotations());
      eventBus.on('scalechanging', () => refreshAnnotations());
    });

    eventBus.on('pagechanging', ({ pageNumber }) => {
      updatePageUi(pageNumber);
      if (ready) reportProgress(false);
    });

    eventBus.on('scalechanging', ({ scale }) => updateZoomUi(scale));

    eventBus.on('updatefindmatchescount', ({ matchesCount }) => {
      if (!matchesCount || !searchInput.value) return;
      if (matchesCount.total > 0) {
        searchCount.textContent = matchesCount.current + ' / ' + matchesCount.total;
      } else {
        searchCount.textContent = '无结果';
      }
    });

    eventBus.on('updatefindcontrolstate', ({ state, matchesCount }) => {
      if (!searchInput.value) return;
      if (state === FindState.NOT_FOUND) {
        searchCount.textContent = '无结果';
      } else if (matchesCount && matchesCount.total > 0) {
        searchCount.textContent = matchesCount.current + ' / ' + matchesCount.total;
      }
    });

    loading.hidden = false;
    const loadingTask = pdfjsLib.getDocument({
      url: fileUrl,
      cMapUrl: new URL('./vendor/pdfjs/cmaps/', location.href).href,
      cMapPacked: true,
      standardFontDataUrl: new URL('./vendor/pdfjs/standard_fonts/', location.href).href,
      imageResourcesPath: new URL('./vendor/pdfjs/web/images/', location.href).href,
    });
    const pdfDocument = await loadingTask.promise;
    viewer.setDocument(pdfDocument);
    linkService.setDocument(pdfDocument, null);
  } catch (err) {
    let message = (err && err.message) || String(err);
    if (err && err.name === 'PasswordException') message = '这个 PDF 有密码保护，暂不支持输入密码。';
    else if (err && err.name === 'InvalidPDFException') message = '文件可能已损坏，或不是 PDF 文件。';
    else if (err && err.name === 'MissingPDFException') message = '找不到 PDF 文件。';
    showError(message);
    native('onError', message);
  }
}

init();
