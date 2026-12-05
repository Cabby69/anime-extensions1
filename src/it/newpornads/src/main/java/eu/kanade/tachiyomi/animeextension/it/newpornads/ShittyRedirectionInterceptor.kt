package eu.kanade.tachiyomi.animeextension.it.newpornads

import okhttp3.Cookie
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException

class ShittyRedirectionInterceptor(private val client: OkHttpClient) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val response = chain.proceed(request)

        if (response.code != 202) return response

        return try {
            val newRequest = loadCookies(request, response)
            response.close()
            chain.proceed(newRequest)
        } catch (e: IOException) {
            response.close()
            throw e
        } catch (e: Throwable) {
            response.close()
            e.printStackTrace()
            throw IOException("Failed to handle 202 redirection cookie", e)
        }
    }

    private fun loadCookies(request: Request, response: Response): Request {
        val body = response.body.string()
        val match = """document\.cookie="([^"]+)""".toRegex().find(body)
            ?: throw IOException("Cookie pattern not found in 202 response")

        val cookieString = match.destructured.component1()
        val cookie = Cookie.parse(request.url, cookieString)
            ?: throw IOException("Invalid cookie string: $cookieString")

        client.cookieJar.saveFromResponse(request.url, listOf(cookie))

        return request.newBuilder()
            .header("Cookie", "${cookie.name}=${cookie.value}")
            .build()
    }
}
