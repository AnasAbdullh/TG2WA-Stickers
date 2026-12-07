package com.tg2wa.stickers.whatsapp

import android.content.ContentProvider
import android.content.ContentValues
import android.content.UriMatcher
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.tg2wa.stickers.BuildConfig
import com.tg2wa.stickers.data.local.AppDatabase
import com.tg2wa.stickers.data.local.StickerPackEntity
import com.tg2wa.stickers.data.local.StickerPackWithStickers
import com.tg2wa.stickers.domain.converter.WhatsAppValidationSpec
import com.tg2wa.stickers.domain.splitter.PackGroupHelper
import com.tg2wa.stickers.util.AppLog
import java.io.File
import java.io.FileNotFoundException

class StickerContentProvider : ContentProvider() {

    private lateinit var uriMatcher: UriMatcher
    private lateinit var authority: String

    override fun onCreate(): Boolean {
        val ctx = context ?: return false
        authority = "${BuildConfig.APPLICATION_ID}.stickercontentprovider"
        uriMatcher = UriMatcher(UriMatcher.NO_MATCH).apply {
            addURI(authority, METADATA, METADATA_CODE)
            addURI(authority, "$METADATA/*", METADATA_CODE_FOR_SINGLE_PACK)
            addURI(authority, "$STICKERS/*", STICKERS_CODE)
            addURI(authority, "$STICKERS_ASSET/*/*", STICKERS_ASSET_CODE)
        }
        AppLog.d(WA_LOG_TAG, "StickerContentProvider.onCreate authority=$authority pkg=${ctx.packageName}")
        return true
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? {
        val caller = callerName()
        AppLog.d(WA_LOG_TAG, "query uri=$uri callingPkg=$caller")
        val ctx = context ?: run {
            AppLog.w(WA_LOG_TAG, "query aborted: context is null for uri=$uri")
            return null
        }

        return try {
            val dao = AppDatabase.getInstance(ctx).stickerPackDao()
            val code = uriMatcher.match(uri)
            AppLog.d(WA_LOG_TAG, "query match=$code uri=$uri callingPkg=$caller")

            when (code) {
                METADATA_CODE -> {
                    val packs = dao.getExportablePacksWithStickers()
                    val allPackEntities = dao.getAllPackEntities()
                    AppLog.d(WA_LOG_TAG, "query METADATA returning ${packs.size} pack(s)")
                    buildMetadataCursor(packs, allPackEntities)
                }

                METADATA_CODE_FOR_SINGLE_PACK -> {
                    val identifier = uri.lastPathSegment
                    if (identifier.isNullOrBlank()) {
                        AppLog.w(WA_LOG_TAG, "query METADATA_SINGLE missing identifier in uri=$uri")
                        return buildMetadataCursor(emptyList())
                    }
                    val pack = dao.getPackWithStickers(identifier)
                    val siblingEntities = if (pack != null && pack.pack.sourceTelegramName.isNotBlank()) {
                        dao.getPackEntitiesBySourceTelegramName(pack.pack.sourceTelegramName)
                    } else {
                        listOfNotNull(pack?.pack)
                    }
                    if (pack == null) {
                        AppLog.w(WA_LOG_TAG, "query METADATA_SINGLE pack not found for id=$identifier")
                    } else {
                        val p = pack.pack
                        val idOk = WhatsAppValidationSpec.IDENTIFIER_REGEX.matches(p.identifier)
                        AppLog.d(
                            WA_LOG_TAG,
                            "query METADATA_SINGLE id=${p.identifier} idValid=$idOk name=${p.name} " +
                                "pub=${p.publisher} tray=${p.trayImageFile} ver=${p.imageDataVersion} " +
                                "avoidCache=${if (p.avoidCache) 1 else 0} anim=${if (p.animatedStickerPack) 1 else 0} " +
                                "stickers=${pack.stickers.count { it.isSelected }}"
                        )
                    }
                    buildMetadataCursor(listOfNotNull(pack), siblingEntities)
                }

                STICKERS_CODE -> {
                    val identifier = uri.lastPathSegment
                    if (identifier.isNullOrBlank()) {
                        AppLog.w(WA_LOG_TAG, "query STICKERS missing identifier in uri=$uri")
                        return buildStickersCursor(emptyList())
                    }
                    val stickers = dao.getSelectedStickersForPack(identifier).take(30)
                    AppLog.d(
                        WA_LOG_TAG,
                        "query STICKERS id=$identifier count=${stickers.size} " +
                            "sample=${stickers.take(3).joinToString { "${it.imageFileName}:${it.emojis}" }}"
                    )
                    buildStickersCursor(stickers.map { it.imageFileName to it.emojis })
                }

                else -> {
                    AppLog.w(WA_LOG_TAG, "query unknown URI=$uri callingPkg=$caller")
                    throw IllegalArgumentException("Unknown URI: $uri")
                }
            }
        } catch (t: Throwable) {
            AppLog.w(WA_LOG_TAG, "query failed for uri=$uri callingPkg=$caller", t)
            throw t
        }
    }

    override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor? {
        val caller = callerName()
        AppLog.d(WA_LOG_TAG, "openAssetFile uri=$uri mode=$mode callingPkg=$caller")
        if (uriMatcher.match(uri) != STICKERS_ASSET_CODE) {
            AppLog.w(WA_LOG_TAG, "openAssetFile unsupported uri=$uri caller=$caller")
            throw FileNotFoundException("Unsupported asset URI: $uri")
        }
        val ctx = context ?: throw FileNotFoundException("Missing provider context")
        val segments = uri.pathSegments
        if (segments.size < 3) {
            AppLog.w(WA_LOG_TAG, "openAssetFile invalid segments uri=$uri")
            throw FileNotFoundException("Invalid asset URI segments: $uri")
        }
        val identifier = segments[segments.size - 2]
        val fileName = segments[segments.size - 1]
        if (!isSafeSegment(identifier) || !isSafeSegment(fileName)) {
            AppLog.w(WA_LOG_TAG, "openAssetFile unsafe segment uri=$uri")
            throw FileNotFoundException("Invalid asset path segment in URI: $uri")
        }

        val stickersRoot = File(ctx.filesDir, "stickers").canonicalFile
        val targetFile = File(File(stickersRoot, identifier), fileName).canonicalFile
        if (!targetFile.path.startsWith(stickersRoot.path + File.separator)) {
            AppLog.w(WA_LOG_TAG, "openAssetFile path traversal rejected uri=$uri")
            throw FileNotFoundException("Path traversal rejected: $uri")
        }
        if (!targetFile.exists() || !targetFile.isFile) {
            AppLog.w(WA_LOG_TAG, "openAssetFile missing file=${targetFile.absolutePath}")
            throw FileNotFoundException("Sticker asset not found: ${targetFile.absolutePath}")
        }

        val fileLength = targetFile.length()
        val pfd = ParcelFileDescriptor.open(targetFile, ParcelFileDescriptor.MODE_READ_ONLY)
        AppLog.d(
            WA_LOG_TAG,
            "openAssetFile serving file=${targetFile.name} length=$fileLength callingPkg=$caller"
        )
        return AssetFileDescriptor(pfd, 0L, fileLength)
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        val caller = callerName()
        AppLog.d(WA_LOG_TAG, "openFile uri=$uri mode=$mode callingPkg=$caller")
        return openAssetFile(uri, mode)?.parcelFileDescriptor
    }

    override fun getType(uri: Uri): String {
        val caller = callerName()
        AppLog.d(WA_LOG_TAG, "getType uri=$uri callingPkg=$caller")
        val mime = when (uriMatcher.match(uri)) {
            METADATA_CODE -> "vnd.android.cursor.dir/vnd.$authority.$METADATA"
            METADATA_CODE_FOR_SINGLE_PACK -> "vnd.android.cursor.item/vnd.$authority.$METADATA"
            STICKERS_CODE -> "vnd.android.cursor.dir/vnd.$authority.$STICKERS"
            STICKERS_ASSET_CODE -> {
                val name = uri.lastPathSegment?.lowercase().orEmpty()
                when {
                    name.endsWith(".png") -> "image/png"
                    name.endsWith(".webp") -> "image/webp"
                    else -> "application/octet-stream"
                }
            }
            else -> {
                AppLog.w(WA_LOG_TAG, "getType unknown uri=$uri caller=$caller")
                throw IllegalArgumentException("Unknown URI: $uri")
            }
        }
        AppLog.d(WA_LOG_TAG, "getType result uri=$uri -> $mime")
        return mime
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? =
        throw UnsupportedOperationException("Read-only ContentProvider")

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException("Read-only ContentProvider")

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?
    ): Int = throw UnsupportedOperationException("Read-only ContentProvider")

    private fun callerName(): String? = runCatching { callingPackage }.getOrNull()

    private fun buildMetadataCursor(
        packs: List<StickerPackWithStickers>,
        allPackEntities: List<StickerPackEntity> = packs.map { it.pack }
    ): MatrixCursor {
        val groupedBySource = allPackEntities
            .filter { it.sourceTelegramName.isNotBlank() }
            .groupBy { it.sourceTelegramName }
            .mapValues { (_, list) -> PackGroupHelper.sortPackEntities(list) }

        val cursor = MatrixCursor(METADATA_COLUMNS, packs.size)
        for (item in packs) {
            val pack = item.pack
            val siblings = groupedBySource[pack.sourceTelegramName].orEmpty()
            val resolvedExportName = if (siblings.size > 1) {
                val partIdx = siblings.indexOfFirst { it.identifier == pack.identifier }.coerceAtLeast(0)
                PackGroupHelper.formatExportPackName(pack.name, partIdx + 1, siblings.size)
            } else {
                PackGroupHelper.extractBaseTitle(pack.name).ifEmpty { pack.name }
            }
            cursor.addRow(
                arrayOf<Any>(
                    pack.identifier,
                    resolvedExportName,
                    pack.publisher,
                    pack.trayImageFile,
                    "",
                    "",
                    "",
                    "",
                    "",
                    "",
                    pack.imageDataVersion.ifBlank { "1" },
                    if (pack.avoidCache) 1 else 0,
                    if (pack.animatedStickerPack) 1 else 0
                )
            )
        }
        return cursor
    }

    private fun buildStickersCursor(stickers: List<Pair<String, String>>): MatrixCursor {
        val cursor = MatrixCursor(STICKERS_COLUMNS, stickers.size)
        for ((fileName, emojis) in stickers) {
            val normalizedEmojis = emojis.split(",")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .take(3)
                .joinToString(",")
                .ifBlank { "😀" }
            cursor.addRow(arrayOf<Any>(fileName, normalizedEmojis))
        }
        return cursor
    }

    private fun isSafeSegment(segment: String): Boolean =
        segment.isNotBlank() && !segment.contains("..") && !segment.contains('/') && !segment.contains('\\')

    companion object {
        const val WA_LOG_TAG = "TG2WA_WA"
        const val METADATA = "metadata"
        const val STICKERS = "stickers"
        const val STICKERS_ASSET = "stickers_asset"

        const val METADATA_CODE = 1
        const val METADATA_CODE_FOR_SINGLE_PACK = 2
        const val STICKERS_CODE = 3
        const val STICKERS_ASSET_CODE = 4

        val METADATA_COLUMNS = arrayOf(
            "sticker_pack_identifier",
            "sticker_pack_name",
            "sticker_pack_publisher",
            "sticker_pack_icon",
            "android_play_store_link",
            "ios_app_store_link",
            "sticker_pack_publisher_email",
            "sticker_pack_publisher_website",
            "sticker_pack_privacy_policy_website",
            "sticker_pack_license_agreement_website",
            "image_data_version",
            "whatsapp_will_not_cache_stickers",
            "animated_sticker_pack"
        )

        val STICKERS_COLUMNS = arrayOf(
            "sticker_file_name",
            "sticker_emoji"
        )
    }
}
