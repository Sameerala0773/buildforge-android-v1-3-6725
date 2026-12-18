package com.buildforge.app.model

data class WorkflowRun(
    val id: Long,
    val name: String,
    val status: String,
    val conclusion: String,
    val createdAt: String,
    val updatedAt: String,
    val htmlUrl: String,
    val headBranch: String,
    val runNumber: Int
)
