package com.lladlam.melox.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.widget.Toast
import com.lladlam.melox.core.sync.webdav.WebDavAccountProfileStore
import com.lladlam.melox.core.sync.webdav.WebDavSyncManager

/**
 * 仅 debug 构建的测试辅助：用 adb 广播直接写入 WebDAV 配置。
 *
 * adb shell am broadcast -a com.lladlam.melox.debug.SET_WEBDAV_CONFIG \
 *   --es url "http://127.0.0.1:9988" --es user test --es pass test --es basePath backup
 *
 * release 构建不含本文件（src/debug 只进 debug variant）。
 */
class WebDavTestConfigReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val url = intent.getStringExtra("url") ?: run {
            Toast.makeText(context, "missing url extra", Toast.LENGTH_SHORT).show()
            return
        }
        val user = intent.getStringExtra("user") ?: run {
            Toast.makeText(context, "missing user extra", Toast.LENGTH_SHORT).show()
            return
        }
        val pass = intent.getStringExtra("pass") ?: ""
        val basePath = intent.getStringExtra("basePath") ?: ""
        val storage = WebDavSyncManager.get(context).storage()
        storage.saveConfiguration(url, user, pass, basePath)
        WebDavAccountProfileStore.rememberActiveUsername(context, user.trim())
        Toast.makeText(context, "WebDAV config saved: $url / $user / $basePath", Toast.LENGTH_LONG).show()
    }
}
