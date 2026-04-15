package com.privakeyboard.fl.fl

import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST

interface FederatedApi {
    @POST("federated/round/update")
    suspend fun sendUpdate(@Body request: DeviceUpdateRequest): DeviceUpdateResponse

    @GET("federated/model/latest")
    suspend fun latestModel(): LatestModelResponse
}
