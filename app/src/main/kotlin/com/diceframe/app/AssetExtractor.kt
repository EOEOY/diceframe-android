package com.diceframe.app

import android.content.Context
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipInputStream

object AssetExtractor {
    private const val ASSET_ZIP = "diceframe_assets.zip"
    private const val ASSET_SHA = "diceframe_assets.sha256"
    private const val STAMP_FILE = ".assets.sha256"

    fun ensureExtracted(context: Context, onProgress: (String) -> Unit): File {
        val targetDir = File(context.filesDir, "app_root")
        val expectedSha = context.assets.open(ASSET_SHA).bufferedReader().use { it.readText().trim() }
        val stampFile = File(targetDir, STAMP_FILE)

        if (targetDir.isDirectory && stampFile.isFile) {
            val installedSha = runCatching { stampFile.readText().trim() }.getOrDefault("")
            val indexHtml = File(targetDir, "static-v3/index.html")
            if (installedSha == expectedSha && indexHtml.isFile) {
                return targetDir
            }
        }

        onProgress(HostStrings.t("extracting_assets"))
        val stagingDir = File(context.filesDir, "app_root_staging")
        if (stagingDir.exists()) {
            stagingDir.deleteRecursively()
        }
        stagingDir.mkdirs()

        val canonicalStaging = stagingDir.canonicalPath + File.separator
        val buffer = ByteArray(64 * 1024)
        var extractedCount = 0

        context.assets.open(ASSET_ZIP).use { raw ->
            ZipInputStream(BufferedInputStream(raw, 64 * 1024)).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    val outFile = File(stagingDir, entry.name)
                    val canonicalOut = outFile.canonicalPath
                    if (!canonicalOut.startsWith(canonicalStaging)) {
                        throw SecurityException("Blocked zip-slip entry: ${entry.name}")
                    }
                    if (entry.isDirectory) {
                        outFile.mkdirs()
                    } else {
                        outFile.parentFile?.mkdirs()
                        FileOutputStream(outFile).use { fos ->
                            while (true) {
                                val read = zis.read(buffer)
                                if (read <= 0) break
                                fos.write(buffer, 0, read)
                            }
                        }
                        extractedCount++
                        if (extractedCount % 400 == 0) {
                            onProgress(HostStrings.t("extracting_count", extractedCount))
                        }
                    }
                    zis.closeEntry()
                }
            }
        }

        File(stagingDir, STAMP_FILE).writeText(expectedSha)

        val backupDir = File(context.filesDir, "app_root_old")
        if (backupDir.exists()) backupDir.deleteRecursively()
        if (targetDir.exists()) {
            if (!targetDir.renameTo(backupDir)) {
                targetDir.deleteRecursively()
            }
        }
        if (!stagingDir.renameTo(targetDir)) {
            throw IllegalStateException("Failed to promote extracted assets to ${targetDir.absolutePath}")
        }
        if (backupDir.exists()) backupDir.deleteRecursively()

        return targetDir
    }
}
