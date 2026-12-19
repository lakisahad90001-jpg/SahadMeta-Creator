package com.sahad.metacreator

import android.annotation.SuppressLint
import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.widget.ScrollView

class NoJumpScrollView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyle: Int = 0
) : ScrollView(context, attrs, defStyle) {

    private var stickToBottom = true
    private var userTouching = false

    init {
        isVerticalScrollBarEnabled = true
        setOnScrollChangeListener { _, _, scrollY, _, oldScrollY ->
            val child = getChildAt(0) ?: return@setOnScrollChangeListener
            val distFromBottom = child.bottom - height - scrollY
            if (userTouching && scrollY < oldScrollY) {
                stickToBottom = false
            } else if (distFromBottom <= 36) {
                stickToBottom = true
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> userTouching = true
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> userTouching = false
        }
        return super.onTouchEvent(ev)
    }

    fun autoFollow() {
        if (stickToBottom && !userTouching) {
            post {
                if (!userTouching && stickToBottom) {
                    val child = getChildAt(0) ?: return@post
                    scrollTo(0, (child.bottom - height).coerceAtLeast(0))
                }
            }
        }
    }

    fun jumpToBottom() {
        stickToBottom = true
        post {
            val child = getChildAt(0) ?: return@post
            scrollTo(0, (child.bottom - height).coerceAtLeast(0))
        }
    }
}
