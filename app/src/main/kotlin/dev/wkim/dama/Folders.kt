package dev.wkim.dama

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.widget.Toast
import dev.wkim.dama.core.FolderPath
import java.io.File
import java.io.IOException

/** 저장 위치. [tree]가 null이면 내장 메모리의 Download. */
data class Folder(val tree: Uri?) {
    companion object {
        val DOWNLOAD = Folder(null)
    }
}

object Folders {
    const val PICK = 10
    private const val KEY = "folder"
    private const val STORAGE = "com.android.externalstorage.documents"
    private const val ACCESS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    private fun prefs(context: Context) = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun default(context: Context): Folder =
        prefs(context).getString(KEY, null)?.let { Folder(Uri.parse(it)) } ?: Folder.DOWNLOAD

    fun setDefault(context: Context, folder: Folder) =
        prefs(context).edit().putString(KEY, folder.tree?.toString()).apply()

    fun label(context: Context, folder: Folder): String {
        val tree = folder.tree ?: return "Download"
        val id = DocumentsContract.getTreeDocumentId(tree)
        if (tree.authority != STORAGE) return id.substringAfterLast('/').substringAfterLast(':')
        val place = FolderPath.of(id)
        if (place.volume == FolderPath.Volume.INTERNAL && place.path.isNotEmpty()) return place.path
        val volume = context.getString(
            if (place.volume == FolderPath.Volume.INTERNAL) R.string.volume_internal else R.string.volume_sd
        )
        return listOf(volume, place.path).filter { it.isNotEmpty() }.joinToString("/")
    }

    /** 폴더가 지워졌거나 권한이 사라졌으면 false. */
    fun usable(context: Context, folder: Folder): Boolean {
        val tree = folder.tree ?: return true
        val resolver = context.contentResolver
        if (resolver.persistedUriPermissions.none { it.uri == tree && it.isWritePermission }) return false
        return runCatching {
            resolver.query(root(tree), arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null)
                ?.use { it.moveToFirst() } ?: false
        }.getOrDefault(false)
    }

    /**
     * Download, 전에 고른 폴더들, 새 폴더 고르기를 보여 준다.
     * 새 폴더는 [Activity.onActivityResult]에 [PICK]으로 돌아오니 [picked]로 읽는다.
     */
    fun choose(activity: Activity, title: Int, current: Folder, onPick: (Folder) -> Unit) {
        val known = activity.contentResolver.persistedUriPermissions
            .filter { it.isWritePermission }
            .sortedByDescending { it.persistedTime }
            .map { Folder(it.uri) }
        val folders = (listOf(Folder.DOWNLOAD) + known.take(6) + current).distinct()
        AlertDialog.Builder(activity)
            .setTitle(title)
            .setSingleChoiceItems(
                folders.map { label(activity, it) }.toTypedArray(), folders.indexOf(current),
            ) { dialog, i ->
                dialog.dismiss()
                onPick(folders[i])
            }
            .setNeutralButton(R.string.folder_other) { _, _ ->
                try {
                    activity.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(ACCESS), PICK)
                } catch (e: ActivityNotFoundException) {
                    Toast.makeText(activity, R.string.folder_no_picker, Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton(R.string.close, null)
            .show()
    }

    /** 고른 폴더를 앱을 다시 켜도 쓸 수 있게 권한을 보관한다. */
    fun picked(context: Context, data: Intent?): Folder? {
        val tree = data?.data ?: return null
        return runCatching {
            context.contentResolver.takePersistableUriPermission(tree, ACCESS)
            Folder(tree)
        }.getOrNull()
    }

    /** 완성된 파일을 저장 위치나 그 안의 [subfolder]로 옮긴다. 이름이 겹치면 시스템이 (1)을 붙인다. */
    fun save(context: Context, folder: Folder, file: File, name: String, mime: String, subfolder: String? = null): Uri =
        if (folder.tree == null) saveToDownload(context, file, name, mime, subfolder)
        else saveToTree(context, folder.tree, file, name, mime, subfolder)

    fun nameOf(context: Context, uri: Uri): String? =
        context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }

    private fun saveToDownload(context: Context, file: File, name: String, mime: String, subfolder: String?): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(
                MediaStore.MediaColumns.RELATIVE_PATH,
                listOfNotNull(Environment.DIRECTORY_DOWNLOADS, subfolder).joinToString("/"),
            )
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("cannot create the file in Download")
        try {
            write(context, file, uri)
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        return uri
    }

    private fun saveToTree(
        context: Context, tree: Uri, file: File, name: String, mime: String, subfolder: String?,
    ): Uri {
        val resolver = context.contentResolver
        val parent = if (subfolder == null) root(tree) else child(context, tree, subfolder)
        val uri = DocumentsContract.createDocument(resolver, parent, mime, name)
            ?: throw IOException("cannot create the file in the chosen folder")
        try {
            write(context, file, uri)
        } catch (e: Exception) {
            runCatching { DocumentsContract.deleteDocument(resolver, uri) }
            throw e
        }
        // 음악 앱과 갤러리에 바로 보이게 한다.
        if (tree.authority == STORAGE) {
            FolderPath.of(DocumentsContract.getTreeDocumentId(tree))
                .file(listOfNotNull(subfolder, nameOf(context, uri) ?: name).joinToString("/"))?.let {
                MediaScannerConnection.scanFile(context.applicationContext, arrayOf(it), arrayOf(mime), null)
            }
        }
        return uri
    }

    /** 이름이 같은 하위 폴더가 있으면 그것을 쓰고, 없으면 만든다. */
    private fun child(context: Context, tree: Uri, name: String): Uri {
        val resolver = context.contentResolver
        val list = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val columns = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        resolver.query(list, columns, null, null, null)?.use {
            while (it.moveToNext()) {
                if (it.getString(1) == name && it.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) {
                    return DocumentsContract.buildDocumentUriUsingTree(tree, it.getString(0))
                }
            }
        }
        return DocumentsContract.createDocument(resolver, root(tree), DocumentsContract.Document.MIME_TYPE_DIR, name)
            ?: throw IOException("cannot create the folder")
    }

    private fun write(context: Context, file: File, uri: Uri) {
        val out = context.contentResolver.openOutputStream(uri) ?: throw IOException("cannot write the file")
        out.use { o -> file.inputStream().use { it.copyTo(o, 1 shl 18) } }
    }

    private fun root(tree: Uri): Uri =
        DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
}
