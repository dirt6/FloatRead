/* 把 WebView 里的输入框焦点状态同步给 Android 悬浮窗。
   悬浮窗默认不抢焦点；只有搜索框、页码等输入控件获得焦点时才临时获取窗口焦点。
   文本选字由原生标题栏的“选字”模式锁定，不在这里自动切换。 */

export function installInputFocusBridge() {
  let inputActive = false;
  let scheduled = false;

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

  const sync = () => {
    const next = hasInput();
    if (next === inputActive) return;
    inputActive = next;
    bridge(next ? 'requestInputFocus' : 'releaseInputFocus');
  };

  const schedule = () => {
    if (scheduled) return;
    scheduled = true;
    setTimeout(() => {
      scheduled = false;
      sync();
    }, 0);
  };

  // 原生强制收回焦点后（关闭笔记 / 收起悬浮窗），重新对账。
  window.__frResetFocus = () => {
    inputActive = false;
    scheduled = false;
    sync();
  };

  document.addEventListener('focusin', schedule, true);
  document.addEventListener('focusout', schedule, true);
  sync();
}
