package com.buildforge.app.model

data class GitHubRepo(
    val owner: String,
    val name: String,
    val fullName: String,
    val description: String,
    val defaultBranch: String,
    val isPrivate: Boolean,
    val updatedAt: String,
    val language: String
)
