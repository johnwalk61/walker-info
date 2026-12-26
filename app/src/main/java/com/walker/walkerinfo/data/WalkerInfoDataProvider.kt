package com.walker.walkerinfo.data

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Bundle

/**
 * Read-only house snapshot for companion apps (Walker Island): returns the
 * same JSON the app caches for itself (people / weather / house / waste,
 * with savedAt) via call("house_json"), so other Walker apps can show
 * house status without fetching Home Assistant themselves. Guarded by the
 * normal-level READ_DATA permission declared in the manifest.
 */
class WalkerInfoDataProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method != "house_json") return null
        val ctx = context ?: return emptyResult()
        val json = ctx.getSharedPreferences(
            HomeAssistantRepository.CACHE_PREFS, Context.MODE_PRIVATE
        ).getString(HomeAssistantRepository.CACHE_KEY, null) ?: return emptyResult()
        return Bundle().apply { putString("json", json) }
    }

    private fun emptyResult(): Bundle = Bundle().apply { putString("json", "{}") }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
