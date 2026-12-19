package com.sahad.metacreator

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import kotlin.random.Random

class TempMailApi {
    private val json = "application/json".toMediaType()
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    private var token: String = ""
    var address: String = ""
        private set
    private var accountPassword: String = ""

    suspend fun createInbox(): String = withContext(Dispatchers.IO) {
        val domainsRaw = client.newCall(
            Request.Builder().url("https://api.mail.tm/domains").get().build()
        ).execute().use { resp ->
            val body = resp.body?.string() ?: ""
            if (!resp.isSuccessful) error("mail.tm domains -> ${resp.code} $body")
            body
        }

        val members = JSONObject(domainsRaw).getJSONArray("hydra:member")
        if (members.length() == 0) error("no mail.tm domain available")
        val domain = members.getJSONObject(0).getString("domain")

        val user = buildString {
            append("smc")
            repeat(10) { append(('a'..'z').random()) }
            append(Random.nextInt(100, 999))
        }
        address = "$user@$domain"
        val pool = ('a'..'z') + ('0'..'9')
        accountPassword = buildString { repeat(16) { append(pool.random()) } }

        post("https://api.mail.tm/accounts", JSONObject().apply {
            put("address", address)
            put("password", accountPassword)
        })
        delay(1200)
        token = login()
        Logger.log("📧 Inbox: $address")
        address
    }

    private fun login(): String {
        val body = JSONObject().apply {
            put("address", address)
            put("password", accountPassword)
        }
        val raw = post("https://api.mail.tm/token", body)
        return JSONObject(raw).getString("token")
    }

    private fun post(url: String, body: JSONObject): String =
        client.newCall(
            Request.Builder().url(url)
                .post(body.toString().toRequestBody(json)).build()
        ).execute().use { resp ->
            val text = resp.body?.string() ?: ""
            if (!resp.isSuccessful) error("mail.tm $url -> ${resp.code} $text")
            text
        }

    private fun get(url: String): String =
        client.newCall(
            Request.Builder().url(url)
                .header("Authorization", "Bearer $token").get().build()
        ).execute().use { resp ->
            val text = resp.body?.string() ?: ""
            if (!resp.isSuccessful) error("mail.tm $url -> ${resp.code}")
            text
        }

    suspend fun snapshotMessageIds(): Set<String> = withContext(Dispatchers.IO) {
        runCatching {
            val list = JSONObject(get("https://api.mail.tm/messages"))
                .getJSONArray("hydra:member")
            buildSet {
                for (i in 0 until list.length()) {
                    add(list.getJSONObject(i).getString("id"))
                }
            }
        }.getOrDefault(emptySet())
    }

    suspend fun pollForCode(
        timeoutMs: Long = 120_000,
        ignoreIds: Set<String> = emptySet()
    ): String? = withContext(Dispatchers.IO) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            try {
                val list = JSONObject(get("https://api.mail.tm/messages"))
                    .getJSONArray("hydra:member")
                for (i in 0 until list.length()) {
                    val id = list.getJSONObject(i).getString("id")
                    if (id in ignoreIds) continue
                    val detail = JSONObject(get("https://api.mail.tm/messages/$id"))
                    val subject = detail.optString("subject")
                    val textBody = detail.optString("text") + " " + subject
                    val lowerSub = subject.lowercase()
                    val isCodeMail = lowerSub.contains("code") ||
                            lowerSub.contains("confirm") ||
                            lowerSub.contains("verify") ||
                            lowerSub.contains("security") ||
                            lowerSub.contains("muse") ||
                            lowerSub.contains("meta")
                    if (isCodeMail) {
                        Regex("\\b(\\d{6})\\b").find(textBody)?.let { return@withContext it.value }
                        Regex("\\b(\\d{6})\\b").find(detail.optString("html"))?.let { return@withContext it.value }
                    }
                }
                for (i in 0 until list.length()) {
                    val id = list.getJSONObject(i).getString("id")
                    if (id in ignoreIds) continue
                    val detail = JSONObject(get("https://api.mail.tm/messages/$id"))
                    val textBody = detail.optString("text") + " " + detail.optString("subject")
                    Regex("\\b(\\d{6})\\b").find(textBody)?.let { return@withContext it.value }
                    Regex("\\b(\\d{6})\\b").find(detail.optString("html"))?.let { return@withContext it.value }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
            delay(3000)
        }
        null
    }
}
