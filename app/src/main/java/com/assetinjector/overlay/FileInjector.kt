package com.assetinjector.overlay

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException

object FileInjector {

    const val TARGET_DIRECTORY_PATH =
        "/storage/emulated/0/Android/data/com.dts.freefireth/files/contentcache/Compulsory/android/gameassetbundles/avatar"

    const val TARGET_FILE_NAME = "assetindexer.he7vwt9iHoUNN1uqRVcYi1A0dWw~3D"

    const val ACTIVATE_ASSET_PATH = "activate/$TARGET_FILE_NAME"
    const val DEACTIVATE_ASSET_PATH = "deactivate/$TARGET_FILE_NAME"

    enum class InjectionMode(val assetPath: String, val labelAr: String) {
        ACTIVATE(ACTIVATE_ASSET_PATH, "تفعيل"),
        DEACTIVATE(DEACTIVATE_ASSET_PATH, "إلغاء التفعيل")
    }

    private const val PREFS_NAME = "injector_3sby_prefs"
    private const val KEY_SAF_TREE_URI = "saf_tree_uri"

    private val FULL_RELATIVE_SEGMENTS = listOf(
        "Android",
        "data",
        "com.dts.freefireth",
        "files",
        "contentcache",
        "Compulsory",
        "android",
        "gameassetbundles",
        "avatar"
    )

    sealed class InjectionResult {
        data class Success(
            val mode: InjectionMode,
            val targetPath: String,
            val bytesWritten: Long,
            val replacedExisting: Boolean
        ) : InjectionResult()

        data class AssetMissing(val mode: InjectionMode, val assetPath: String) : InjectionResult()
        data class NeedsSafPermission(val mode: InjectionMode, val reason: String) : InjectionResult()
        data class ScopedStorageRestricted(val targetPath: String, val reason: String) : InjectionResult()
        data class IoError(val targetPath: String, val reason: String) : InjectionResult()
    }

    fun getTargetFilePath(): String = "$TARGET_DIRECTORY_PATH/$TARGET_FILE_NAME"

    fun isSourceAssetPresent(context: Context, mode: InjectionMode): Boolean {
        return try {
            context.assets.open(mode.assetPath).use { true }
        } catch (_: IOException) {
            false
        }
    }

    fun hasAllFilesAccess(): Boolean = Environment.isExternalStorageManager()

