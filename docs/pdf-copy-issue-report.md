# 浮读 Android 悬浮窗 PDF 长按选字/复制异常报告

**日期**：2026-12-20  
**应用**：浮读 FloatRead 1.0.3（`com.floatread.reader`，versionCode 4）  
**设备**：Xiaomi 14，HyperOS 4.0.2.0.XNCCNXM.D02  
**Android 版本 / Android System WebView 版本**：待补充（设置 → 我的设备 / 应用管理 → Android System WebView）  
**阅读链路**：Android WebView + pdf.js 4.10.38（`PDFViewer`）  
**1.0.3 APK SHA-256**：`9800412c16d630775473ea71bc06466bdadbe8340565879ae13a8251750a75a7`

本报告用于请教 Android / WebView 悬浮窗场景下原生文本选区与复制菜单的可行做法。

---

## 可直接转贴的短版

```text
【求助】Android 悬浮窗 WebView 里 PDF 长按选字/复制失效

设备：Xiaomi 14，HyperOS 4.0.2.0.XNCCNXM.D02，WebView 版本待补。
应用：浮读 1.0.3。全局悬浮窗是 TYPE_APPLICATION_OVERLAY，由一个前台 Service 用
WindowManager 持有，里面是 WebView + pdf.js 4.10.38。PDF 确认有文字层，
应用内搜索能搜到正文。

现象：浮窗盖在微信/聊天上时：
- 长按表格里的数字：Android 的蓝色选区框/手柄闪一下就消失，没有复制菜单。
- 长按中文正文：完全没反应。
- 应用内搜索能找到文字，说明不是扫描图片。

约束：浮窗默认必须是 FLAG_NOT_FOCUSABLE，否则底层微信/QQ 的输入框弹不出键盘、
侧滑返回也失效（1.0.0 已验证；1.0.1 修复）。
浮窗内自己点搜索框、写笔记时，临时拿焦点并弹输入法本身是正常的。

已尝试：在 selectionchange 时切焦点；长按前 250ms / 180ms 先切焦点；
选区出现后不再重复请求焦点；延迟 requestFocus；点外部用 ACTION_OUTSIDE 释放焦点。
都没解决。

想请教：
1) Service 持有的 TYPE_APPLICATION_OVERLAY 窗口里的 WebView，是否支持原生
   文本选区和系统 ActionMode？对 context、窗口 flags 有什么要求？
2) 在默认必须不抢焦点的情况下，怎样让文本选区/复制菜单工作？焦点应该
   在 ACTION_DOWN 前拿，还是长按前拿？切换焦点本身会不会打断选区？
3) 是否必须改用 Activity / Dialog 承载浮窗，或者只能做自定义 JS 选区 +
   自己画复制按钮？有没有可靠做法？
```

---

## 1. 现象

用户确认的原始描述：

- “表格里的数字就是长按，复制的蓝框闪一下就消失了。”
- “正常的文字信息长按是没有反应。”
- “可以搜到，是文字层。”

更完整的观察：

1. 浮窗盖在微信/聊天界面**上方**（不是全屏阅读页）。
2. 浮窗内打开一个含表格的 PDF；同名文字可以在浮窗内的 PDF 搜索框里搜到。
3. 长按表格里的数字：能看到 Android 的蓝色选区框/手柄，但随后立即消失，复制菜单没有留下。
4. 长按正常的中文正文：没有任何选字反应。
5. 浮窗内搜索框、笔记输入框可以正常弹输入法并打字。
6. 浮窗存在时，下面微信/聊天软件的输入框、侧滑返回在 1.0.1 之后可以正常工作。
7. 目前**还没有测试**：全屏阅读页里的复制、非 PDF（TXT/DOCX）的复制、纯英文与中文选区的差异、永久可聚焦浮窗的对照。

---

## 2. 复现步骤

1. 安装浮读 1.0.3，打开“显示在其他应用上层”权限，并授予通知权限。
2. 从微信/QQ/文件管理用“用其他应用打开”或应用内导入一份**可搜索文字**的 PDF。
3. 以悬浮窗打开该 PDF，放在微信/聊天应用上方。
4. 在 PDF 搜索框中搜索正文中的一个词，确认可以搜到。
5. 长按 PDF 表格中的数字。
   - 预期：出现文本选区，并能出现系统“复制”菜单。
   - 实际：蓝色选区框/手柄闪一下就消失，没有复制菜单。
