package xyz.sakulik.comic.model.network.comicvine

import retrofit2.http.GET
import retrofit2.http.Query

/**
 * Retrofit 管理下的 Comic Vine 服务抓取器
 * Header 拦截器会自动监控这个域名并塞入 API Key
 */
interface ComicVineService {

    // 搜索结果默认只返回少量字段；凭据与题材需要显式列进 field_list
    @GET("api/search/")
    suspend fun searchMetadata(
        @Query("query") query: String,
        @Query("resources") resources: String = "volume",
        @Query("format") format: String = "json",
        @Query("limit") limit: Int = 10,
        @Query("field_list") fieldList: String = VOLUME_FIELD_LIST
    ): ComicVineResponse

    @GET("api/issues/")
    suspend fun getIssues(
        @Query("filter") filter: String, // format: volume:ID,issue_number:NUM
        @Query("format") format: String = "json",
        @Query("limit") limit: Int = 50,
        @Query("sort") sort: String = "issue_number:asc",
        @Query("field_list") fieldList: String = ISSUE_FIELD_LIST
    ): ComicVineIssueResponse

    companion object {
        /**
         * volume 与 issue 共用一个 search 端点，但字段集不同：
         * person_credits / concepts 是 volume 的字段，混进同一个 resources 请求时
         * 只要有一类资源不认识该字段，整个请求就会失败。因此按资源类型分开请求。
         */
        const val VOLUME_FIELD_LIST =
            "id,name,deck,description,image,publisher,start_year," +
                "person_credits,concepts,community_rating"

        const val ISSUE_FIELD_LIST =
            "id,name,deck,description,image,issue_number,volume," +
                "person_credits,concepts,community_rating"
    }
}
