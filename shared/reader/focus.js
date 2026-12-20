/* 把 WebView 里的输入 / 文字选择状态同步给 Android 悬浮窗。
   悬浮窗平时不抢焦点，只有需要输入或选择文字时才临时获取焦点。 */

export function installInputFocusBridge() {
  let mode = 'none';
  let scheduled = false;
  let pressTimer = 0;
  let pressFocused = false;
  let pressStartX = 0;
  let pressStartY = 0;

  const bridge = (method) => {
    try {
      const b = window.FloatReadNative;
      if (b && typeof b[method] === 'function') b[method]();
    } catch (err) {
      console.warn('focus bridge', err);
    }
  };

  const hasInput = () => {
    const el = document.activeElement;
    if (!el) return false;
    const tag = (el.tagName || '').toUpperCase();
    return tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT' || el.isContentEditable;
  };

  const hasSelection = () => {
    try {
      const sel = window.getSelection();
      return !!(sel && !sel.isCollapsed && String(sel).trim());
    } catch (_) {
      return false;
    }
  };

  const sync = () => {
    const next = hasInput() ? 'input' : hasSelection() ? 'selection' : 'none';
    if (next === mode) return;
    mode = next;
    if (next === 'input') bridge('requestInputFocus');
    else if (next === 'selection') {
      // 本次手势已经由长按计时器提前拿到焦点，不要再请求一次；
      // 选区出现时再走一次焦点切换会打断系统的复制菜单。
      if (!pressFocused) bridge('requestSelectionFocus');
    }
    else bridge('releaseInputFocus');
  };

  const schedule = () => {
    if (scheduled) return;
    scheduled = true;
    setTimeout(() => {
      scheduled = false;
      sync();
    }, 0);
  };

  const clearPressTimer = () => {
    if (pressTimer) {
      clearTimeout(pressTimer);
      pressTimer = 0;
    }
  };

  // 长按选字前先让悬浮窗拿到焦点。否则 WebView 的选字/复制菜单会因为没有
  // 窗口焦点而无法出现；等到 selectionchange 之后再抢焦点已经太晚。
  const onTouchStart = (e) => {
    if (e.touches.length !== 1) return;
    const t = e.touches[0];
    pressStartX = t.clientX;
    pressStartY = t.clientY;
    pressFocused = false;
    clearPressTimer();
    pressTimer = setTimeout(() => {
      pressTimer = 0;
      if (mode === 'none' && !hasInput() && !hasSelection()) {
        pressFocused = true;
        bridge('requestSelectionFocus');
      }
    }, 180);
  };

  const onTouchMove = (e) => {
    if (!pressTimer) return;
    const t = e.touches[0];
    if (!t) return;
    if (Math.abs(t.clientX - pressStartX) > 14 || Math.abs(t.clientY - pressStartY) > 14) {
      clearPressTimer();
    }
  };

  const settlePressFocus = () => {
    clearPressTimer();
    if (!pressFocused) return;
    pressFocused = false;
    setTimeout(() => {
      if (mode === 'none' && !hasInput() && !hasSelection()) {
        bridge('releaseInputFocus');
      }
    }, 140);
  };

  // 原生强制收回焦点后（关闭笔记 / 收起悬浮窗），重新对账。
  window.__frResetFocus = () => {
    mode = 'none';
    scheduled = false;
    clearPressTimer();
    pressFocused = false;
    sync();
  };

  document.addEventListener('focusin', schedule, true);
  document.addEventListener('focusout', schedule, true);
  document.addEventListener('selectionchange', schedule);
  document.addEventListener('touchstart', onTouchStart, { passive: true, capture: true });
  document.addEventListener('touchmove', onTouchMove, { passive: true, capture: true });
  document.addEventListener('touchend', settlePressFocus, { passive: true, capture: true });
  document.addEventListener('touchcancel', settlePressFocus, { passive: true, capture: true });
  sync();
}
