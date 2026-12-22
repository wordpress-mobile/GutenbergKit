package com.example.gutenbergkit

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.StrictMode
import android.os.strictmode.Violation
import androidx.annotation.RequiresApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import rs.wordpress.api.android.KeystorePasswordTransformer
import rs.wordpress.api.kotlin.NetworkAvailabilityProvider
import rs.wordpress.api.kotlin.WpApiClient
import rs.wordpress.api.kotlin.WpRequestExecutor
import uniffi.wp_api.ApiUrlResolver
import uniffi.wp_api.ParsedUrl
import uniffi.wp_api.WpAuthentication
import uniffi.wp_api.WpAuthenticationProvider
import uniffi.wp_api.WpComBaseUrl
import uniffi.wp_api.WpComDotOrgApiUrlResolver
import uniffi.wp_api.WpOrgSiteApiUrlResolver
import uniffi.wp_api.wpAuthenticationFromUsernameAndPassword
import uniffi.wp_mobile.Account
import uniffi.wp_mobile.AccountRepository

class GutenbergKitApplication : Application() {
    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * The [AccountRepository] is initialized off the main thread because its
     * constructor touches `filesDir` (a `getDataDir()` disk access) and loads
     * JNA's native dispatch library, which itself does several disk reads
     * during `<clinit>`. Both are main-thread disk reads that [StrictMode]
     * flags.
     *
     * Access via [accountRepository] from a coroutine.
     */
    private val accountRepositoryAsync: Deferred<AccountRepository> =
        applicationScope.async(start = CoroutineStart.LAZY) {
            AccountRepository(
                rootPath = filesDir.resolve("accounts").absolutePath,
                passwordTransformer = KeystorePasswordTransformer("GutenbergKit")
            )
        }

    /**
     * The [NetworkAvailabilityProvider] constructor only stores a SAM lambda,
     * so it is safe to initialize eagerly on the main thread.
     */
    lateinit var networkAvailabilityProvider: NetworkAvailabilityProvider
        private set

    override fun onCreate() {
        super.onCreate()
        if (BuildConfig.DEBUG) {
            enableStrictMode()
        }
        networkAvailabilityProvider = NetworkAvailabilityProvider {
            val cm = getSystemService(ConnectivityManager::class.java)
            val capabilities = cm.getNetworkCapabilities(cm.activeNetwork)
            capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        }
        // Kick off background init so the first caller doesn't pay the cost.
        accountRepositoryAsync.start()
    }

    /**
     * Suspends until the [AccountRepository] is ready. Subsequent calls are
     * cheap. Callers that then read or write the repository must still hop to
     * [Dispatchers.IO] for the actual call.
     */
    suspend fun accountRepository(): AccountRepository = accountRepositoryAsync.await()

    /**
     * Awaits the repository, then runs [block] on [Dispatchers.IO]. This is
     * the standard pattern for repository access from the demo UI.
     */
    suspend fun <T> withAccountRepository(block: suspend (AccountRepository) -> T): T {
        val repo = accountRepository()
        return withContext(Dispatchers.IO) { block(repo) }
    }

