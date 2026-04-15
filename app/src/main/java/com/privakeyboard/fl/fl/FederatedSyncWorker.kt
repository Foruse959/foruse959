package com.privakeyboard.fl.fl

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.privakeyboard.fl.core.AppContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.UUID
import kotlin.random.Random
import retrofit2.HttpException

class FederatedSyncWorker(
    appContext: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        return withContext(Dispatchers.IO) {
            val settingsRepo = AppContainer.settingsRepository(applicationContext)
            val settings = settingsRepo.getSettings()
            if (!settings.federatedEnabled) {
                return@withContext Result.success()
            }

            val engine = AppContainer.suggestionEngine(applicationContext)
            val globalStore = AppContainer.globalModelStore(applicationContext)
            val currentGlobal = globalStore.load()
            val localUpdate = engine.buildModelUpdate()

            if (localUpdate.isEmpty()) {
                android.util.Log.d("FederatedSync", "No local updates found. Skipping sync.")
                return@withContext Result.success()
            }

            val payload = if (settings.differentialPrivacy) {
                applyDifferentialPrivacy(localUpdate)
            } else {
                localUpdate
            }

            val request = DeviceUpdateRequest(
                deviceId = resolveDeviceId(applicationContext),
                modelVersion = currentGlobal.version,
                round = currentGlobal.round,
                samples = payload.values.sumOf { it.size }.coerceAtLeast(1),
                aggregationProtocol = settings.aggregationProtocol,
                update = payload,
                differentialPrivacy = settings.differentialPrivacy,
                clientMetadata = mapOf(
                    "platform" to "android",
                    "sdk" to android.os.Build.VERSION.SDK_INT.toString(),
                    "local_only" to settings.localOnly.toString(),
                    "protocol" to settings.aggregationProtocol,
                    "auth_enabled" to settings.authEnabled.toString(),
                ),
            )

            try {
                val api = FederatedApiClient.create(settings.serverUrl, settings)
                val response = api.sendUpdate(request)
                if (response.accepted) {
                    if (response.aggregationApplied != false) {
                        globalStore.save(response.modelVersion, response.round, response.globalModel)
                    } else {
                        android.util.Log.d(
                            "FederatedSync",
                            "Secure batch queued ${response.pendingClients ?: 0}/${response.requiredClients ?: 0}",
                        )
                    }
                    return@withContext Result.success()
                }
                Result.retry()
            } catch (exc: HttpException) {
                if (exc.code() in 400..499 && exc.code() != 429) {
                    android.util.Log.e("FederatedSync", "Client-side sync failure (${exc.code()})")
                    return@withContext Result.failure()
                }
                Result.retry()
            } catch (_: IOException) {
                Result.retry()
            } catch (_: Exception) {
                Result.retry()
            }
        }
    }

    private fun applyDifferentialPrivacy(
        update: Map<String, Map<String, Float>>,
    ): Map<String, Map<String, Float>> {
        val epsilon = 2.0f
        val scale = 1f / epsilon
        return update.mapValues { (_, nextMap) ->
            nextMap.mapValues { (_, value) ->
                val noisy = value + laplaceNoise(scale)
                noisy.coerceAtLeast(0f)
            }
        }
    }

    private fun laplaceNoise(scale: Float): Float {
        val u = Random.nextFloat() - 0.5f
        val sign = if (u >= 0f) 1f else -1f
        return (-scale * sign * kotlin.math.ln(1 - 2 * kotlin.math.abs(u))).toFloat()
    }

    private fun resolveDeviceId(context: Context): String {
        val prefs = context.getSharedPreferences("fl_device", Context.MODE_PRIVATE)
        val current = prefs.getString("device_id", null)
        if (!current.isNullOrBlank()) {
            return current
        }
        val generated = UUID.randomUUID().toString()
        prefs.edit().putString("device_id", generated).apply()
        return generated
    }
}
