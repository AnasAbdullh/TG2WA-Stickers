package com.tg2wa.stickers.data.local

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Relation
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

data class StickerPackWithStickers(
    @Embedded val pack: StickerPackEntity,
    @Relation(
        parentColumn = "identifier",
        entityColumn = "packIdentifier"
    )
    val stickers: List<StickerEntity>
)

data class StickerPackSummaryRow(
    @Embedded val pack: StickerPackEntity,
    val totalStickerCount: Int,
    val selectedStickerCount: Int
)

@Dao
interface StickerPackDao {
    @Transaction
    @Query("SELECT * FROM sticker_packs ORDER BY createdAt DESC")
    fun observeAllPacksWithStickers(): Flow<List<StickerPackWithStickers>>

    @Query(
        """
        SELECT p.*,
               COUNT(s.id) AS totalStickerCount,
               COALESCE(SUM(CASE WHEN s.isSelected = 1 THEN 1 ELSE 0 END), 0) AS selectedStickerCount
        FROM sticker_packs p
        LEFT JOIN stickers s ON s.packIdentifier = p.identifier
        GROUP BY p.identifier
        ORDER BY p.createdAt DESC
        """
    )
    fun observeAllPackSummaries(): Flow<List<StickerPackSummaryRow>>

    @Transaction
    @Query("SELECT * FROM sticker_packs WHERE identifier = :identifier LIMIT 1")
    fun observePackWithStickers(identifier: String): Flow<StickerPackWithStickers?>

    @Transaction
    @Query("SELECT * FROM sticker_packs ORDER BY createdAt DESC")
    fun getAllPacksWithStickers(): List<StickerPackWithStickers>

    @Query("SELECT * FROM sticker_packs ORDER BY createdAt DESC")
    fun getAllPackEntities(): List<StickerPackEntity>

    @Query("SELECT * FROM sticker_packs WHERE LOWER(sourceTelegramName) = LOWER(:sourceTelegramName)")
    fun getPackEntitiesBySourceTelegramName(sourceTelegramName: String): List<StickerPackEntity>

    @Transaction
    @Query(
        """
        SELECT * FROM sticker_packs
        WHERE identifier IN (
            SELECT packIdentifier FROM stickers WHERE isSelected = 1
            GROUP BY packIdentifier HAVING COUNT(*) >= 3
        )
        ORDER BY createdAt DESC
        """
    )
    fun getExportablePacksWithStickers(): List<StickerPackWithStickers>

    @Transaction
    @Query("SELECT * FROM sticker_packs WHERE identifier = :identifier LIMIT 1")
    fun getPackWithStickers(identifier: String): StickerPackWithStickers?

    @Query("SELECT * FROM stickers WHERE packIdentifier = :packIdentifier ORDER BY id ASC")
    fun getStickersForPack(packIdentifier: String): List<StickerEntity>

    @Query("SELECT * FROM stickers WHERE packIdentifier = :packIdentifier AND isSelected = 1 ORDER BY id ASC")
    fun getSelectedStickersForPack(packIdentifier: String): List<StickerEntity>

    @Query("UPDATE stickers SET isSelected = :isSelected WHERE id = :stickerId")
    suspend fun updateStickerSelection(stickerId: Long, isSelected: Boolean)

    @Query("UPDATE stickers SET isSelected = 0 WHERE packIdentifier = :packIdentifier")
    suspend fun clearPackStickerSelection(packIdentifier: String)

    @Query("UPDATE stickers SET isSelected = CASE WHEN id IN (:selectedIds) THEN 1 ELSE 0 END WHERE packIdentifier = :packIdentifier")
    suspend fun setSelectedStickersForPack(packIdentifier: String, selectedIds: List<Long>)

    @Query(
        "UPDATE sticker_packs SET trayImageFile = :trayImageFile, imageDataVersion = :imageDataVersion, hasPendingChanges = 1 WHERE identifier = :identifier"
    )
    suspend fun updatePackTrayIcon(
        identifier: String,
        trayImageFile: String,
        imageDataVersion: String
    )

    @Query("UPDATE sticker_packs SET imageDataVersion = :imageDataVersion, hasPendingChanges = 1 WHERE identifier = :identifier")
    suspend fun updatePackVersion(identifier: String, imageDataVersion: String)

    @Query("UPDATE sticker_packs SET hasPendingChanges = 0 WHERE identifier = :identifier")
    suspend fun markPackSynced(identifier: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPack(pack: StickerPackEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertStickers(stickers: List<StickerEntity>)

    @Query("DELETE FROM stickers WHERE packIdentifier = :packIdentifier")
    suspend fun deleteStickersForPack(packIdentifier: String)

    @Transaction
    suspend fun insertPackWithStickers(pack: StickerPackEntity, stickers: List<StickerEntity>) {
        deleteStickersForPack(pack.identifier)
        insertPack(pack)
        insertStickers(stickers)
    }

    @Query(
        "UPDATE sticker_packs SET name = :name, publisher = :publisher, imageDataVersion = :imageDataVersion, hasPendingChanges = 1 WHERE identifier = :identifier"
    )
    suspend fun updatePackMetadata(
        identifier: String,
        name: String,
        publisher: String,
        imageDataVersion: String
    )

    @Query("DELETE FROM sticker_packs WHERE identifier = :identifier")
    suspend fun deletePackByIdentifier(identifier: String)

    @Query("SELECT identifier FROM sticker_packs WHERE LOWER(sourceTelegramName) = LOWER(:sourceTelegramName)")
    suspend fun getIdentifiersBySourceTelegramName(sourceTelegramName: String): List<String>

    @Query("DELETE FROM sticker_packs WHERE LOWER(sourceTelegramName) = LOWER(:sourceTelegramName)")
    suspend fun deletePacksBySourceTelegramName(sourceTelegramName: String)

    @Transaction
    suspend fun replacePacksForSource(
        sourceTelegramName: String,
        bundles: List<Pair<StickerPackEntity, List<StickerEntity>>>
    ) {
        deletePacksBySourceTelegramName(sourceTelegramName)
        for ((pack, stickers) in bundles) {
            deleteStickersForPack(pack.identifier)
            insertPack(pack)
            insertStickers(stickers)
        }
    }

    @Transaction
    suspend fun insertPackBundles(
        bundles: List<Pair<StickerPackEntity, List<StickerEntity>>>
    ) {
        for ((pack, stickers) in bundles) {
            deleteStickersForPack(pack.identifier)
            insertPack(pack)
            insertStickers(stickers)
        }
    }

    @Transaction
    suspend fun appendStickersToPack(
        identifier: String,
        newStickers: List<StickerEntity>,
        newImageDataVersion: String
    ) {
        insertStickers(newStickers)
        updatePackVersion(identifier, newImageDataVersion)
    }
}
