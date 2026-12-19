package com.sahad.metacreator

import android.content.Context
import android.util.AttributeSet
import android.widget.ScrollView

class NoJumpScrollView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyle: Int = 0
) : ScrollView(context, attrs, defStyle) {

    private var stickToBottom = true

    init {
        setOnScrollChangeListener { _, _, _, _, _ ->
            val child = getChildAt(0) ?: return@setOnScrollChangeListener
            stickToBottom = (child.height - height - scrollY) < 100
        }
    }

    fun autoFollow() {
        if (stickToBottom) {
            post {
                val child = getChildAt(0) ?: return@post
                scrollTo(0, (child.bottom - height).coerceAtLeast(0))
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
