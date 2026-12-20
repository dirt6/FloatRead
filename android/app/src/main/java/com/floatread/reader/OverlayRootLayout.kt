package com.floatread.reader

import android.content.Context
import android.util.AttributeSet
import android.view.ActionMode
import android.view.Menu
import android.view.MenuInflater
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.PopupMenu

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
    var suppressActionMode: Boolean = false

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_OUTSIDE) {
            onOutsideTouch?.invoke()
            return false
        }
        return super.dispatchTouchEvent(ev)
    }

    /**
     * 悬浮窗没有 Activity/DecorView，WebView 的选中文字浮动菜单无法创建；
     * Chromium 会把“ActionMode 创建失败”当作选区不可用，于是立刻清空选区。
     * 选字模式里由阅读窗自己的标题栏提供“复制/完成”，这里用空 ActionMode
     * 占位，阻止 Chromium 清空选区，选区手柄和选区高亮仍然由 WebView 自己绘制。
     */
    override fun startActionModeForChild(
        originalView: View,
        callback: ActionMode.Callback?,
        type: Int,
    ): ActionMode? {
        if (suppressActionMode && type == ActionMode.TYPE_FLOATING) {
            return DummyActionMode(this, callback)
        }
        return super.startActionModeForChild(originalView, callback, type)
    }

    private class DummyActionMode(
        private val view: View,
        private val callback: ActionMode.Callback?,
    ) : ActionMode() {
        private val inflater = MenuInflater(view.context)
        private val emptyMenu: Menu = PopupMenu(view.context, view).menu
        private var finished = false

        init {
            type = ActionMode.TYPE_FLOATING
        }

        override fun setTitle(title: CharSequence?) {}
        override fun setTitle(resId: Int) {}
        override fun setSubtitle(subtitle: CharSequence?) {}
        override fun setSubtitle(resId: Int) {}
        override fun setCustomView(view: View?) {}
        override fun invalidate() {}
        override fun finish() {
            if (finished) return
            finished = true
            callback?.onDestroyActionMode(this)
        }
        override fun getMenu(): Menu = emptyMenu
        override fun getTitle(): CharSequence? = null
        override fun getSubtitle(): CharSequence? = null
        override fun getCustomView(): View? = null
        override fun getMenuInflater(): MenuInflater = inflater
    }
}
