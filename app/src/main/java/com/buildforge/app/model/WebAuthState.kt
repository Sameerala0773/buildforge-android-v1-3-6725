package com.buildforge.app.model

data class WebAuthState(
    val state: String,
    val verifier: String
)
