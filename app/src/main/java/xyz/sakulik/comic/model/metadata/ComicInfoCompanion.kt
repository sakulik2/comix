package xyz.sakulik.comic.model.metadata

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import java.io.File

/**
 * 漫画文件同级的 ComicInfo.xml（ComicRack 的"伴生文件"）。
 *
 * 写入器与解析器共用这里的查找逻辑，保证写出的伴生文件能被读回。
 */
object ComicInfoCompanion {

    const val FILE_NAME = "ComicInfo.xml"

    /**
     * 定位漫画文件同级的 ComicInfo.xml。
     *
     * @param create 为 true 且文件不存在时，在 SAF 目录里新建一个空文档
     * @return 找不到（且未要求创建）时返回 null
     */
    fun locate(context: Context, comicUri: Uri, create: Boolean): Uri? {
        if (comicUri.scheme == "content") return locateInDocuments(context, comicUri, create)
        return locateNextToFile(comicUri)
    }

    /** 读取伴生 XML 的输入流；超过元数据上限时由调用方截断 */
    fun open(context: Context, xmlUri: Uri) = context.contentResolver.openInputStream(xmlUri)

    private fun locateNextToFile(comicUri: Uri): Uri? {
        val path = comicUri.path ?: return null
        val file = File(path)
        val sibling = File(file.parentFile ?: return null, FILE_NAME)
        return if (sibling.exists()) Uri.fromFile(sibling) else null
    }

    private fun locateInDocuments(context: Context, comicUri: Uri, create: Boolean): Uri? {
        if (!DocumentsContract.isDocumentUri(context, comicUri)) return null
        val documentId = DocumentsContract.getDocumentId(comicUri)
        val parentDocumentId = documentId.substringBeforeLast("/", "")
            .takeIf { documentId.contains("/") }

        val treeUri = context.contentResolver.persistedUriPermissions
            .map { it.uri }
            .firstOrNull { candidate ->
                candidate.authority == comicUri.authority &&
                    runCatching {
                        documentId.startsWith(DocumentsContract.getTreeDocumentId(candidate))
                    }.getOrDefault(false)
            } ?: return null

        val treeDocId = runCatching {
            DocumentsContract.getTreeDocumentId(treeUri)
        }.getOrNull() ?: return null
        val targetParent = parentDocumentId ?: treeDocId

        val existing = findChildDocument(context, treeUri, targetParent)
        if (existing != null || !create) return existing

        return DocumentsContract.createDocument(
            context.contentResolver,
            DocumentsContract.buildDocumentUriUsingTree(treeUri, targetParent),
            "text/xml",
            FILE_NAME
        )
    }

    private fun findChildDocument(context: Context, treeUri: Uri, parentDocumentId: String): Uri? {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocumentId)
        context.contentResolver.query(
            childrenUri,
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME
            ),
            null,
            null,
            null
        )?.use { cursor ->
            val idIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            if (idIndex < 0 || nameIndex < 0) return null
            while (cursor.moveToNext()) {
                if (cursor.getString(nameIndex).equals(FILE_NAME, ignoreCase = true)) {
                    val docId = cursor.getString(idIndex)
                    return DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                }
            }
        }
        return null
    }
}
