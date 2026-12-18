package com.buildforge.app.core

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.zip.ZipInputStream

object ZipApkManager {

    /**
     * Safely extracts a full project ZIP into a private directory while blocking
     * Zip Slip / Path Traversal. Returns the detected project root directory.
     */
    fun extractProjectZipSafely(context: Context, zipFile: File): File {
        require(zipFile.isFile) { "ملف الأرشيف غير موجود" }
        val rootDir = File(context.cacheDir, "buildforge_proj_${System.currentTimeMillis()}")
        if (!rootDir.mkdirs()) {
            throw IllegalStateException("تعذر إنشاء مجلد مؤقت لفك الضغط")
        }
        val canonicalRoot = rootDir.canonicalPath + File.separator

        ZipInputStream(FileInputStream(zipFile)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val name = entry.name
                if (name.startsWith("/") || name.startsWith("\\")) {
                    throw SecurityException("مسار مطلق غير مسموح داخل الأرشيف: $name")
                }
                if (name.contains("..")) {
                    throw SecurityException("مسار خطر غير مسموح داخل الأرشيف: $name")
                }
                val outFile = File(rootDir, name)
                val canonicalOut = outFile.canonicalPath
                if (!canonicalOut.startsWith(canonicalRoot)) {
                    throw SecurityException("مسار خارج المجلد المسموح: $name")
                }
                if (entry.isDirectory) {
                    outFile.mkdirs()
                } else {
                    outFile.parentFile?.mkdirs()
                    FileOutputStream(outFile).use { out -> zis.copyTo(out) }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        // If the ZIP wraps everything in a single top-level folder, unwrap it.
        val children = rootDir.listFiles()?.filter { it.name != "__MACOSX" }.orEmpty()
        return if (children.size == 1 && children[0].isDirectory) {
            children[0]
        } else {
            rootDir
        }
    }

    /**
     * Safely extracts the first APK found inside a GitHub Actions artifact ZIP.
     */
    fun extractApkFromZip(context: Context, zipFile: File, baseName: String = "buildforge_apk"): File {
        require(zipFile.isFile) { "ملف الأرشيف غير موجود" }
        val tempDir = File(context.cacheDir, "buildforge_zip_${System.currentTimeMillis()}")
        if (!tempDir.mkdirs()) {
            throw IllegalStateException("تعذر إنشاء مجلد مؤقت لفك الضغط")
        }
        val canonicalRoot = tempDir.canonicalPath + File.separator
        var foundApk: File? = null

        ZipInputStream(FileInputStream(zipFile)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val name = entry.name
                if (name.startsWith("/") || name.startsWith("\\")) {
                    throw SecurityException("مسار مطلق غير مسموح داخل الأرشيف: $name")
                }
                if (name.contains("..")) {
                    throw SecurityException("مسار خطر غير مسموح داخل الأرشيف: $name")
                }
                val outFile = File(tempDir, name)
                val canonicalOut = outFile.canonicalPath
                if (!canonicalOut.startsWith(canonicalRoot)) {
                    throw SecurityException("مسار خارج المجلد المسموح: $name")
                }
                if (entry.isDirectory) {
                    outFile.mkdirs()
                } else {
                    outFile.parentFile?.mkdirs()
                    FileOutputStream(outFile).use { out -> zis.copyTo(out) }
                    if (outFile.name.endsWith(".apk", ignoreCase = true) && foundApk == null) {
                        foundApk = outFile
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        val extracted = foundApk ?: throw IllegalStateException("لم يتم العثور على ملف APK داخل حزمة البناء")
        val targetDir = File(context.cacheDir, "apks").apply { mkdirs() }
        val safeName = baseName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val destFile = File(targetDir, "${safeName}_${System.currentTimeMillis()}.apk")
        extracted.copyTo(destFile, overwrite = true)
        tempDir.deleteRecursively()
        return destFile
    }

    fun saveApkToDownloads(context: Context, apkFile: File, displayName: String): Uri {
        val safe = displayName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val fileName = if (safe.endsWith(".apk", true)) safe else "$safe.apk"
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, "application/vnd.android.package-archive")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("تعذر فتح مجلد التنزيلات للكتابة")
            context.contentResolver.openOutputStream(uri)?.use { out ->
                FileInputStream(apkFile).use { input -> input.copyTo(out) }
            } ?: throw IllegalStateException("تعذر حفظ الملف في مجلد التنزيلات")
            uri
        } else {
            val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            downloads.mkdirs()
            val target = File(downloads, fileName)
            apkFile.copyTo(target, overwrite = true)
            Uri.fromFile(target)
        }
    }

    fun shareApk(context: Context, apkFile: File, title: String) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/vnd.android.package-archive"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, title))
    }
}
