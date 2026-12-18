package com.buildforge.app.core

import android.util.Base64
import com.buildforge.app.model.GitHubRepo
import com.buildforge.app.model.WorkflowArtifact
import com.buildforge.app.model.WorkflowRun
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

object GitHubApiClient {
    private const val API_VERSION = "2022-11-28"
    private const val USER_AGENT = "BuildForge-Android"
    const val REDIRECT_URI = "buildforge://auth"

    private const val DEFAULT_ANDROID_WORKFLOW = """name: Build Android APK

on:
  push:
    branches: [ main, master ]
  workflow_dispatch:

jobs:
  build:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4
      - uses: actions/setup-java@v4
        with:
          distribution: 'temurin'
          java-version: '17'
      - uses: gradle/actions/setup-gradle@v4
        with:
          gradle-version: '8.7'
      - name: Build Debug APK
        run: gradle assembleDebug --stacktrace --no-daemon
      - uses: actions/upload-artifact@v4
        with:
          name: app-debug-apk
          path: '**/build/outputs/apk/debug/*.apk'
          retention-days: 30
"""

    private fun postForm(url: String, params: Map<String, String>): Pair<Int, String> {
        val formBody = params.entries.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
        }
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 20_000
            readTimeout = 20_000
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
            setRequestProperty("User-Agent", USER_AGENT)
        }
        return try {
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(formBody) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.let {
                BufferedReader(InputStreamReader(it, Charsets.UTF_8)).use { r -> r.readText() }
            } ?: ""
            Pair(code, body)
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Exchanges the OAuth Web Flow authorization code (received automatically via buildforge://auth)
     * for a GitHub access token using PKCE code_verifier (and optional client_secret for OAuth Apps).
     */
    fun exchangeWebAuthCode(
        clientId: String,
        clientSecret: String,
        code: String,
        codeVerifier: String
    ): String {
        val params = mutableMapOf(
            "client_id" to clientId,
            "code" to code,
            "redirect_uri" to REDIRECT_URI,
            "code_verifier" to codeVerifier
        )
        if (clientSecret.isNotEmpty()) {
            params["client_secret"] = clientSecret
        }
        val (httpCode, body) = postForm("https://github.com/login/oauth/access_token", params)
        if (httpCode !in 200..299) {
            throw IllegalStateException("تعذر إتمام الربط (HTTP $httpCode): $body")
        }
        val json = JSONObject(body)
        val token = json.optString("access_token", "")
        if (token.isEmpty()) {
            val err = json.optString("error_description", json.optString("error", "unknown_error"))
            throw IllegalStateException("رفض GitHub إصدار التوكن: $err")
        }
        return token
    }

    fun fetchAuthenticatedUser(token: String): String? {
        val (code, body) = get("https://api.github.com/user", token)
        if (code !in 200..299) return null
        return JSONObject(body).optString("login", null)
    }

    fun request(method: String, url: String, token: String, jsonBody: String? = null): Pair<Int, String> {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 20_000
            readTimeout = 30_000
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("X-GitHub-Api-Version", API_VERSION)
            setRequestProperty("User-Agent", USER_AGENT)
            if (jsonBody != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
        }
        return try {
            if (jsonBody != null) {
                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                    writer.write(jsonBody)
                }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.let {
                BufferedReader(InputStreamReader(it, Charsets.UTF_8)).use { reader ->
                    reader.readText()
                }
            } ?: ""
            Pair(code, body)
        } finally {
            conn.disconnect()
        }
    }

    fun get(url: String, token: String): Pair<Int, String> = request("GET", url, token, null)

    fun createRepository(token: String, repoName: String, isPrivate: Boolean): GitHubRepo {
        val payload = JSONObject().apply {
            put("name", repoName)
            put("private", isPrivate)
            put("auto_init", true)
            put("description", "Built automatically by BuildForge Android")
        }.toString()
        val (code, body) = request("POST", "https://api.github.com/user/repos", token, payload)
        if (code == 403) {
            throw IllegalStateException("الصلاحيات غير كافية (HTTP 403). تأكد من منح صلاحيتي repo و workflow.")
        }
        if (code !in 200..299) {
            throw IllegalStateException("تعذر إنشاء المستودع (HTTP $code): $body")
        }
        val obj = JSONObject(body)
        val owner = obj.optJSONObject("owner")?.optString("login") ?: ""
        val name = obj.optString("name", repoName)
        return GitHubRepo(
            owner = owner,
            name = name,
            fullName = obj.optString("full_name", "$owner/$name"),
            description = obj.optString("description", ""),
            defaultBranch = obj.optString("default_branch", "main"),
            isPrivate = obj.optBoolean("private", isPrivate),
            updatedAt = obj.optString("updated_at", ""),
            language = obj.optString("language", "")
        )
    }

    fun uploadDirectoryAsCommit(
        token: String,
        repo: GitHubRepo,
        projectRoot: File,
        onProgress: (uploaded: Int, total: Int, currentPath: String) -> Unit
    ): String {
        val branch = repo.defaultBranch.ifEmpty { "main" }
        val refUrl = "https://api.github.com/repos/${repo.owner}/${repo.name}/git/ref/heads/$branch"
        val (refCode, refBody) = get(refUrl, token)
        if (refCode !in 200..299) {
            throw IllegalStateException("تعذر قراءة الفرع $branch (HTTP $refCode)")
        }
        val parentCommitSha = JSONObject(refBody).getJSONObject("object").getString("sha")
        val commitUrl = "https://api.github.com/repos/${repo.owner}/${repo.name}/git/commits/$parentCommitSha"
        val (cCode, cBody) = get(commitUrl, token)
        if (cCode !in 200..299) {
            throw IllegalStateException("تعذر قراءة Commit الأساس (HTTP $cCode)")
        }
        val baseTreeSha = JSONObject(cBody).getJSONObject("tree").getString("sha")

        val excludedDirs = setOf(".git", "build", ".gradle", "__MACOSX", ".idea")
        val filesToUpload = mutableListOf<Pair<String, ByteArray>>()
        var hasWorkflow = false

        projectRoot.walkTopDown()
            .onEnter { dir -> dir.name !in excludedDirs }
            .filter { it.isFile && it.name != ".DS_Store" }
            .forEach { file ->
                val relPath = file.relativeTo(projectRoot).invariantSeparatorsPath
                if (relPath.startsWith(".github/workflows/") &&
                    (relPath.endsWith(".yml") || relPath.endsWith(".yaml"))
                ) {
                    hasWorkflow = true
                }
                filesToUpload.add(relPath to file.readBytes())
            }

        if (!hasWorkflow) {
            filesToUpload.add(".github/workflows/build.yml" to DEFAULT_ANDROID_WORKFLOW.toByteArray(Charsets.UTF_8))
        }

        val treeArray = JSONArray()
        val total = filesToUpload.size
        val blobsUrl = "https://api.github.com/repos/${repo.owner}/${repo.name}/git/blobs"

        filesToUpload.forEachIndexed { idx, (relPath, bytes) ->
            onProgress(idx + 1, total, relPath)
            val blobPayload = JSONObject().apply {
                put("content", Base64.encodeToString(bytes, Base64.NO_WRAP))
                put("encoding", "base64")
            }.toString()
            val (bCode, bBody) = request("POST", blobsUrl, token, blobPayload)
            if (bCode !in 200..299) {
                throw IllegalStateException("فشل رفع $relPath (HTTP $bCode)")
            }
            val blobSha = JSONObject(bBody).getString("sha")
            treeArray.put(
                JSONObject().apply {
                    put("path", relPath)
                    put("mode", "100644")
                    put("type", "blob")
                    put("sha", blobSha)
                }
            )
        }

        val treePayload = JSONObject().apply {
            put("base_tree", baseTreeSha)
            put("tree", treeArray)
        }.toString()
        val (tCode, tBody) = request(
            "POST",
            "https://api.github.com/repos/${repo.owner}/${repo.name}/git/trees",
            token,
            treePayload
        )
        if (tCode !in 200..299) {
            throw IllegalStateException("فشل إنشاء شجرة الملفات (HTTP $tCode)")
        }
        val newTreeSha = JSONObject(tBody).getString("sha")

        val newCommitPayload = JSONObject().apply {
            put("message", "Upload project via BuildForge")
            put("tree", newTreeSha)
            put("parents", JSONArray().put(parentCommitSha))
        }.toString()
        val (ncCode, ncBody) = request(
            "POST",
            "https://api.github.com/repos/${repo.owner}/${repo.name}/git/commits",
            token,
            newCommitPayload
        )
        if (ncCode !in 200..299) {
            throw IllegalStateException("فشل إنشاء الـ Commit (HTTP $ncCode)")
        }
        val newCommitSha = JSONObject(ncBody).getString("sha")

        val patchRefPayload = JSONObject().apply {
            put("sha", newCommitSha)
            put("force", true)
        }.toString()
        val (pCode, _) = request(
            "PATCH",
            "https://api.github.com/repos/${repo.owner}/${repo.name}/git/refs/heads/$branch",
            token,
            patchRefPayload
        )
        if (pCode !in 200..299) {
            throw IllegalStateException("فشل تحديث الفرع $branch (HTTP $pCode)")
        }
        return newCommitSha
    }

    fun fetchRepos(token: String, appOnly: Boolean): List<GitHubRepo> {
        val (code, body) = get("https://api.github.com/user/repos?sort=updated&per_page=50", token)
        if (code !in 200..299) return emptyList()
        val array = JSONArray(body)
        val result = mutableListOf<GitHubRepo>()
        for (i in 0 until array.length()) {
            val obj = array.getJSONObject(i)
            val name = obj.optString("name")
            val lang = obj.optString("language", "")
            if (appOnly && lang !in listOf("Kotlin", "Java", "Dart", "Swift", "Objective-C", "TypeScript") &&
                !name.lowercase().contains("app") && !name.lowercase().contains("android")
            ) {
                continue
            }
            val ownerObj = obj.optJSONObject("owner")
            val owner = ownerObj?.optString("login") ?: ""
            result.add(
                GitHubRepo(
                    owner = owner,
                    name = name,
                    fullName = obj.optString("full_name", "$owner/$name"),
                    description = obj.optString("description", ""),
                    defaultBranch = obj.optString("default_branch", "main"),
                    isPrivate = obj.optBoolean("private", false),
                    updatedAt = obj.optString("updated_at", ""),
                    language = lang
                )
            )
        }
        return result
    }

    fun fetchWorkflowRuns(token: String, owner: String, repo: String): List<WorkflowRun> {
        val url = "https://api.github.com/repos/$owner/$repo/actions/runs?per_page=10"
        val (code, body) = get(url, token)
        if (code !in 200..299) return emptyList()
        val root = JSONObject(body)
        val runs = root.optJSONArray("workflow_runs") ?: return emptyList()
        val list = mutableListOf<WorkflowRun>()
        for (i in 0 until runs.length()) {
            val obj = runs.getJSONObject(i)
            list.add(
                WorkflowRun(
                    id = obj.optLong("id", 0L),
                    name = obj.optString("name", "Workflow"),
                    status = obj.optString("status", ""),
                    conclusion = obj.optString("conclusion", ""),
                    createdAt = obj.optString("created_at", ""),
                    updatedAt = obj.optString("updated_at", ""),
                    htmlUrl = obj.optString("html_url", ""),
                    headBranch = obj.optString("head_branch", ""),
                    runNumber = obj.optInt("run_number", 0)
                )
            )
        }
        return list
    }

    fun fetchArtifacts(token: String, owner: String, repo: String, runId: Long): List<WorkflowArtifact> {
        val url = "https://api.github.com/repos/$owner/$repo/actions/runs/$runId/artifacts"
        val (code, body) = get(url, token)
        if (code !in 200..299) return emptyList()
        val arr = JSONObject(body).optJSONArray("artifacts") ?: return emptyList()
        val list = mutableListOf<WorkflowArtifact>()
        for (i in 0 until arr.length()) {
            val obj = arr.getJSONObject(i)
            list.add(
                WorkflowArtifact(
                    id = obj.optLong("id", 0L),
                    name = obj.optString("name", "artifact"),
                    sizeInBytes = obj.optLong("size_in_bytes", 0L),
                    expired = obj.optBoolean("expired", false),
                    archiveDownloadUrl = obj.optString("archive_download_url", "")
                )
            )
        }
        return list
    }

    fun downloadArtifactZip(token: String, downloadUrl: String, outFile: File): Boolean {
        val conn = (URL(downloadUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = false
            connectTimeout = 20_000
            readTimeout = 60_000
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("X-GitHub-Api-Version", API_VERSION)
            setRequestProperty("User-Agent", USER_AGENT)
        }
        val targetUrl = try {
            val code = conn.responseCode
            if (code in 300..399) {
                conn.getHeaderField("Location") ?: return false
            } else if (code in 200..299) {
                conn.inputStream.use { input ->
                    FileOutputStream(outFile).use { output -> input.copyTo(output) }
                }
                return outFile.isFile && outFile.length() > 0
            } else {
                return false
            }
        } finally {
            conn.disconnect()
        }

        val redirectConn = (URL(targetUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 20_000
            readTimeout = 90_000
            setRequestProperty("User-Agent", USER_AGENT)
        }
        return try {
            if (redirectConn.responseCode !in 200..299) return false
            redirectConn.inputStream.use { input ->
                FileOutputStream(outFile).use { output -> input.copyTo(output) }
            }
            outFile.isFile && outFile.length() > 0
        } finally {
            redirectConn.disconnect()
        }
    }
}
