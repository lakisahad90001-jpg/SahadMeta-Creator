package com.sahad.metacreator

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View

object CaptchaShot {
    fun capture(view: View): Bitmap? = runCatching {
        if (view.width <= 0 || view.height <= 0) return null
        val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        bmp
    }.getOrNull()
}