    fun saveSafTreeUri(context: Context, uri: Uri) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_SAF_TREE_URI, uri.toString())
            .apply()
    }

    fun getSavedSafTreeUri(context: Context): Uri? {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_SAF_TREE_URI, null) ?: return null
        val uri = Uri.parse(raw)
        val hasPersisted = context.contentResolver.persistedUriPermissions.any {
            it.uri == uri && it.isWritePermission
        }
        return if (hasPersisted) uri else null
    }

    fun getInitialSafUri(): Uri {
        val gameDir = File("/storage/emulated/0/Android/data/com.dts.freefireth")
        val docId = if (gameDir.exists()) {
            "primary:Android/data/com.dts.freefireth"
        } else {
            "primary:Android/data"
        }
        return DocumentsContract.buildDocumentUri(
            "com.android.externalstorage.documents",
            docId
        )
    }

    fun injectAsset(context: Context, mode: InjectionMode): InjectionResult {
        if (!isSourceAssetPresent(context, mode)) {
            return InjectionResult.AssetMissing(mode, mode.assetPath)
        }

        // 1. Try direct File API first
        val directResult = tryDirectFileInjection(context, mode)
        if (directResult is InjectionResult.Success || directResult is InjectionResult.AssetMissing) {
            return directResult
        }

        // 2. If Android 12 Scoped Storage blocks direct File access to Android/data, use official SAF DocumentFile
        val safUri = getSavedSafTreeUri(context)
        if (safUri != null) {
            return trySafDocumentInjection(context, safUri, mode)
        }

        return if (directResult is InjectionResult.ScopedStorageRestricted) {
            InjectionResult.NeedsSafPermission(
                mode = mode,
                reason = "يلزم اختيار مجلد بيانات اللعبة مرة واحدة للسماح بالكتابة داخل Android/data."
            )
        } else {
            directResult
        }
    }

    private fun tryDirectFileInjection(context: Context, mode: InjectionMode): InjectionResult {
        val targetDir = File(TARGET_DIRECTORY_PATH)
        val targetFile = File(targetDir, TARGET_FILE_NAME)
        val targetPath = targetFile.absolutePath

        val assetStream = try {
            context.assets.open(mode.assetPath)
        } catch (_: FileNotFoundException) {
            return InjectionResult.AssetMissing(mode, mode.assetPath)
        } catch (_: IOException) {
            return InjectionResult.AssetMissing(mode, mode.assetPath)
        }

        return assetStream.use { input ->
            try {
                if (!targetDir.exists()) {
                    val created = targetDir.mkdirs()
                    if (!created && !targetDir.exists()) {
                        return@use InjectionResult.ScopedStorageRestricted(
                            targetPath = targetPath,
                            reason = "تعذر إنشاء مجلد الهدف داخل Android/data بسبب قيود Android 12."
                        )
                    }
                }

                if (!targetDir.isDirectory || !targetDir.canWrite()) {
                    return@use InjectionResult.ScopedStorageRestricted(
                        targetPath = targetPath,
                        reason = "قيود Android 12 تمنع الكتابة المباشرة في Android/data."
                    )
                }

                // Delete any existing file with the same name first
                val existedBefore = targetFile.exists()
                if (existedBefore) {
                    val deleted = if (targetFile.isDirectory) {
                        targetFile.deleteRecursively()
                    } else {
                        targetFile.delete()
                    }
                    if (!deleted && targetFile.exists()) {
                        return@use InjectionResult.ScopedStorageRestricted(
                            targetPath = targetPath,
                            reason = "تعذر حذف الملف الموجود بنفس الاسم داخل Android/data."
                        )
                    }
                }

                var totalBytes = 0L
                FileOutputStream(targetFile, false).use { output ->
                    val buffer = ByteArray(8192)
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        totalBytes += read
                    }
                    output.flush()
                    try {
                        output.fd.sync()
                    } catch (_: IOException) {
                    }
                }

                InjectionResult.Success(
                    mode = mode,
                    targetPath = targetPath,
                    bytesWritten = totalBytes,
                    replacedExisting = existedBefore
                )
            } catch (e: SecurityException) {
                InjectionResult.ScopedStorageRestricted(
                    targetPath = targetPath,
                    reason = e.localizedMessage ?: "تم رفض الوصول بواسطة قيود Android 12."
                )
            } catch (e: IOException) {
                val msg = e.message.orEmpty()
                val isAccessDenied = msg.contains("Permission denied", ignoreCase = true) ||
                    msg.contains("EACCES", ignoreCase = true) ||
                    msg.contains("EPERM", ignoreCase = true) ||
                    msg.contains("Operation not permitted", ignoreCase = true) ||
                    msg.contains("Read-only", ignoreCase = true)

                if (isAccessDenied) {
                    InjectionResult.ScopedStorageRestricted(
                        targetPath = targetPath,
                        reason = "تم حظر الكتابة المباشرة في Android/data ($msg)."
                    )
                } else {
                    InjectionResult.IoError(
                        targetPath = targetPath,
                        reason = e.localizedMessage ?: "فشل غير متوقع أثناء كتابة الملف."
                    )
                }
            }
        }
    }

    private fun trySafDocumentInjection(
        context: Context,
        treeUri: Uri,
        mode: InjectionMode
    ): InjectionResult {
        val targetPath = getTargetFilePath()
        return try {
            val rootDoc = DocumentFile.fromTreeUri(context, treeUri)
                ?: return InjectionResult.NeedsSafPermission(mode, "تعذر قراءة المجلد المختار، يرجى إعادة اختياره.")

            val remainingSegments = resolveRemainingSegments(treeUri)
            var currentDir = rootDoc

            for (segment in remainingSegments) {
                val next = currentDir.findFile(segment)
                currentDir = if (next != null && next.isDirectory) {
                    next
                } else {
                    currentDir.createDirectory(segment)
                        ?: return InjectionResult.ScopedStorageRestricted(
                            targetPath = targetPath,
                            reason = "تعذر إنشاء المجلد الفرعي ($segment) عبر صلاحية المجلد."
                        )
                }
            }

            // Delete existing file with the same name first
            val existing = currentDir.findFile(TARGET_FILE_NAME)
            val existedBefore = existing != null
            if (existing != null && !existing.delete()) {
                return InjectionResult.ScopedStorageRestricted(
                    targetPath = targetPath,
                    reason = "تعذر حذف الملف القديم الموجود بنفس الاسم."
                )
            }

            val createdFile = currentDir.createFile("application/x-unknown", TARGET_FILE_NAME)
                ?: return InjectionResult.IoError(
                    targetPath = targetPath,
                    reason = "تعذر إنشاء الملف داخل مجلد الهدف."
                )

            if (createdFile.name != TARGET_FILE_NAME) {
                createdFile.renameTo(TARGET_FILE_NAME)
            }

            var totalBytes = 0L
            context.assets.open(mode.assetPath).use { input ->
                val outStream = context.contentResolver.openOutputStream(createdFile.uri, "wt")
                    ?: return InjectionResult.IoError(
                        targetPath = targetPath,
                        reason = "تعذر فتح مجرى الكتابة للملف."
                    )
                outStream.use { output ->
                    val buffer = ByteArray(8192)
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        totalBytes += read
                    }
                    output.flush()
                }
            }

            InjectionResult.Success(
                mode = mode,
                targetPath = targetPath,
                bytesWritten = totalBytes,
                replacedExisting = existedBefore
            )
        } catch (_: SecurityException) {
            InjectionResult.NeedsSafPermission(
                mode = mode,
                reason = "انتهت صلاحية المجلد، يرجى إعادة اختياره لمنح الوصول."
            )
        } catch (e: IOException) {
            InjectionResult.IoError(
                targetPath = targetPath,
                reason = e.localizedMessage ?: "فشل الكتابة عبر SAF."
            )
        }
    }

    private fun resolveRemainingSegments(treeUri: Uri): List<String> {
        val docId = try {
            DocumentsContract.getTreeDocumentId(treeUri)
        } catch (_: Exception) {
            ""
        }
        val cleanPath = docId.substringAfter(':', "").trim('/')
        if (cleanPath.isEmpty()) return FULL_RELATIVE_SEGMENTS

        val grantedSegments = cleanPath.split('/').filter { it.isNotEmpty() }
        if (grantedSegments.size >= FULL_RELATIVE_SEGMENTS.size) {
            return emptyList()
        }

        val lastGranted = grantedSegments.lastOrNull() ?: return FULL_RELATIVE_SEGMENTS
        val matchIndex = FULL_RELATIVE_SEGMENTS.indexOfFirst {
            it.equals(lastGranted, ignoreCase = true)
        }
        return if (matchIndex != -1) {
            FULL_RELATIVE_SEGMENTS.drop(matchIndex + 1)
        } else {
            FULL_RELATIVE_SEGMENTS
        }
    }
}
