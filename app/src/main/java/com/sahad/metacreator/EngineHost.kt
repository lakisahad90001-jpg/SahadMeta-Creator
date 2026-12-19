package com.sahad.metacreator

import android.view.ViewGroup

object EngineHost {
    interface Controller {
        fun startFlow(passwordOverride: String? = null, countOverride: Int? = null)
        fun stopFlow()
        fun clearWebData()
        fun getPassword(): String
        fun getCount(): Int
        fun isRunning(): Boolean
        fun attachPreview(target: ViewGroup?)
    }
    var controller: Controller? = null
}
