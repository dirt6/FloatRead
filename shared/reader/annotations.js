/* 浮读 · 文本批注气泡
 *
 * 每条批注：
 *   { id, quote, note, anchor, createdAt, updatedAt }
 * anchor：
 *   - HTML 类文档：{ kind:'text', startPath, endPath, startOffset, endOffset, quote, sheet? }
 *   - PDF：{ kind:'pdf', page, x, y, quote }
 *
 * 气泡不写进正文 DOM，而是挂在固定覆盖层，位置根据当前页面布局实时计算。
 */

const BUBBLE_ICON = '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"><path d="M5 5.5h14a1.5 1.5 0 0 1 1.5 1.5v8a1.5 1.5 0 0 1-1.5 1.5h-6.5L8 20v-3.5H5A1.5 1.5 0 0 1 3.5 15V7A1.5 1.5 0 0 1 5 5.5z"/></svg>';

let current = null;

export function initAnnotations(options = {}) {
  if (current) {
    try { current.destroy(); } catch {}
    current = null;
  }
  current = createInstance(options);
}

/** 页面内容/尺寸变化后调用；contentChanged 表示 DOM 文本被替换（例如切工作表）。 */
export function refreshAnnotations({ contentChanged = false } = {}) {
  if (current) current.refresh(!!contentChanged);
}

