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

    private fun get(url: String): String {
        client.newCall(
            Request.Builder().url(url)
                .header("Authorization", "Bearer $token").get().build()
        ).execute().use { resp ->
            if (resp.code == 401 && address.isNotEmpty()) {
                resp.close()
                token = login()
                return client.newCall(
                    Request.Builder().url(url)
                        .header("Authorization", "Bearer $token").get().build()
                ).execute().use { r2 ->
                    val t2 = r2.body?.string() ?: ""
                    if (!r2.isSuccessful) error("mail.tm $url -> ${r2.code}")
                    t2
                }
            }
            val text = resp.body?.string() ?: ""
            if (!resp.isSuccessful) error("mail.tm $url -> ${resp.code}")
            return text
        }
    }

    private fun extractSixDigits(text: String): String? {
        Regex("\\b(\\d{6})\\b").find(text)?.let { return it.groupValues[1] }
        Regex("\\b(\\d{3})[-\\s](\\d{3})\\b").find(text)?.let {
            return it.groupValues[1] + it.groupValues[2]
        }
        return null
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
        val loggedIds = HashSet<String>()
        val noCodeIds = HashSet<String>()

        while (System.currentTimeMillis() < deadline) {
            try {
                val list = JSONObject(get("https://api.mail.tm/messages"))
                    .getJSONArray("hydra:member")
                for (i in 0 until list.length()) {
                    val item = list.getJSONObject(i)
                    val id = item.getString("id")
                    if (id in ignoreIds || id in noCodeIds) continue

                    val listSub = item.optString("subject")
                    val listIntro = item.optString("intro")
                    if (loggedIds.add(id)) {
                        Logger.log("📬 Mail: ${listSub.ifBlank { listIntro }.take(50)}")
                    }
                    extractSixDigits("$listSub $listIntro")?.let { return@withContext it }

                    delay(400)
                    val detail = JSONObject(get("https://api.mail.tm/messages/$id"))
                    val subject = detail.optString("subject")
                    val textBody = detail.optString("text") + " " + subject
                    extractSixDigits(textBody)?.let { return@withContext it }

                    val htmlBody = detail.optString("html")
                        .replace(Regex("<[^>]+>"), " ")
                    extractSixDigits(htmlBody)?.let { return@withContext it }

                    noCodeIds.add(id)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.log("⚠️ Mail poll: ${e.message?.take(45)}")
            }
            delay(3500)
        }
        null
    }
}
