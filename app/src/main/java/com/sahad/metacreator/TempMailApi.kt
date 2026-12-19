package com.sahad.metacreator

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import kotlin.random.Random

class TempMailApi {
    private enum class Provider { TEMPMAIL_LOL, MAIL_GW, MAIL_TM }

    private val json = "application/json".toMediaType()
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    private var provider: Provider = Provider.TEMPMAIL_LOL
    private var baseUrl: String = "https://api.tempmail.lol"
    private var token: String = ""
    var address: String = ""
        private set
    private var accountPassword: String = ""

    suspend fun createInbox(): String = withContext(Dispatchers.IO) {
        val lolErr = runCatching { createTempMailLol() }.exceptionOrNull()
        if (lolErr == null) {
            Logger.log("📧 Inbox: $address")
            return@withContext address
        }
        Logger.log("⚠️ tempmail.lol skip: ${lolErr.message?.take(35)}")

        val gwErr = runCatching { createMailTmStyle("https://api.mail.gw", Provider.MAIL_GW) }.exceptionOrNull()
        if (gwErr == null) {
            Logger.log("📧 Inbox: $address")
            return@withContext address
        }
        Logger.log("⚠️ mail.gw skip: ${gwErr.message?.take(35)}")

        createMailTmStyle("https://api.mail.tm", Provider.MAIL_TM)
        Logger.log("📧 Inbox: $address")
        address
    }

    private fun createTempMailLol() {
        val body = "{}".toRequestBody(json)
        val req = Request.Builder()
            .url("https://api.tempmail.lol/v2/inbox/create")
            .header("User-Agent", Config.MOBILE_UA)
            .header("Accept", "application/json")
            .post(body)
            .build()
        val raw = client.newCall(req).execute().use { resp ->
            val t = resp.body?.string() ?: ""
            if (!resp.isSuccessful) error("lol ${resp.code}")
            t
        }
        val obj = JSONObject(raw)
        address = obj.getString("address")
        token = obj.getString("token")
        provider = Provider.TEMPMAIL_LOL
        baseUrl = "https://api.tempmail.lol"
    }

    private suspend fun createMailTmStyle(base: String, prov: Provider) {
        val domainsRaw = client.newCall(
            Request.Builder().url("$base/domains")
                .header("User-Agent", Config.MOBILE_UA)
                .get().build()
        ).execute().use { resp ->
            val b = resp.body?.string() ?: ""
            if (!resp.isSuccessful) error("$base domains ${resp.code}")
            b
        }
        val members = JSONObject(domainsRaw).getJSONArray("hydra:member")
        if (members.length() == 0) error("no domain at $base")
        val domain = members.getJSONObject(0).getString("domain")

        val user = buildString {
            append("smc")
            repeat(10) { append(('a'..'z').random()) }
            append(Random.nextInt(100, 999))
        }
        address = "$user@$domain"
        val pool = ('a'..'z') + ('0'..'9')
        accountPassword = buildString { repeat(16) { append(pool.random()) } }
        baseUrl = base
        provider = prov

        postJson("$base/accounts", JSONObject().apply {
            put("address", address)
            put("password", accountPassword)
        })
        delay(1200)
        token = loginMailTmStyle()
    }

    private fun loginMailTmStyle(): String {
        val body = JSONObject().apply {
            put("address", address)
            put("password", accountPassword)
        }
        val raw = postJson("$baseUrl/token", body)
        return JSONObject(raw).getString("token")
    }

    private fun postJson(url: String, body: JSONObject): String =
        client.newCall(
            Request.Builder().url(url)
                .header("User-Agent", Config.MOBILE_UA)
                .post(body.toString().toRequestBody(json)).build()
        ).execute().use { resp ->
            val text = resp.body?.string() ?: ""
            if (!resp.isSuccessful) error("$url -> ${resp.code} $text")
            text
        }

    private fun getAuth(url: String): String {
        client.newCall(
            Request.Builder().url(url)
                .header("User-Agent", Config.MOBILE_UA)
                .header("Authorization", "Bearer $token").get().build()
        ).execute().use { resp ->
            if (resp.code == 401 && provider != Provider.TEMPMAIL_LOL && address.isNotEmpty()) {
                resp.close()
                token = loginMailTmStyle()
                return client.newCall(
                    Request.Builder().url(url)
                        .header("User-Agent", Config.MOBILE_UA)
                        .header("Authorization", "Bearer $token").get().build()
                ).execute().use { r2 ->
                    val t2 = r2.body?.string() ?: ""
                    if (!r2.isSuccessful) error("$url -> ${r2.code}")
                    t2
                }
            }
            val text = resp.body?.string() ?: ""
            if (!resp.isSuccessful) error("$url -> ${resp.code}")
            return text
        }
    }

    private fun fetchLolEmails(): JSONArray {
        val raw = client.newCall(
            Request.Builder()
                .url("https://api.tempmail.lol/v2/inbox?token=$token")
                .header("User-Agent", Config.MOBILE_UA)
                .header("Accept", "application/json")
                .get().build()
        ).execute().use { resp ->
            val t = resp.body?.string() ?: ""
            if (!resp.isSuccessful) error("lol inbox ${resp.code}")
            t
        }
        return JSONObject(raw).optJSONArray("emails") ?: JSONArray()
    }

    private fun lolKey(e: JSONObject): String =
        "${e.optString("date")}|${e.optString("subject")}|${e.optString("body").take(30)}"

    private fun extractSixDigits(text: String): String? {
        Regex("\\b(\\d{6})\\b").find(text)?.let { return it.groupValues[1] }
        Regex("\\b(\\d{3})[-\\s](\\d{3})\\b").find(text)?.let {
            return it.groupValues[1] + it.groupValues[2]
        }
        return null
    }

    suspend fun snapshotMessageIds(): Set<String> = withContext(Dispatchers.IO) {
        runCatching {
            if (provider == Provider.TEMPMAIL_LOL) {
                val arr = fetchLolEmails()
                buildSet {
                    for (i in 0 until arr.length()) add(lolKey(arr.getJSONObject(i)))
                }
            } else {
                val list = JSONObject(getAuth("$baseUrl/messages")).getJSONArray("hydra:member")
                buildSet {
                    for (i in 0 until list.length()) add(list.getJSONObject(i).getString("id"))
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
                if (provider == Provider.TEMPMAIL_LOL) {
                    val arr = fetchLolEmails()
                    for (i in 0 until arr.length()) {
                        val e = arr.getJSONObject(i)
                        val key = lolKey(e)
                        if (key in ignoreIds || key in noCodeIds) continue

                        val sub = e.optString("subject")
                        val body = e.optString("body")
                        if (loggedIds.add(key)) {
                            Logger.log("📬 Mail: ${sub.ifBlank { body }.take(50)}")
                        }
                        extractSixDigits("$sub $body")?.let { return@withContext it }

                        val htmlClean = e.optString("html").replace(Regex("<[^>]+>"), " ")
                        extractSixDigits(htmlClean)?.let { return@withContext it }
                        noCodeIds.add(key)
                    }
                } else {
                    val list = JSONObject(getAuth("$baseUrl/messages")).getJSONArray("hydra:member")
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
                        val detail = JSONObject(getAuth("$baseUrl/messages/$id"))
                        val subject = detail.optString("subject")
                        val textBody = detail.optString("text") + " " + subject
                        extractSixDigits(textBody)?.let { return@withContext it }

                        val htmlBody = detail.optString("html").replace(Regex("<[^>]+>"), " ")
                        extractSixDigits(htmlBody)?.let { return@withContext it }
                        noCodeIds.add(id)
                    }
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