function createInstance(options) {
  const mode = options.mode === 'pdf' ? 'pdf' : 'text';
  const root = options.root || null;
  const getContext = typeof options.getContext === 'function' ? options.getContext : () => null;
  const scrollEl = document.getElementById(mode === 'pdf' ? 'viewerContainer' : 'scroll');
  const bridge = window.FloatReadNative;

  let annotations = [];
  let selectionDraft = null;
  let selectionTimer = 0;
  let composerData = null;
  let popoverState = null;
  let hoverHideTimer = 0;
  let positionRaf = 0;
  let disposed = false;

  /* ---------------- UI ---------------- */

  const layer = document.createElement('div');
  layer.className = 'fr-annot-layer';
  layer.setAttribute('aria-live', 'polite');

  const bubblesEl = document.createElement('div');
  bubblesEl.className = 'fr-annot-bubbles';
  layer.appendChild(bubblesEl);

  const pill = document.createElement('button');
  pill.type = 'button';
  pill.className = 'fr-annot-pill';
  pill.textContent = '添加批注';
  pill.hidden = true;
  layer.appendChild(pill);

  const popover = document.createElement('div');
  popover.className = 'fr-annot-popover';
  popover.hidden = true;
  const popoverNote = document.createElement('div');
  popoverNote.className = 'fr-annot-popover-note';
  popover.appendChild(popoverNote);
  const popoverActions = document.createElement('div');
  popoverActions.className = 'fr-annot-popover-actions';
  const editBtn = document.createElement('button');
  editBtn.type = 'button';
  editBtn.textContent = '编辑';
  const deleteBtn = document.createElement('button');
  deleteBtn.type = 'button';
  deleteBtn.textContent = '删除';
  const closeBtn = document.createElement('button');
  closeBtn.type = 'button';
  closeBtn.textContent = '关闭';
  popoverActions.append(editBtn, deleteBtn, closeBtn);
  popover.appendChild(popoverActions);
  layer.appendChild(popover);

  const composer = document.createElement('div');
  composer.className = 'fr-annot-composer';
  composer.hidden = true;
  const composerHead = document.createElement('div');
  composerHead.className = 'fr-annot-composer-head';
  const composerTitle = document.createElement('div');
  composerTitle.className = 'fr-annot-composer-title';
  composerHead.appendChild(composerTitle);
  const composerQuote = document.createElement('div');
  composerQuote.className = 'fr-annot-composer-quote';
  const composerError = document.createElement('div');
  composerError.className = 'fr-annot-composer-error';
  composerError.hidden = true;
  const composerText = document.createElement('textarea');
  composerText.className = 'fr-annot-composer-text';
  composerText.placeholder = '写下这条批注…';
  composerText.spellcheck = false;
  const composerActions = document.createElement('div');
  composerActions.className = 'fr-annot-composer-actions';
  const cancelBtn = document.createElement('button');
  cancelBtn.type = 'button';
  cancelBtn.textContent = '取消';
  const saveBtn = document.createElement('button');
  saveBtn.type = 'button';
  saveBtn.className = 'primary';
  saveBtn.textContent = '保存';
  composerActions.append(cancelBtn, saveBtn);
  composer.append(composerHead, composerQuote, composerError, composerText, composerActions);
  layer.appendChild(composer);

  document.body.appendChild(layer);

  /* ---------------- 数据 ---------------- */

  function readAnnotations() {
    try {
      if (bridge && typeof bridge.getAnnotations === 'function') {
        const raw = bridge.getAnnotations();
        if (typeof raw === 'string' && raw.trim()) {
          const parsed = JSON.parse(raw);
          if (Array.isArray(parsed)) {
            return parsed.filter(item => item && typeof item === 'object' && typeof item.id === 'string');
          }
        }
      }
    } catch (err) {
      console.warn('加载批注失败', err);
    }
    return [];
  }

  function persist() {
    try {
      if (bridge && typeof bridge.saveAnnotations === 'function') {
        bridge.saveAnnotations(JSON.stringify(annotations));
      }
    } catch (err) {
      console.warn('保存批注失败', err);
    }
  }

  function findAnnotation(id) {
    return annotations.find(item => item.id === id) || null;
  }

  function newId() {
    try {
      if (window.crypto && typeof window.crypto.randomUUID === 'function') return window.crypto.randomUUID();
    } catch (_) {}
    return 'a-' + Date.now().toString(36) + '-' + Math.random().toString(36).slice(2, 10);
  }

  function clearDomSelection() {
    try {
      const sel = window.getSelection();
      if (sel) sel.removeAllRanges();
    } catch (_) {}
  }

  /* ---------------- 位置和锚点 ---------------- */

  function clamp(value, lo, hi) {
    return Math.min(hi, Math.max(lo, value));
  }

  function firstRect(range) {
    if (!range) return null;
    try {
      const rects = Array.from(range.getClientRects()).filter(rect => rect.width > 1 && rect.height > 1);
      if (rects.length) return rects[0];
      const rect = range.getBoundingClientRect();
      return rect && rect.width > 1 && rect.height > 1 ? rect : null;
    } catch (_) {
      return null;
    }
  }

  function pathFromRoot(node) {
    if (!root) return null;
    const path = [];
    let cursor = node;
    while (cursor && cursor !== root) {
      const parent = cursor.parentNode;
      if (!parent) return null;
      const index = Array.prototype.indexOf.call(parent.childNodes, cursor);
      if (index < 0) return null;
      path.unshift(index);
      cursor = parent;
    }
    return cursor === root ? path : null;
  }

  function nodeAtPath(path) {
    if (!root || !Array.isArray(path)) return null;
    let node = root;
    for (const index of path) {
      if (!node || !node.childNodes || index < 0 || index >= node.childNodes.length) return null;
      node = node.childNodes[index];
    }
    return node;
  }

  function rangeFromPath(anchor) {
    try {
      const start = nodeAtPath(anchor.startPath);
      const end = nodeAtPath(anchor.endPath);
      if (!start || !end) return null;
      const range = document.createRange();
      range.setStart(start, Number(anchor.startOffset) || 0);
      range.setEnd(end, Number(anchor.endOffset) || 0);
      return range;
    } catch (_) {
      return null;
    }
  }

  function allTextNodes() {
    if (!root) return [];
    const nodes = [];
    const walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT);
    let node;
    while ((node = walker.nextNode())) {
      if (node.nodeValue) nodes.push(node);
    }
    return nodes;
  }

  function rangeByQuote(quote) {
    if (!quote) return null;
    const nodes = allTextNodes();
    let text = '';
    const starts = [];
    for (const node of nodes) {
      starts.push(text.length);
      text += node.nodeValue;
    }
    const pos = text.indexOf(quote);
    if (pos < 0) return null;
    const locate = absolute => {
      if (!nodes.length) return null;
      let lo = 0;
      let hi = starts.length - 1;
      while (lo < hi) {
        const mid = (lo + hi + 1) >> 1;
        if (starts[mid] <= absolute) lo = mid;
        else hi = mid - 1;
      }
      return { node: nodes[lo], offset: absolute - starts[lo] };
    };
    const start = locate(pos);
    const end = locate(pos + quote.length);
    if (!start || !end) return null;
    try {
      const range = document.createRange();
      range.setStart(start.node, clamp(start.offset, 0, start.node.nodeValue.length));
      range.setEnd(end.node, clamp(end.offset, 0, end.node.nodeValue.length));
      return range;
    } catch (_) {
      return null;
    }
  }

  function contextMatches(anchor) {
    if (!anchor || anchor.kind !== 'text') return true;
    if (anchor.sheet == null) return true;
    try {
      const context = getContext();
      return !!(context && Number.isFinite(Number(context.sheet)) && Number(context.sheet) === Number(anchor.sheet));
    } catch (_) {
      return false;
    }
  }

  function resolveTextRange(anchor) {
    if (!root || !contextMatches(anchor)) return null;
    const direct = rangeFromPath(anchor);
    if (direct) {
      try {
        if (direct.toString() === anchor.quote) return direct;
      } catch (_) {}
    }
    return rangeByQuote(anchor.quote);
  }

  function resolveAnchorRect(anchor) {
    if (!anchor) return null;
    if (anchor.kind === 'pdf') {
      const page = Number(anchor.page);
      if (!Number.isFinite(page) || page < 1) return null;
      const pageEl = document.querySelector('.pdfViewer .page[data-page-number="' + page + '"]')
        || document.querySelector('.page[data-page-number="' + page + '"]');
      if (!pageEl) return null;
      const pageRect = pageEl.getBoundingClientRect();
      if (pageRect.width < 2 || pageRect.height < 2) return null;
      const x = pageRect.left + clamp(Number(anchor.x) || 0, 0, 1) * pageRect.width;
      const y = pageRect.top + clamp(Number(anchor.y) || 0, 0, 1) * pageRect.height;
      return {
        left: x,
        right: x,
        top: y,
        bottom: y,
        width: 0,
        height: 0,
      };
    }
    if (anchor.kind === 'text') {
      const range = resolveTextRange(anchor);
      return firstRect(range);
    }
    return null;
  }

  function isRectVisible(rect) {
    if (!rect) return false;
    const box = scrollEl ? scrollEl.getBoundingClientRect() : {
      left: 0, right: window.innerWidth, top: 0, bottom: window.innerHeight,
    };
    if (rect.bottom < box.top || rect.top > box.bottom) return false;
    if (rect.right < box.left || rect.left > box.right) return false;
    return rect.bottom > 0 && rect.top < window.innerHeight && rect.right > 0 && rect.left < window.innerWidth;
  }

  function currentSelectionTarget() {
    const sel = window.getSelection();
    if (!sel || sel.rangeCount === 0 || sel.isCollapsed) return null;
    const range = sel.getRangeAt(0);
    const quote = range.toString();
    if (!quote || !quote.trim()) return null;

    if (mode === 'pdf') {
      const startNode = range.startContainer;
      const endNode = range.endContainer;
      const startEl = startNode.nodeType === 1 ? startNode : startNode.parentElement;
      const endEl = endNode.nodeType === 1 ? endNode : endNode.parentElement;
      if (!startEl || !startEl.closest || !startEl.closest('.textLayer')) return null;
      if (!endEl || !endEl.closest || !endEl.closest('.textLayer')) return null;
      const rect = firstRect(range);
      if (!rect) return null;
      let pageEl = startEl.closest('.page');
      if (!pageEl) {
        const atPoint = document.elementFromPoint(rect.left + rect.width / 2, rect.top + rect.height / 2);
        pageEl = atPoint ? atPoint.closest('.page') : null;
      }
      if (!pageEl) return null;
      const pageRect = pageEl.getBoundingClientRect();
      if (pageRect.width < 2 || pageRect.height < 2) return null;
      const page = Number(pageEl.getAttribute('data-page-number'));
      if (!Number.isFinite(page) || page < 1) return null;
      const anchor = {
        kind: 'pdf',
        page,
        x: clamp((rect.right - pageRect.left) / pageRect.width, 0, 1),
        y: clamp((rect.top - pageRect.top) / pageRect.height, 0, 1),
        quote,
      };
      return { anchor, rect, quote };
    }

    if (!root) return null;
    if (!root.contains(range.commonAncestorContainer)) return null;
    const startPath = pathFromRoot(range.startContainer);
    const endPath = pathFromRoot(range.endContainer);
    if (!startPath || !endPath) return null;
    const rect = firstRect(range);
    if (!rect) return null;
    const anchor = {
      kind: 'text',
      startPath,
      endPath,
      startOffset: range.startOffset,
      endOffset: range.endOffset,
      quote,
    };
    try {
      const context = getContext();
      if (context && Number.isFinite(Number(context.sheet))) anchor.sheet = Number(context.sheet);
    } catch (_) {}
    return { anchor, rect, quote };
  }

  /* ---------------- 位置排版 ---------------- */

  function placeAt(element, x, y) {
    element.hidden = false;
    const width = element.offsetWidth || 0;
    const height = element.offsetHeight || 0;
    let left = Math.round(x + 2);
    let top = Math.round(y - height - 2);
    if (top < 4) top = Math.round(y + 10);
    if (top + height > window.innerHeight - 4) top = Math.max(4, window.innerHeight - height - 4);
    if (left + width > window.innerWidth - 4) left = Math.max(4, window.innerWidth - width - 4);
    if (left < 4) left = 4;
    element.style.left = left + 'px';
    element.style.top = top + 'px';
  }

  function updatePillPosition() {
    if (!selectionDraft) {
      pill.hidden = true;
      return;
    }
    const rect = selectionDraft.rect;
    if (!rect) {
      pill.hidden = true;
      return;
    }
    placeAt(pill, rect.right, rect.top);
  }

  function positionPopover() {
    if (!popoverState) return;
    const bubble = bubblesEl.querySelector('.fr-annot-bubble[data-id="' + CSS.escape(popoverState.id) + '"]');
    if (!bubble || bubble.hidden) {
      closePopover();
      return;
    }
    const rect = bubble.getBoundingClientRect();
    popover.hidden = false;
    const width = popover.offsetWidth || 0;
    const height = popover.offsetHeight || 0;
    let left = rect.left;
    let top = rect.bottom + 6;
    if (top + height > window.innerHeight - 4) top = Math.max(4, rect.top - height - 6);
    if (left + width > window.innerWidth - 4) left = Math.max(4, window.innerWidth - width - 4);
    if (left < 4) left = 4;
    popover.style.left = left + 'px';
    popover.style.top = top + 'px';
  }

  function updateBubblePositions() {
    if (!bubblesEl) return;
    for (const bubble of Array.from(bubblesEl.querySelectorAll('.fr-annot-bubble'))) {
      const annotation = findAnnotation(bubble.dataset.id);
      const rect = annotation ? resolveAnchorRect(annotation.anchor) : null;
      if (!rect || !isRectVisible(rect)) {
        bubble.hidden = true;
        continue;
      }
      bubble.hidden = false;
      const width = bubble.offsetWidth || 24;
      const height = bubble.offsetHeight || 22;
      let left = Math.round(rect.right + 2);
      let top = Math.round(rect.top - height - 2);
      if (top < 4) top = Math.round(rect.top + 8);
      if (top + height > window.innerHeight - 4) top = Math.max(4, window.innerHeight - height - 4);
      if (left + width > window.innerWidth - 4) left = Math.max(4, window.innerWidth - width - 4);
      if (left < 4) left = 4;
      bubble.style.left = left + 'px';
      bubble.style.top = top + 'px';
    }
    positionPopover();
  }

  function schedulePositions() {
    if (disposed || positionRaf) return;
    positionRaf = requestAnimationFrame(() => {
      positionRaf = 0;
      if (!disposed) updateBubblePositions();
    });
  }

  /* ---------------- 批注气泡 ---------------- */

  function openPopover(id, pinned) {
    const annotation = findAnnotation(id);
    if (!annotation) return;
    clearTimeout(hoverHideTimer);
    closeComposerOnly(); // 气泡 popover 和 composer 不重叠
    popoverState = { id, pinned: !!pinned };
    popoverNote.textContent = annotation.note || '（没有填写内容）';
    popover.hidden = false;
    popoverNote.scrollTop = 0;
    positionPopover();
  }

  function closePopover() {
    clearTimeout(hoverHideTimer);
    popoverState = null;
    popover.hidden = true;
  }

  function scheduleHoverClose() {
    clearTimeout(hoverHideTimer);
    if (!popoverState || popoverState.pinned) return;
    hoverHideTimer = setTimeout(() => {
      if (!popoverState || popoverState.pinned) return;
      const hovered = popover.matches(':hover');
      const bubble = bubblesEl.querySelector('.fr-annot-bubble[data-id="' + CSS.escape(popoverState.id) + '"]');
      if (!hovered && !(bubble && bubble.matches(':hover'))) closePopover();
    }, 180);
  }

  function renderBubbles() {
    closePopover();
    bubblesEl.textContent = '';
    for (const annotation of annotations) {
      const bubble = document.createElement('button');
      bubble.type = 'button';
      bubble.className = 'fr-annot-bubble';
      bubble.dataset.id = annotation.id;
      bubble.title = '查看批注';
      bubble.setAttribute('aria-label', '查看批注');
      bubble.hidden = true;
      bubble.innerHTML = BUBBLE_ICON;
      bubble.addEventListener('mouseenter', () => {
        if (composerData) return;
        clearTimeout(hoverHideTimer);
        if (popoverState && popoverState.pinned && popoverState.id !== annotation.id) return;
        if (!popoverState || popoverState.id !== annotation.id) openPopover(annotation.id, false);
      });
      bubble.addEventListener('mouseleave', scheduleHoverClose);
      bubble.addEventListener('click', event => {
        event.stopPropagation();
        if (composerData) return;
        if (popoverState && popoverState.id === annotation.id && popoverState.pinned) {
          closePopover();
        } else {
          openPopover(annotation.id, true);
        }
      });
      bubblesEl.appendChild(bubble);
    }
    schedulePositions();
  }

  /* ---------------- 编辑器 ---------------- */

  function closeComposerOnly() {
    composerData = null;
    composer.hidden = true;
    composerError.hidden = true;
    composerError.textContent = '';
  }

  function openComposer(data) {
    hidePill();
    closePopover();
    composerData = data;
    const annotation = data.annotationId ? findAnnotation(data.annotationId) : null;
    composerTitle.textContent = annotation ? '编辑批注' : '添加批注';
    composerQuote.textContent = data.quote || '';
    composerQuote.hidden = !(data.quote || '').trim();
    composerText.value = annotation ? (annotation.note || '') : '';
    composerError.hidden = true;
    composerError.textContent = '';
    composer.hidden = false;
    setTimeout(() => {
      if (!composerData) return;
      try {
        composerText.focus();
        composerText.setSelectionRange(composerText.value.length, composerText.value.length);
      } catch (_) {}
    }, 40);
  }

  function saveComposer() {
    if (!composerData) return;
    const note = composerText.value.trim();
    if (!note) {
      composerError.textContent = '请先写下批注内容';
      composerError.hidden = false;
      composerText.focus();
      return;
    }
    const now = Date.now();
    if (composerData.annotationId) {
      const annotation = findAnnotation(composerData.annotationId);
      if (annotation) {
        annotation.note = note;
        annotation.updatedAt = now;
      }
    } else {
      annotations.push({
        id: newId(),
        quote: composerData.quote || '',
        note,
        anchor: composerData.anchor,
        createdAt: now,
        updatedAt: now,
      });
    }
    persist();
    closeComposerOnly();
    renderBubbles();
  }

  /* ---------------- 选区入口 ---------------- */

  function hidePill() {
    selectionDraft = null;
    pill.hidden = true;
  }

  function updateSelectionDraft() {
    if (disposed) return;
    if (composerData) {
      pill.hidden = true;
      selectionDraft = null;
      return;
    }
    const target = currentSelectionTarget();
    if (!target) {
      selectionDraft = null;
      pill.hidden = true;
      return;
    }
    selectionDraft = target;
    pill.hidden = false;
    updatePillPosition();
  }

  function onSelectionChange() {
    if (disposed) return;
    if (composerData) {
      pill.hidden = true;
      return;
    }
    clearTimeout(selectionTimer);
    selectionTimer = setTimeout(updateSelectionDraft, 90);
  }

  /* ---------------- 事件 ---------------- */

  pill.addEventListener('click', event => {
    event.preventDefault();
    event.stopPropagation();
    if (!selectionDraft || composerData) return;
    const target = selectionDraft;
    selectionDraft = null;
    pill.hidden = true;
    clearDomSelection();
    openComposer({
      annotationId: null,
      anchor: JSON.parse(JSON.stringify(target.anchor)),
      quote: target.quote,
    });
  });

  popover.addEventListener('mouseenter', () => clearTimeout(hoverHideTimer));
  popover.addEventListener('mouseleave', scheduleHoverClose);
  editBtn.addEventListener('click', () => {
    if (!popoverState) return;
    const annotation = findAnnotation(popoverState.id);
    if (!annotation) return;
    closePopover();
    openComposer({
      annotationId: annotation.id,
      anchor: annotation.anchor,
      quote: annotation.quote,
    });
  });
  deleteBtn.addEventListener('click', () => {
    if (!popoverState) return;
    annotations = annotations.filter(item => item.id !== popoverState.id);
    persist();
    closePopover();
    renderBubbles();
  });
  closeBtn.addEventListener('click', () => closePopover());

  cancelBtn.addEventListener('click', () => closeComposerOnly());
  saveBtn.addEventListener('click', saveComposer);
  composerText.addEventListener('keydown', event => {
    if (event.key === 'Escape') {
      event.preventDefault();
      closeComposerOnly();
    }
  });

  document.addEventListener('selectionchange', onSelectionChange);
  document.addEventListener('pointerdown', event => {
    if (composerData) {
      if (!composer.contains(event.target)) {
        // 编辑框保持打开，避免误触丢失内容；点取消或 Esc 才退出。
      }
      return;
    }
    if (popoverState && !popover.contains(event.target) && !(event.target.closest && event.target.closest('.fr-annot-bubble'))) {
      closePopover();
    }
  }, true);
  document.addEventListener('keydown', event => {
    if (event.key !== 'Escape') return;
    if (composerData) {
      event.preventDefault();
      closeComposerOnly();
    } else if (popoverState) {
      event.preventDefault();
      closePopover();
    }
  });
  window.addEventListener('resize', schedulePositions, { passive: true });
  window.addEventListener('scroll', schedulePositions, { passive: true });
  if (scrollEl) scrollEl.addEventListener('scroll', schedulePositions, { passive: true });

  let resizeObserver = null;
  if (typeof ResizeObserver !== 'undefined') {
    resizeObserver = new ResizeObserver(schedulePositions);
    if (root) resizeObserver.observe(root);
    if (scrollEl) resizeObserver.observe(scrollEl);
  }

  /* ---------------- 初始化 ---------------- */

  annotations = readAnnotations();
  renderBubbles();
  updateSelectionDraft();
  schedulePositions();

  return {
    refresh(contentChanged) {
      if (disposed) return;
      if (contentChanged) {
        hidePill();
        closePopover();
      }
      schedulePositions();
    },
    destroy() {
      disposed = true;
      clearTimeout(selectionTimer);
      clearTimeout(hoverHideTimer);
      if (positionRaf) cancelAnimationFrame(positionRaf);
      document.removeEventListener('selectionchange', onSelectionChange);
      window.removeEventListener('resize', schedulePositions);
      window.removeEventListener('scroll', schedulePositions);
      if (scrollEl) scrollEl.removeEventListener('scroll', schedulePositions);
      if (resizeObserver) resizeObserver.disconnect();
      layer.remove();
    },
  };
}
