package xyz.sakulik.comic.model.network

import android.content.Context
import kotlinx.coroutines.flow.first
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import xyz.sakulik.comic.model.preferences.SettingsDataStore
import java.util.concurrent.TimeUnit

/**
 * 双源 API 框架极速构建单例底层引擎客户端
 */
object RetrofitClient {

    // 由外部（ViewModel）通过 collect DataStore 后注入，拦截器直接读取，无需 runBlocking
    @Volatile var cachedComicVineKey: String? = null
        private set

    @Volatile var cachedComixToken: String? = null
        private set

    @Volatile var cachedComixBaseUrl: String? = null
        private set

    @Volatile private var okHttpClient: OkHttpClient? = null

    /** 提供给拦截器读取；同模块可见即可，避免公开明文凭据 */
    internal fun comicVineApiKey(): String? = cachedComicVineKey

    /**
     * 从加密存储读取凭据并注入。
     *
     * 必须由每个「可能先于 ViewModel 启动」的入口自行调用：
     * WorkManager 在进程被系统回收后会独立拉起 LibraryScanWorker，那条路径不经过
     * BookshelfViewModel.init，否则 ComicVine 请求会静默丢失 api_key。
     */
    suspend fun ensureCredentialsLoaded(context: Context) {
        if (cachedComicVineKey != null) return
        val appContext = context.applicationContext
        updateCredentials(
            comicVineKey = SettingsDataStore.getComicVineApiKeyFlow(appContext).first(),
            comixToken = SettingsDataStore.getComicApiTokenFlow(appContext).first(),
            comixBaseUrl = SettingsDataStore.getComicApiBaseUrlFlow(appContext).first()
        )
    }

    /** 当任何一个 API 密钥更新时调用，同时使现有客户端失效以便下次重建 */
    fun updateCredentials(comicVineKey: String?, comixToken: String?, comixBaseUrl: String?) {
        cachedComixBaseUrl = comixBaseUrl?.takeIf { it.isNotBlank() }
        if (cachedComicVineKey != comicVineKey || cachedComixToken != comixToken) {
            cachedComicVineKey = comicVineKey
            cachedComixToken = comixToken
            okHttpClient = null
        }
    }

    @Synchronized
    fun getClient(context: Context): OkHttpClient {
        return okHttpClient ?: buildClient().also { okHttpClient = it }
    }

    private fun buildClient(): OkHttpClient {
        val logging = HttpLoggingInterceptor().apply {
            level = if (xyz.sakulik.comic.BuildConfig.DEBUG)
                HttpLoggingInterceptor.Level.BASIC
            else
                HttpLoggingInterceptor.Level.NONE
        }
        val headerInterceptor = HeaderInterceptor(
            comicVineKeyProvider = { cachedComicVineKey },
            comixTokenProvider = { cachedComixToken },
            comixBaseUrlProvider = { cachedComixBaseUrl }
        )
        return OkHttpClient.Builder()
            .addInterceptor(logging)
            .addNetworkInterceptor(headerInterceptor)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    /**
     * 派生 Retrofit 服务制造工厂
     */
    fun <T> createService(context: Context, baseUrl: String, serviceClass: Class<T>): T {
        val normalizedBaseUrl = ComixEndpointPolicy.normalizeBaseUrl(baseUrl)
        if (serviceClass == ComicApiService::class.java) {
            cachedComixBaseUrl = normalizedBaseUrl
        }
        val retrofit = Retrofit.Builder()
            .baseUrl(normalizedBaseUrl)
            .client(getClient(context))
            .addConverterFactory(GsonConverterFactory.create()) // 将 JSON 反序列解构委托给 Gson 引擎
            .build()
        return retrofit.create(serviceClass)
    }
}
