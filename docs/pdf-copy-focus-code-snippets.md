# 浮读 1.0.3 · PDF 复制问题相关代码片段

**版本**：1.0.3（versionCode 4，提交 `965d880`）  
**用途**：配合 `docs/pdf-copy-issue-report.md`，供定位悬浮窗焦点与 PDF 文本选区冲突。

---

## 1. FloatingReaderService.kt — 初始窗口 flags

```kotlin
// showWindow() 里创建悬浮窗
val params = WindowManager.LayoutParams(
    width,
    height,
    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
        WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
        WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
    PixelFormat.TRANSLUCENT
).apply {
    gravity = Gravity.TOP or Gravity.START
    this.x = x
    this.y = y
    softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
        WindowManager.LayoutParams.SOFT_INPUT_STATE_UNSPECIFIED
}
overlayParams = params
windowManager.addView(root, params)
```

---

## 2. FloatingReaderService.kt — 焦点 / LayoutParams 更新片段

```kotlin
private var webFocusMode = 0 // -1 = 笔记面板占用焦点；0 = 释放；1 = 选字；2 = 输入

private fun handleJsFocusMode(mode: Int) {
    if (notesPanel?.isOpen() == true) return
    applyFocusMode(mode)
}

private fun handleNotesVisibility(open: Boolean) {
    if (open) {
        webFocusMode = -1
        setWindowFocusable(true)
        return
    }
    clearWebInputAndReset()
    applyFocusMode(0)
}

private fun applyFocusMode(mode: Int) {
    if (!windowAdded) return
    val params = overlayParams ?: return
    val currentlyFocusable = (params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) == 0
    if (mode == 0) {
        if (!currentlyFocusable && webFocusMode == 0) return
        setWindowFocusable(false)
        hideWebIme()
        try {
            webView?.clearFocus()
        } catch (_: Exception) {
        }
        webFocusMode = 0
        return
    }
    setWindowFocusable(true)
    if (mode == 1) {
        if (currentlyFocusable && webFocusMode == 1) return
        if (webFocusMode == 2) hideWebIme()
        webFocusMode = 1
        // 在系统长按选字真正触发之前先把 WebView 的视图焦点准备好；
        // 选区出现后不再重复 requestFocus，避免复制菜单闪退。
        mainHandler.postDelayed({
            if (windowAdded && webFocusMode == 1 && notesPanel?.isOpen() != true) {
                try {
                    webView?.requestFocus()
                } catch (_: Exception) {
                }
            }
        }, 60)
        return
    }
    webFocusMode = 2
    mainHandler.postDelayed({ showWebImeIfNeeded() }, 80)
    mainHandler.postDelayed({ showWebImeIfNeeded() }, 240)
}

private fun setWindowFocusable(focusable: Boolean) {
    if (!windowAdded) return
    val root = rootView ?: return
    val params = overlayParams ?: return
    val currentlyFocusable = (params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) == 0
    if (currentlyFocusable == focusable) return
    params.flags = if (focusable) {
        params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
    } else {
        params.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
    }
    try {
        windowManager.updateViewLayout(root, params)
    } catch (_: Exception) {
    }
}

private fun showWebImeIfNeeded() {
    if (!windowAdded || webFocusMode != 2 || notesPanel?.isOpen() == true) return
    val wv = webView ?: return
    try {
        wv.requestFocus()
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.showSoftInput(wv, InputMethodManager.SHOW_IMPLICIT)
    } catch (_: Exception) {
    }
}

private fun hideWebIme() {
    val token = webView?.windowToken ?: rootView?.windowToken ?: return
    try {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(token, 0)
    } catch (_: Exception) {
    }
}

private fun clearWebInputAndReset() {
    try {
        webView?.evaluateJavascript(
            "(function(){try{var a=document.activeElement;if(a&&typeof a.blur==='function')a.blur();var s=window.getSelection&&window.getSelection();if(s&&typeof s.removeAllRanges==='function')s.removeAllRanges();if(window.__frResetFocus)window.__frResetFocus();}catch(e){}})()",
            null
        )
    } catch (_: Exception) {
    }
}

private fun resetInputForHide() {
    clearWebInputAndReset()
    applyFocusMode(0)
}

private fun handleOutsideTouch() {
    if (!windowAdded) return
    val params = overlayParams ?: return
    if ((params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) != 0) return
    if (notesPanel?.isOpen() == true) {
        notesPanel?.close()
    } else {
        clearWebInputAndReset()
        applyFocusMode(0)
    }
}
```

---

## 3. OverlayRootLayout.kt

```kotlin
package com.floatread.reader

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.widget.FrameLayout

/**
 * 悬浮阅读窗的根布局。
 *
 * 窗口默认不获取焦点（FLAG_NOT_FOCUSABLE），这样下面微信、QQ 等应用的输入框、
 * 软键盘和返回手势都可以正常工作。只有阅读器自己需要输入或选择文字时，
 * FloatingReaderService 才临时去掉 FLAG_NOT_FOCUSABLE。
 *
 * 当临时获取了焦点时，用户点到窗口外面应立刻把焦点还回去；这通过
 * FLAG_WATCH_OUTSIDE_TOUCH 产生的 ACTION_OUTSIDE 在这里捕获。
 */
class OverlayRootLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : FrameLayout(context, attrs, defStyleAttr) {

    var onOutsideTouch: (() -> Unit)? = null

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_OUTSIDE) {
            onOutsideTouch?.invoke()
            return false
        }
        return super.dispatchTouchEvent(ev)
    }
}
```

---

## 4. shared/reader/focus.js

```javascript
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
```

---

## 5. 补充：ReaderSession 的 JS 桥接

`focus.js` 中调用的三个方法对应原生 `ReaderSession.Bridge`：

```kotlin
@JavascriptInterface
fun requestInputFocus() {
    mainHandler.post { onFocusModeChanged(2) }
}

@JavascriptInterface
fun requestSelectionFocus() {
    mainHandler.post { onFocusModeChanged(1) }
}

@JavascriptInterface
fun releaseInputFocus() {
    mainHandler.post { onFocusModeChanged(0) }
}
```

`FloatingReaderService.ensureOverlay()` 里的接线：

```kotlin
onFocusModeChanged = { mode -> handleJsFocusMode(mode) }
```

以及：

```kotlin
(root as? OverlayRootLayout)?.onOutsideTouch = { handleOutsideTouch() }
```

`pdf.html` 的根布局改为 `com.floatread.reader.OverlayRootLayout`。