    private fun enableStrictMode() {
        // A ThreadPolicy violation from GutenbergKit or demo code crashes the
        // demo, so new main-thread disk or network work fails loudly during
        // development. Other violations, such as a system service's own disk
        // reads reported back over Binder, are only logged. Before API 28 there
        // is no listener to tell them apart, so every violation is only logged.
        // VmPolicy stays on penaltyLog — VM violations like
        // LeakedClosableObject fire during GC and would crash at unpredictable
        // times unrelated to the offending code path.
        val threadPolicy = StrictMode.ThreadPolicy.Builder()
            .detectAll()
            .penaltyLog()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            // Runs inline so the crash happens where penaltyDeath would.
            threadPolicy.penaltyListener({ it.run() }) { violation ->
                if (isOwnViolation(violation)) {
                    throw IllegalStateException("StrictMode ThreadPolicy violation", violation)
                }
            }
        }
        StrictMode.setThreadPolicy(threadPolicy.build())
        StrictMode.setVmPolicy(
            StrictMode.VmPolicy.Builder()
                .detectAll()
                .penaltyLog()
                .build()
        )
    }

    /**
     * Whether [violation]'s stack has a GutenbergKit or demo frame. A violation
     * reported back over Binder carries only the remote process's stack, so it
     * never matches, even when our code made the call.
     */
    @RequiresApi(Build.VERSION_CODES.P)
    private fun isOwnViolation(violation: Violation): Boolean =
        violation.stackTrace.any { frame ->
            OWN_PACKAGES.any { frame.className.startsWith(it) }
        }

    /**
     * Returns the account with the given [id], including the local WordPress
     * site's in-memory account, which isn't stored.
     */
    suspend fun findAccount(id: ULong): Account? {
        if (id == LocalWordPressCredentials.ACCOUNT_ID) {
            return LocalWordPressCredentials.load()?.toAccount()
        }
        return withAccountRepository { it.get(id) }
    }

    /**
     * Constructs a [WpApiClient] for the given [account]. Used by the demo app's posts
     * list and Save button to fetch/persist posts via the WordPress REST API.
     *
     * For WP.com accounts, uses [WpComDotOrgApiUrlResolver] so requests are routed
     * through `/wp/v2/sites/{blogId}/...` instead of the self-hosted layout. Otherwise,
     * the resolver double-prefixes paths and the WP.com REST API returns
     * `rest_no_route`.
     *
     * Suspends because the request executor builds an OkHttp client, whose SSL
     * setup is slow work that StrictMode forbids on the main thread.
     */
    suspend fun createApiClient(
        account: Account,
        apiUrlResolver: ApiUrlResolver = createApiUrlResolver(account)
    ): WpApiClient {
        val auth = when (account) {
            is Account.SelfHostedSite -> wpAuthenticationFromUsernameAndPassword(
                account.username,
                account.password
            )
            is Account.WpCom -> WpAuthentication.Bearer(token = account.token)
        }
        val authProvider = WpAuthenticationProvider.staticWithAuth(auth)
        val requestExecutor = withContext(Dispatchers.IO) {
            WpRequestExecutor(
                interceptors = emptyList(),
                networkAvailabilityProvider = networkAvailabilityProvider
            )
        }

        return WpApiClient(
            apiUrlResolver = apiUrlResolver,
            authProvider = authProvider,
            requestExecutor = requestExecutor
        )
    }

    /**
     * Returns the resolver [createApiClient] uses for the given [account]. Route checks need it
     * too, because a namespaced site's route index names the site the same way the request did.
     */
    fun createApiUrlResolver(account: Account): ApiUrlResolver = when (account) {
        is Account.WpCom -> {
            val siteId = extractWpComSiteId(account.siteApiRoot)
                ?: error("Could not extract WP.com site id from ${account.siteApiRoot}")
            WpComDotOrgApiUrlResolver(siteId = siteId, baseUrl = WpComBaseUrl.Production)
        }
        is Account.SelfHostedSite -> WpOrgSiteApiUrlResolver(
            apiRootUrl = ParsedUrl.parse(account.siteApiRoot)
        )
    }

    /**
     * Extracts the WP.com blog id from a namespace-specific API root URL such as
     * `https://public-api.wordpress.com/wp/v2/sites/229672404`. Returns null if the
     * URL is not a WP.com API root.
     */
    private fun extractWpComSiteId(siteApiRoot: String): String? {
        val regex = Regex("""public-api\.wordpress\.com/.+/sites/(\d+)""")
        return regex.find(siteApiRoot)?.groupValues?.get(1)
    }

    private companion object {
        val OWN_PACKAGES = listOf("org.wordpress.gutenberg.", "com.example.gutenbergkit.")
    }
}
