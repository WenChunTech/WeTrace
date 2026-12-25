package com.wetrace.app.ui.export

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import android.provider.DocumentsContract
import android.widget.Toast
import com.wetrace.app.data.model.ExportRecord

/** 打开、分享已经写入 MediaStore 的导出文件，或在系统文件管理器中定位导出目录。 */
object ExportActions {
    private const val EXTERNAL_STORAGE_AUTHORITY = "com.android.externalstorage.documents"
    private const val MIME_DIRECTORY = "vnd.android.document/directory"
    private const val EXPORT_DOCUMENT_ID = "primary:Download/WeTrace"
    private const val DOWNLOAD_DOCUMENT_ID = "primary:Download"
    private const val DOCUMENTS_UI_PACKAGE = "com.android.documentsui"
    private const val DOCUMENTS_UI_ACTIVITY = "com.android.documentsui.files.FilesActivity"
    private const val COLOROS_FILE_MANAGER_PACKAGE = "com.coloros.filemanager"

    fun open(context: Context, record: ExportRecord) {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(record.uri.toUri(), record.format.mimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching {
            context.startActivity(Intent.createChooser(intent, "打开导出文件").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure {
            Toast.makeText(context, "没有找到可以打开该文件的应用，请到“下载/WeTrace”中查看", Toast.LENGTH_LONG).show()
        }
    }

    fun share(context: Context, record: ExportRecord) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = record.format.mimeType
            putExtra(Intent.EXTRA_STREAM, record.uri.toUri())
            putExtra(Intent.EXTRA_SUBJECT, record.fileName)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching {
            context.startActivity(Intent.createChooser(intent, "分享导出文件"))
        }.onFailure {
            Toast.makeText(context, "没有找到可以分享该文件的应用", Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * 在系统文件管理器中打开导出目录（下载/WeTrace）。
     * 优先显式启动系统文档界面（DocumentsUI）以避开第三方网盘的目录选择器；
     * 不支持时回退到 Download 目录、手机自带文件管理器与文字提示。
     */
    fun openFolder(context: Context, record: ExportRecord? = null) {
        if (openDirectory(context, EXPORT_DOCUMENT_ID)) return
        if (openDirectory(context, DOWNLOAD_DOCUMENT_ID)) {
            Toast.makeText(context, "请进入 WeTrace 文件夹查看导出文件", Toast.LENGTH_SHORT).show()
            return
        }
        if (openSystemFileManager(context)) {
            Toast.makeText(context, "请在“下载/WeTrace”中查看导出文件", Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(context, "无法打开文件管理器，请手动到“下载/WeTrace”中查看", Toast.LENGTH_LONG).show()
    }

    private fun openDirectory(context: Context, documentId: String): Boolean {
        val uri = DocumentsContract.buildDocumentUri(EXTERNAL_STORAGE_AUTHORITY, documentId)
        // 目录 URI 由系统文档提供方自己打开，不需要（也不能）由本应用授予读权限。
        val explicit = Intent(Intent.ACTION_VIEW).apply {
            setClassName(DOCUMENTS_UI_PACKAGE, DOCUMENTS_UI_ACTIVITY)
            setDataAndType(uri, MIME_DIRECTORY)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStart(context, explicit)) return true
        val implicit = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, MIME_DIRECTORY)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return tryStart(context, implicit)
    }

    private fun openSystemFileManager(context: Context): Boolean {
        val launchIntent = context.packageManager.getLaunchIntentForPackage(COLOROS_FILE_MANAGER_PACKAGE)
        if (launchIntent != null) {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (tryStart(context, launchIntent)) return true
        }
        return false
    }

    private fun tryStart(context: Context, intent: Intent): Boolean = try {
        context.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    } catch (_: RuntimeException) {
        false
    }
}
