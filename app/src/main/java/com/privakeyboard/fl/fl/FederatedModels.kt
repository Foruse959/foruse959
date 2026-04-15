package com.privakeyboard.fl.fl

data class DeviceUpdateRequest(
    val deviceId: String,
    val modelVersion: Int,
    val round: Int,
    val samples: Int,
    val aggregationProtocol: String,
    val update: Map<String, Map<String, Float>>,
    val differentialPrivacy: Boolean,
    val clientMetadata: Map<String, String>,
)

data class DeviceUpdateResponse(
    val accepted: Boolean,
    val modelVersion: Int,
    val round: Int,
    val globalModel: Map<String, Map<String, Float>>,
    val message: String = "",
    val aggregationApplied: Boolean? = true,
    val protocol: String? = null,
    val pendingClients: Int? = null,
    val requiredClients: Int? = null,
)

data class LatestModelResponse(
    val modelVersion: Int,
    val round: Int,
    val globalModel: Map<String, Map<String, Float>>,
)
