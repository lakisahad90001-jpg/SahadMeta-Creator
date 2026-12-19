package com.sahad.metacreator

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File

object SelfieStore {
    var pending: Uri? = null

    fun file(ctx: Context): File = File(ctx.filesDir, "selfie.jpg")

    fun exists(ctx: Context): Boolean = file(ctx).exists()

    fun uri(ctx: Context): Uri? {
        val f = file(ctx)
        if (!f.exists()) return null
        return runCatching {
            FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", f)
        }.getOrNull()
    }
}