6. 长按 PDF 中文正文。
   - 实际：无反应。
7. 对照组：点浮窗内的搜索按钮，输入法可以出现；点笔形按钮打开笔记，输入法也可以出现。下层应用的输入框和侧滑返回在 1.0.1 后是正常的。

**建议先补的对照实验**（结果会大幅缩小范围）：

- A. 同一个 PDF，在**全屏 ReaderActivity**（点浮窗最大化）里长按，能否复制？——如果全屏可以、浮窗不行，问题在浮窗窗口/焦点，而不是 PDF.js。
- B. 浮窗内打开 TXT / DOCX，长按能否复制？——判断是否 PDF/PDF.js 专属。
- C. 同一 PDF 里纯英文/数字 vs 中文正文各长按一次；以及另一个确认允许复制的 PDF。
- D. 悬浮窗改为**一直可聚焦**时，是复制先恢复，还是底层输入/返回先坏？（这能判断问题是不是“必须提前聚焦/不能中途切焦点”。）
- E. 屏幕录制，以及手机上的 `adb logcat`（如能连电脑）。

---

## 3. 架构与关键配置

- APK 1.0.3 是 release 构建；`minSdk 26`，`compileSdk 34`，`targetSdk 34`。
- 悬浮窗由 `FloatingReaderService`（前台 Service，`FOREGROUND_SERVICE_TYPE_SPECIAL_USE`）创建。
- 窗口类型是 `TYPE_APPLICATION_OVERLAY`，通过 `WindowManager.addView` 添加。
- WebView 的构造上下文是 **Service Context**，不是 Activity Context：
  ```kotlin
  val reader = WebView(this) // this = FloatingReaderService
  ```
- 窗口默认 flags（1.0.3）：
  ```kotlin
  WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
  WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
  WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
  WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
  ```
  - `softInputMode = SOFT_INPUT_ADJUST_RESIZE or SOFT_INPUT_STATE_UNSPECIFIED`
  - 根布局是自定义 `OverlayRootLayout`，它拦截 `ACTION_OUTSIDE`，用于在浮窗临时有焦点时，用户点到外面的瞬间把焦点还回去。
- PDF 查看页：`shared/reader/pdf.html` + `pdf.js`。
  - 使用 pdf.js 4.10.38 的 `PDFViewer`，默认 `textLayerMode`（未禁用文本层），引入了 `pdf_viewer.css`。
  - 我们自己的 `reader.css` 没有对 `.textLayer` 设置 `user-select:none` 或 `pointer-events:none`。
  - 应用内搜索由 `PDFFindController` 实现，能搜到文字。
  - PDF 查看器没有传入 `enablePermissions`（默认 false），也没有主动按 PDF 的权限标志禁用复制。
- JS 与原生桥：
  - `ReaderSession` 暴露 `FloatReadNative.requestInputFocus()`、
    `requestSelectionFocus()`、`releaseInputFocus()`。
  - 新增 `shared/reader/focus.js`，监听 `focusin` / `focusout` /
    `selectionchange` 和 `touchstart` / `touchmove` / `touchend`。
- 悬浮窗焦点模式：
  - `0`：释放焦点，窗口加回 `FLAG_NOT_FOCUSABLE`。
  - `1`：为文本选择临时拿窗口焦点。
  - `2`：为输入框临时拿窗口焦点，并决定是否弹出输入法。
- 1.0.3 的长按选字预聚焦逻辑（`focus.js` 摘要）：
  ```js
  document.addEventListener('touchstart', e => {
    if (e.touches.length !== 1) return;
    pressTimer = setTimeout(() => {
      if (mode === 'none' && !hasInput() && !hasSelection()) {
        pressFocused = true;
        bridge('requestSelectionFocus'); // 窗口去掉 FLAG_NOT_FOCUSABLE
      }
    }, 180);
  }, { passive: true, capture: true });

  // selectionchange 时如果本次手势已经提前聚焦，则不再请求一次焦点；
  // 选区出现后再 requestFocus 会打断系统复制菜单。
  document.addEventListener('touchend', () => {
    if (pressFocused) {
      pressFocused = false;
      setTimeout(() => {
        if (mode === 'none' && !hasInput() && !hasSelection()) {
          bridge('releaseInputFocus');
        }
      }, 140);
    }
  }, { passive: true, capture: true });
  ```
  原生收到 `requestSelectionFocus` 时去掉 `FLAG_NOT_FOCUSABLE`，约 60ms 后 `webView.requestFocus()`；收到 release 时恢复 `FLAG_NOT_FOCUSABLE` 并清焦点。
