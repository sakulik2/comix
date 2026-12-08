package xyz.sakulik.comic.model.db

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface ComicDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(comic: ComicEntity): Long

    @Update
    suspend fun update(comic: ComicEntity): Int

    @Delete
    suspend fun delete(comic: ComicEntity): Int

    @Query("SELECT * FROM comic_books WHERE uri = :uri LIMIT 1")
    suspend fun getComicByUri(uri: String): ComicEntity?

    @Query("SELECT * FROM comic_books WHERE id = :id LIMIT 1")
    suspend fun getComicById(id: Long): ComicEntity?

    @Query("SELECT * FROM comic_books WHERE location = :location LIMIT 1")
    suspend fun getComicByLocation(location: String): ComicEntity?

    @Query("SELECT * FROM comic_books")
    suspend fun getAllComicsUnordered(): List<ComicEntity>

    @Query("SELECT * FROM comic_books ORDER BY addedTime DESC")
    fun getAllComicsByAddedTimeFlow(): Flow<List<ComicEntity>>

    @Query("SELECT * FROM comic_books ORDER BY lastReadTime DESC")
    fun getAllComicsByLastReadFlow(): Flow<List<ComicEntity>>

    @Query("SELECT * FROM comic_books ORDER BY title ASC")
    fun getAllComicsByTitleFlow(): Flow<List<ComicEntity>>

    @Query("SELECT * FROM comic_books WHERE (title LIKE '%' || :query || '%' OR remark LIKE '%' || :query || '%' OR seriesName LIKE '%' || :query || '%' OR authors LIKE '%' || :query || '%' OR publisher LIKE '%' || :query || '%' OR summary LIKE '%' || :query || '%') ORDER BY lastReadTime DESC")
    fun searchComics(query: String): Flow<List<ComicEntity>>

    @Query("UPDATE comic_books SET currentPage = :page, totalPages = :total, lastReadTime = :time WHERE id = :id")
    suspend fun updateProgress(id: Long, page: Int, total: Int, time: Long): Int

    /**
     * 把系列级字段同步给同一系列的其他条目。
     *
     * 排除 :excludeId：调用方刚单独写过的那一本已经带着最精确的值（含 issueTitle / 封面），
     * 不要再用系列级的粗粒度值覆盖一遍。
     */
    @Query(
        """
        UPDATE comic_books SET
            authors = COALESCE(:authors, authors),
            summary = COALESCE(:summary, summary),
            genres = COALESCE(:genres, genres),
            publisher = COALESCE(:publisher, publisher),
            year = COALESCE(:year, year),
            remoteSeriesId = COALESCE(:remoteId, remoteSeriesId)
        WHERE seriesName = :seriesName AND id != :excludeId
        """
    )
    suspend fun updateSeriesMetadata(
        seriesName: String,
        excludeId: Long,
        authors: String?,
        summary: String?,
        genres: String?,
        publisher: String?,
        year: String?,
        remoteId: String?
    ): Int

    /** 把系列名从一个旧值整体迁移到新值；刮削命中的系列名常常与文件名解析结果不同 */
    @Query("UPDATE comic_books SET seriesName = :newName WHERE seriesName = :oldName")
    suspend fun renameSeries(oldName: String, newName: String): Int

    @Query("SELECT * FROM comic_books WHERE seriesName = :seriesName")
    suspend fun getComicsBySeriesName(seriesName: String): List<ComicEntity>

    @Query("DELETE FROM comic_books WHERE source = :source")
    suspend fun deleteComicsBySource(source: ComicSource): Int

    @Query("UPDATE comic_books SET remark = :remark WHERE id = :id")
    suspend fun updateRemark(id: Long, remark: String?): Int

    @Query("UPDATE comic_books SET customCoverPage = :page WHERE id = :id")
    suspend fun updateCustomCoverPage(id: Long, page: Int?): Int
}
