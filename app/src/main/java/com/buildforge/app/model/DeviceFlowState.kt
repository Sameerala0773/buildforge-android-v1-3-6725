package com.buildforge.app.model

data class DeviceFlowState(
    val deviceCode: String,
    val userCode: String,
    val verificationUri: String,
    val intervalSeconds: Int,
    val expiresAtMs: Long
)