- 输入模式（搜索框/笔记）复用同一套窗口焦点切换；输入法弹出和打字是正常的。

---

## 4. 已尝试版本与结果

| 版本 | 悬浮窗策略 | 结果 |
|---|---|---|
| 1.0.0 | 窗口一直可聚焦（只有 `FLAG_NOT_TOUCH_MODAL` 等） | 底层微信/QQ 输入框弹不出输入法，侧滑返回无效；复制当时未测试 |
| 1.0.1 | 默认 `FLAG_NOT_FOCUSABLE`；点搜索/笔记临时拿焦点；选区出现时由 `selectionchange` 请求焦点 | 底层输入框和返回恢复正常；浮窗内搜索/笔记可输入；PDF 复制仍失败 |
| 1.0.2 | 增加长按计时器：按住 250ms 时提前拿焦点；`selectionchange` 时仍会请求一次 | 表格数字蓝色选区框闪一下消失；中文正文长按无反应 |
| 1.0.3 | 长按计时改为 180ms；已由长按提前拿焦点时，`selectionchange` 不再重复请求；原生选字模式 60ms 后 `requestFocus`，不立即调用 | 仍然失败（用户反馈） |

### 当前确定的因果关系

- **必须默认不抢焦点**：1.0.0 一直可聚焦时，底层应用输入框和侧滑返回确实坏掉；1.0.1 改为默认 `FLAG_NOT_FOCUSABLE` 后恢复。
- **输入模式是通的**：窗口临时拿焦点后，WebView 搜索框和原生笔记输入法都能弹出来、能打字。
- **不是扫描 PDF**：应用内搜索能搜到正文。
- **但文本选择 ActionMode 不稳定**：数字部分会闪出选区手柄后消失，正文部分无反应。

---

## 5. 分析、疑点与可能原因

尚不能确定根因，目前有以下几条假设：

1. **窗口焦点时序**
   - WebView/Chromium 的原生文本选择需要窗口焦点；长按手势触发时如果窗口还不是 focusable，选区/ActionMode 可能失败。
   - 我们的预聚焦发生在 `touchstart` 后 180ms（1.0.3）或 250ms（1.0.2），仍属于同一次触摸手势。可能必须在 `ACTION_DOWN` 之前/当下就具备可聚焦状态，或者在触摸过程中切换焦点本身就会打断 Chromium 的选区流程。
   - 1.0.1 在选区出现之后才拿焦点，蓝框一闪可能是焦点切换导致选区/ActionMode 被结束。

2. **Service-owned overlay 窗口能否承载 ActionMode / PopupWindow**
   - WebView 是 `WebView(serviceContext)`，宿主是 `TYPE_APPLICATION_OVERLAY`，没有 Activity 窗口。
   - 系统“复制/全选/分享”的浮动 ActionMode 以及选区手柄/放大镜可能是单独的 PopupWindow/窗口，需要合适的窗口 token、焦点或 WindowManager 上下文。这是否在 Service 悬浮窗中不受支持，尚不清楚。
   - 如果永久的可聚焦浮窗也复制不了，那更可能是这个架构问题，而不是焦点时序。

3. **PDF.js 文本层/CJK 选区问题**
   - 搜索能搜到说明文字层存在，但 PDF.js 的文本层是大量绝对定位的 `<span>`；Android WebView 上原生选区可能不稳定。
   - 观察到“数字数字”和“中文正文”表现不同，可能涉及 CJK 分词/选区行为，也可能是 PDF 本身部分文字的处理方式不同。尚未用英文正文、其他 PDF、TXT/DOCX 对照。
   - 如果全屏 ReaderActivity 里复制正常，则 PDF.js 本身不是主因；如果全屏也复制不了，则要检查 PDF.js 的文本层/选区。

4. **系统/ActionMode 行为**
   - Chromium/WebView 的选区 ActionMode 在窗口焦点变化、窗口失焦时可能收掉选区或隐藏手柄；即使默认聚焦成功，后续再一次 `requestFocus` 也可能打断刚出现的菜单。
   - 需要确认是否有公开的 Android WebView/WindowManager 方式可以在“不抢焦点”的窗口里保留选区菜单，或者必须用一个独立的可聚焦窗口。

---

## 6. 想请教的问题

