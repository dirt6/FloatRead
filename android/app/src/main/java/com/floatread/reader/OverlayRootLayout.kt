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
