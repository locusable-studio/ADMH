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
        if (!isDirectory && !mkdirs()) {
            check(!isFile) { "ADMH 数据目录与同名文件冲突" }
            check(isDirectory) { "无法访问 ADMH 数据目录，请检查存储权限和可用空间" }
        }
    }
}
