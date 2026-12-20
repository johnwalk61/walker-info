package com.walker.walkerinfo.widget

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

object WalkerWidgetProvider {
    fun updateAll(context: Context) {
        CoroutineScope(Dispatchers.Default).launch {
            runCatching { WalkerGlanceWidget.updateAllWidgets(context) }
        }
    }
}
