package com.spektra.latent.integration

import com.spektra.latent.i18n.tr
import com.spektra.latent.R

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import com.spektra.latent.plugin.ToolResult
import java.security.MessageDigest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** An explicit Android component pinned to its APK signer. Only JSON crosses the process boundary. */
internal class ExtensionService(private val context: Context, val component: ComponentName, val sha256: String) {
    private val slots = Semaphore(1)

    @Suppress("DEPRECATION")
    fun verify(): Int {
        val pm = context.packageManager
        val intent = Intent(ACTION).setPackage(component.packageName)
        val service = pm.queryIntentServices(intent, 0).firstOrNull {
            it.serviceInfo.packageName == component.packageName && it.serviceInfo.name == component.className
        }?.serviceInfo ?: error(tr(R.string.ui_1110, (component.packageName)))
        require(service.exported && service.enabled && service.applicationInfo.enabled && service.applicationInfo.uid != android.os.Process.myUid()) {
            "插件服务必须在单独安装的 Android 应用中启用。"
        }
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val pkg = pm.getPackageInfo(component.packageName, flags)
        val signers = if (Build.VERSION.SDK_INT >= 28) pkg.signingInfo?.apkContentsSigners else pkg.signatures
        require(signers?.size == 1 && digest(signers[0].toByteArray()) == sha256) { tr(R.string.ui_1112) }
        return service.applicationInfo.uid
    }

    suspend fun call(name: String, input: JSONObject): ToolResult {
        val json = input.toString()
        if (json.length > MAX_JSON) return ToolResult.error("插件参数过长。")
        if (!slots.tryAcquire()) return ToolResult.error("插件正在执行一项操作，请稍后重试。")
        try {
            val uid = withContext(Dispatchers.IO) { verify() }
            return withContext(Dispatchers.Main.immediate) {
                val answer = CompletableDeferred<ToolResult>()
                val reply = Messenger(Handler(Looper.getMainLooper()) { message ->
                    if (message.what == RESULT && message.sendingUid == uid && !answer.isCompleted) {
                        val result = runCatching {
                            val payload = message.data.getString("json").orEmpty()
                            require(payload.length in 1..MAX_JSON)
                            val body = JSONObject(payload)
                            if (body.opt("error") is String) ToolResult.error(body.getString("error"))
                            else ToolResult.json(body.getJSONObject("result"))
                        }.getOrElse { ToolResult.error(tr(R.string.ui_1115)) }
                        answer.complete(result)
                    }
                    true
                })
                val connection = object : ServiceConnection {
                    override fun onServiceConnected(name_: ComponentName, binder: IBinder) {
                        if (answer.isCompleted) return
                        if (name_ != component) { answer.complete(ToolResult.error(tr(R.string.ui_1116))); return }
                        runCatching {
                            Messenger(binder).send(Message.obtain(null, INVOKE).apply {
                                data = Bundle().apply { putInt("api", 1); putString("tool", name); putString("json", json) }
                                replyTo = reply
                            })
                        }.onFailure { answer.complete(ToolResult.error("无法向插件发送请求。")) }
                    }
                    override fun onServiceDisconnected(name: ComponentName) { failed() }
                    override fun onBindingDied(name: ComponentName) { failed() }
                    override fun onNullBinding(name: ComponentName) { failed() }
                    private fun failed() { answer.complete(ToolResult.error(tr(R.string.ui_1118))) }
                }
                var attempted = false
                try {
                    val intent = Intent(ACTION).setComponent(component)
                    attempted = true
                    if (!context.bindService(intent, connection, Context.BIND_AUTO_CREATE)) ToolResult.error(tr(R.string.ui_1119))
                    else withTimeoutOrNull(15_000) { answer.await() } ?: ToolResult.error(tr(R.string.ui_1120))
                } finally {
                    answer.cancel()
                    if (attempted) runCatching { context.unbindService(connection) }
                }
            }
        } finally {
            slots.release()
        }
    }

    companion object {
        const val ACTION = "com.spektra.latent.plugin.TOOL_SERVICE_V1"
        const val INVOKE = 1
        const val RESULT = 2
        private const val MAX_JSON = 16_384
        private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