1. `TYPE_APPLICATION_OVERLAY` + 前台 Service 创建的 WebView，**是否支持原生文本选区和系统 ActionMode**？
   - 如果支持，窗口 flags、context、授权方式有什么要求？
   - 如果必须用 Activity，是否有推荐的 Activity/Dialog 承载方式，同时仍然像悬浮窗一样覆盖在其他应用上？
2. 在“默认必须 `FLAG_NOT_FOCUSABLE`，否则底层应用输入框和返回手势失效”的约束下，**怎样让 WebView 的文本选区/复制菜单工作**？
   - 焦点是否必须在 `ACTION_DOWN` 之前就拿到？
   - 是否可以在触摸过程中只为一小段手势切换 `FLAG_NOT_FOCUSABLE`？
   - 有没有办法避免焦点切换本身打断选区？
3. **是否只能采用自定义 JS 选区 + 自定义复制按钮**？
   - 如果有，推荐怎么实现？比如自己根据触摸坐标选区、画复制按钮、写剪贴板。
   - 或在悬浮窗内打开一个可聚焦的 Activity/Dialog 来显示“……复制”？
4. PDF.js 的文本层在 Android WebView 上有哪些已知的选区问题（中文、绝对定位 span、选区手柄）？是否有可参考的处理方案？
5. 为了定位问题，最值得先做哪个实验/收集什么信息（全屏对照、永久聚焦、WebView 版本、logcat 等）？

---

## 7. 代码与可提供的材料

- 公开仓库：<https://github.com/dirt6/FloatRead>（当前公开仓库内容主要对应 1.0.0；1.0.1–1.0.3 的悬浮窗焦点改动尚未同步到仓库，可另行提供。）
- 相关文件（1.0.3 本地）：
  - `android/app/src/main/java/com/floatread/reader/FloatingReaderService.kt`
  - `android/app/src/main/java/com/floatread/reader/OverlayRootLayout.kt`
  - `android/app/src/main/java/com/floatread/reader/ReaderSession.kt`
  - `android/app/src/main/java/com/floatread/reader/NotesPanel.kt`
  - `shared/reader/focus.js`
  - `shared/reader/pdf.js`
- 可提供：1.0.3 APK、完整源码打包、屏幕录制、logcat（如用户能连 ADB）。
- 已排除的部分：
  - 不是“PDF 是扫描图片”：搜索能搜到正文。
  - 不是搜索/笔记输入法问题：这些输入法正常。
  - 不是简单的“悬浮窗没有焦点”：输入模式已经证明临时聚焦和 IME 可用；问题集中在**文本选区/ActionMode**。
- 尚未确认/尚未测试的项目：
  - 全屏阅读页、非 PDF 格式、英文 vs 中文、不同 PDF 的复制结果。
  - 永久的可聚焦浮窗是否恢复复制。
  - WebView 的具体版本。
  - logcat 里 Chromium 对选区/ActionMode 的报错信息。

---

## 8. 相关公开线索（供参考，未验证为根因）

- Chromium WebView 的文本选择 ActionMode 实现（`SelectionPopupControllerImpl`，涉及窗口焦点与选区保留逻辑）：  
  <https://chromium.googlesource.com/chromium/src/+/d872ca76cc434591f66ba10ead47d48a351b03b8/content/public/android/java/src/org/chromium/content/browser/selection/SelectionPopupControllerImpl.java>
- Chromium 提交记录：WebView 在内容视图失焦时隐藏选区手柄的历史行为及修复：  
  <https://chromium.googlesource.com/chromium/src/+/1ba4ec56cb8f8e76f5d0cd37db09ebe41129c9c8>
- Readest 在 Android/Xiaomi WebView 上处理 PDF.js 选区手柄的记录（提到原生选区手柄在 PopupWindow、PDF.js 文本为绝对定位 span 等问题）：  
  <https://github.com/readest/readest/blob/28aab23e039a23511bc478c23bf5278daa43cc68/apps/readest-app/.claude/memory/pdf-cross-page-selection-5809.md>
- Readest 关于 Android 系统选择菜单在 Xiaomi HyperOS / WebView 上的记录：  
  <https://github.com/readest/readest/blob/1df1505fc5033fc949463c9908f2d53bd0fbdfa6/apps/readest-app/.claude/memory/android-system-selection-menu-one-off.md>

---

*本报告是问题定位记录，不是已确认的结论。欢迎指出实验设计或架构判断中的问题。*
