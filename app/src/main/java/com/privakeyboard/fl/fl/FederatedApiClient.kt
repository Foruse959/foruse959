package com.privakeyboard.fl.fl

import com.privakeyboard.fl.data.AppSettings
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import okio.Buffer
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

object FederatedApiClient {
    fun create(baseUrl: String, settings: AppSettings): FederatedApi {
        val logger = HttpLoggingInterceptor().apply {
            level = HttpLoggingInterceptor.Level.BASIC
        }

        val client = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .addInterceptor(SignedRequestInterceptor(settings))
            .addInterceptor(logger)
            .build()

        return Retrofit.Builder()
            .baseUrl(baseUrl)
            .addConverterFactory(GsonConverterFactory.create())
            .client(client)
            .build()
            .create(FederatedApi::class.java)
    }

    private class SignedRequestInterceptor(private val settings: AppSettings) : Interceptor {
        override fun intercept(chain: Interceptor.Chain): okhttp3.Response {
            val original = chain.request()
            if (!settings.authEnabled) {
                return chain.proceed(original)
            }

            val keyId = settings.authKeyId.trim()
            val secret = settings.authSecret.trim()
            if (keyId.isBlank() || secret.isBlank()) {
                return chain.proceed(original)
            }

            val bodyBytes = original.body?.let { body ->
                val buffer = Buffer()
                body.writeTo(buffer)
                buffer.readByteArray()
            } ?: ByteArray(0)

            val timestamp = (System.currentTimeMillis() / 1000L).toString()
            val nonce = UUID.randomUUID().toString().replace("-", "")
            val bodyHash = sha256Hex(bodyBytes)
            val message = "$timestamp\n$nonce\n$bodyHash"
            val signature = hmacSha256Base64(secret = secret, message = message)

            val signed = original.newBuilder()
                .header("X-FL-Key-Id", keyId)
                .header("X-FL-Timestamp", timestamp)
                .header("X-FL-Nonce", nonce)
                .header("X-FL-Signature", signature)
                .build()
            return chain.proceed(signed)
        }

        private fun sha256Hex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            return digest.joinToString(separator = "") { "%02x".format(it) }
        }

        private fun hmacSha256Base64(secret: String, message: String): String {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
            val digest = mac.doFinal(message.toByteArray(Charsets.UTF_8))
            return Base64.getEncoder().encodeToString(digest)
        }
    }
}
