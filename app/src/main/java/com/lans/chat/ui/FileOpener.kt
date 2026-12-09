package com.lans.chat.ui

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File

/**
 * 把应用私有目录里的文件交给系统应用打开。
 *
 * 走 FileProvider 而不是 `file://`：Android 7 起直接传 `file://` 会抛 FileUriExposedException，
 * 而且真给了路径也就等于绕过了权限模型。
 */
object FileOpener {

    private const val AUTHORITY_SUFFIX = ".fileprovider"

    fun openIntent(context: Context, file: File): Intent? {
        if (!file.exists() || !file.isFile) return null
        val authority = context.packageName + AUTHORITY_SUFFIX
        val uri = runCatching {
            FileProvider.getUriForFile(context, authority, file)
        }.getOrNull() ?: return null

        // 系统按扩展名给 MIME；拿不到就交给用户选应用
        val mime = context.contentResolver.getType(uri) ?: "application/octet-stream"
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
}
