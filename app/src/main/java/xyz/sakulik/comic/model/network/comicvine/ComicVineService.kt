package xyz.sakulik.comic.model.network.comicvine

import retrofit2.http.GET
import retrofit2.http.Query

/**
 * Retrofit 管理下的 Comic Vine 服务抓取器
 * Header 拦截器会自动监控这个域名并塞入 API Key
 *
 * 字段可见性按端点不同（已对照真实响应确认）：
 * - search / issues 只返回基础字段，不支持 field_list，传了反而会截断结果
 * - volume 详情带 concepts，person_credits 常为空
 * - issue 详情带 person_credits，题材字段名为 concept_credits
 * - 任何端点都不提供评分
 */
interface ComicVineService {

    @GET("api/search/")
    suspend fun searchMetadata(
        @Query("query") query: String,
        @Query("resources") resources: String = "volume",
        @Query("format") format: String = "json",
        @Query("limit") limit: Int = 10
    ): ComicVineSearchResponse

    @GET("api/issues/")
    suspend fun getIssues(
        @Query("filter") filter: String, // format: volume:ID,issue_number:NUM
        @Query("format") format: String = "json",
        @Query("limit") limit: Int = 50,
        @Query("sort") sort: String = "issue_number:asc"
    ): ComicVineIssueResponse

    /** 卷详情：题材与出版社的主要来源 */
    @GET("api/volume/4050-{id}/")
    suspend fun getVolume(
        @retrofit2.http.Path("id") id: String,
        @Query("format") format: String = "json"
    ): ComicVineVolumeResponse

    /** 期详情：作者名单的唯一来源 */
    @GET("api/issue/4000-{id}/")
    suspend fun getIssue(
        @retrofit2.http.Path("id") id: String,
        @Query("format") format: String = "json"
    ): ComicVineIssueDetailResponse
}
