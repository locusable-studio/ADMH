package com.locusable.admh.data

import android.content.Context
import android.os.Environment
import java.io.File

internal object AppStorage {
    fun available() = Environment.isExternalStorageManager()
    fun available(context: Context) = usesPrivateStorage(context) || available()

    private fun usesPrivateStorage(context: Context) = context.filesDir != context.applicationContext.filesDir

    fun path(context: Context, category: String): File {
        val root = if (usesPrivateStorage(context)) File(context.filesDir, "ADMH")
            else File(Environment.getExternalStorageDirectory(), "ADMH")
        return File(root, category)
    }

    fun directory(context: Context, category: String): File = path(context, category).apply {
        check(isDirectory || mkdirs()) { "无法访问 ADMH 数据目录，请授予所有文件访问权限" }
    }
}
