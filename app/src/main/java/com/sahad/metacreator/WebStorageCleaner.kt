package com.sahad.metacreator

import android.webkit.WebStorage

object WebStorageCleaner {
    fun wipe() {
        runCatching { WebStorage.getInstance().deleteAllData() }
    }
}
