package com.walker.walkerinfo

import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import java.util.concurrent.CompletableFuture

/**
 * One-tap suite grants through Shizuku, mirroring Walker Climate/Capsule:
 * request Shizuku access, then `pm grant` every runtime permission declared
 * by all Walker apps in one `;`-joined shell chain (cross-app first so a
 * missing app no-ops, own grants last).
 */
object SuiteGrants {
    private const val TAG = "WalkerInfo"
    private const val REQUEST_CODE = 1001
    private const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile private var listenerRegistered = false

    /** Runs on the main thread after a permission-request-triggered grant-all completes. */
    @Volatile var onDone: (() -> Unit)? = null

    private val newProcessMethod by lazy {
        Shizuku::class.java.getDeclaredMethod(
            "newProcess",
            Array<String>::class.java,
            Array<String>::class.java,
            String::class.java,
        ).apply { isAccessible = true }
    }

    fun isInstalled(context: Context): Boolean =
        runCatching { context.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0) }.isSuccess

    fun isRunning(): Boolean =
        runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    fun hasPermission(): Boolean =
        isRunning() && runCatching {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)

    fun ensureListener(context: Context) {
        if (listenerRegistered) return
        synchronized(this) {
            if (listenerRegistered) return
            listenerRegistered = true
        }
        val app = context.applicationContext
        runCatching {
            Shizuku.addRequestPermissionResultListener { _, grantResult ->
                if (grantResult == PackageManager.PERMISSION_GRANTED) {
                    scope.launch {
                        runCatching { runChain(app) }
                        android.os.Handler(android.os.Looper.getMainLooper()).post { onDone?.invoke() }
                    }
                }
            }
        }.onFailure { Log.w(TAG, "could not register Shizuku permission listener: ${it.message}") }
    }

    /** Request Shizuku permission (chain runs on grant) or run the chain now if already granted. */
    fun grantAll(context: Context): Boolean {
        ensureListener(context)
        if (!isInstalled(context)) return false
        if (hasPermission()) {
            scope.launch { runCatching { runChain(context.applicationContext) } }
            return true
        }
        if (!isRunning()) return false
        runCatching { Shizuku.requestPermission(REQUEST_CODE) }
            .onFailure { Log.w(TAG, "Shizuku permission request failed: ${it.message}") }
        return true
    }

    suspend fun runChain(context: Context): Result<String> = withContext(Dispatchers.IO) {
        if (!hasPermission()) {
            return@withContext Result.failure(IllegalStateException("Shizuku permission not granted"))
        }
        runCatching {
            val process = newProcessMethod.invoke(null, arrayOf("sh", "-c", CHAIN), null, null) as Process
            val stdout = CompletableFuture.supplyAsync { process.inputStream.bufferedReader().use { it.readText() } }
            val stderr = CompletableFuture.supplyAsync { process.errorStream.bufferedReader().use { it.readText() } }
            val exit = process.waitFor()
            val out = stdout.get().trim()
            val err = stderr.get().trim()
            if (exit != 0) throw RuntimeException("shell exit $exit: $err $out".trim())
            out
        }
    }

    private const val CHAIN =
        "pm grant com.walker.walkercapsule android.permission.POST_NOTIFICATIONS; " +
        "pm grant com.walker.walkercapsule android.permission.READ_CALENDAR; " +
        "pm grant com.walker.walkercapsule android.permission.READ_CONTACTS; " +
        "pm grant com.walker.walkercapsule android.permission.READ_CALL_LOG; " +
        "pm grant com.walker.walkercapsule android.permission.WRITE_CALL_LOG; " +
        "pm grant com.walker.walkercapsule android.permission.BLUETOOTH_CONNECT; " +
        "pm grant com.walker.walkercapsule android.permission.ACCESS_LOCAL_NETWORK; " +
        "pm grant com.walker.walkercapsule android.permission.WRITE_SECURE_SETTINGS; " +
        "pm grant com.walker.walkerclimate android.permission.POST_NOTIFICATIONS; " +
        "pm grant com.walker.walkerclimate android.permission.ACCESS_COARSE_LOCATION; " +
        "pm grant com.walker.walkerclimate android.permission.ACCESS_FINE_LOCATION; " +
        "pm grant com.walker.walkerclimate android.permission.ACCESS_BACKGROUND_LOCATION; " +
        "pm grant com.walker.walkerclimate android.permission.CAMERA; " +
        "pm grant com.walker.walkerfrigdroid android.permission.ACCESS_LOCAL_NETWORK; " +
        "pm grant com.walker.walkerfrigdroid android.permission.RECORD_AUDIO; " +
        "appops set com.walker.walkerfrigdroid REQUEST_INSTALL_PACKAGES allow; " +
        "pm grant com.walker.callanswer android.permission.POST_NOTIFICATIONS; " +
        "pm grant com.walker.callanswer android.permission.READ_PHONE_STATE; " +
        "pm grant com.walker.callanswer android.permission.READ_CALL_LOG; " +
        "pm grant com.walker.callanswer android.permission.READ_CONTACTS; " +
        "pm grant com.walker.callanswer android.permission.READ_MEDIA_AUDIO; " +
        "pm grant com.walker.callanswer android.permission.READ_EXTERNAL_STORAGE; " +
        "pm grant com.walker.callanswer android.permission.WRITE_EXTERNAL_STORAGE; " +
        "pm grant com.walker.callanswer android.permission.WRITE_SECURE_SETTINGS; " +
        "appops set com.walker.callanswer POST_NOTIFICATION allow; " +
        "appops set com.walker.callanswer REQUEST_INSTALL_PACKAGES allow; " +
        "pm grant com.walker.callvalet android.permission.ANSWER_PHONE_CALLS; " +
        "pm grant com.walker.callvalet android.permission.POST_NOTIFICATIONS; " +
        "pm grant com.walker.callvalet android.permission.READ_CALENDAR; " +
        "pm grant com.walker.callvalet android.permission.READ_CALL_LOG; " +
        "pm grant com.walker.callvalet android.permission.READ_CONTACTS; " +
        "pm grant com.walker.callvalet android.permission.READ_PHONE_NUMBERS; " +
        "pm grant com.walker.callvalet android.permission.READ_PHONE_STATE; " +
        "pm grant com.walker.callvalet android.permission.READ_SMS; " +
        "pm grant com.walker.callvalet android.permission.RECEIVE_MMS; " +
        "pm grant com.walker.callvalet android.permission.RECEIVE_SMS; " +
        "pm grant com.walker.callvalet android.permission.SEND_SMS; " +
        "appops set com.walker.callvalet REQUEST_INSTALL_PACKAGES allow; " +
        "appops set com.walker.callvalet SCHEDULE_EXACT_ALARM allow; " +
        "pm grant com.walker.walkerpkm android.permission.RECORD_AUDIO; " +
        "appops set com.walker.walkerpkm REQUEST_INSTALL_PACKAGES allow; " +
        "pm grant com.walker.walkerinfo android.permission.POST_NOTIFICATIONS; " +
        "pm grant com.walker.walkerinfo android.permission.READ_CONTACTS; " +
        "pm grant com.walker.walkerinfo com.walker.walkerclimate.permission.READ_WEATHER; " +
        "appops set com.walker.walkerinfo REQUEST_INSTALL_PACKAGES allow" 

}
