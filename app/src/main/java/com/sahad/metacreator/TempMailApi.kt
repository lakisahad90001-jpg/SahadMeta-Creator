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
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlin.random.Random

class TempMailApi {
    private enum class Provider { PRIMARY_VN, TEMPFASTMAIL, MAIL_TM }

    private val json = "application/json".toMediaType()
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    private var provider: Provider = Provider.PRIMARY_VN
    private var token: String = ""
    var address: String = ""
        private set
    private var accountPassword: String = ""

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    private fun httpGet(url: String): String =
        client.newCall(
            Request.Builder().url(url)
                .header("User-Agent", Config.MOBILE_UA)
                .header("Accept", "application/json")
                .get().build()
        ).execute().use { resp ->
            val t = resp.body?.string() ?: ""
            if (!resp.isSuccessful) error("GET ${resp.code} ${t.take(60)}")
            t
        }

    suspend fun createInbox(): String = withContext(Dispatchers.IO) {
        val vnErr = runCatching { createPrimaryVn() }.exceptionOrNull()
        if (vnErr == null) {
            Logger.log("📧 Inbox: $address")
            return@withContext address
        }
        Logger.log("⚠️ Primary API skip: ${vnErr.message?.take(50)}")

        if (!ApiConfigStore.useBackupFallback) throw vnErr

        val fastErr = runCatching { createTempFastMail() }.exceptionOrNull()
        if (fastErr == null) {
            Logger.log("📧 Inbox (fast): $address")
            return@withContext address
        }
        Logger.log("⚠️ tempfastmail skip: ${fastErr.message?.take(40)}")

        createMailTm()
        Logger.log("📧 Inbox (tm): $address")
        address
    }

    private fun createPrimaryVn() {
        val base = ApiConfigStore.baseUrl.trimEnd('/')
        val key = ApiConfigStore.apiKey.trim()
        val domainsList = mutableListOf<String>()

        runCatching {
            val rawD = httpGet("$base?action=domains")
            val matches = Regex("[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}").findAll(rawD).map { it.value }.toList()
            for (d in matches) {
                val dl = d.lowercase()
                if (!dl.startsWith("tempmailapi.") && !dl.endsWith(".php") && !dl.endsWith(".json")) {
                    if (!domainsList.contains(d)) domainsList.add(d)
                }
            }
            if (domainsList.isEmpty()) {
                for (d in matches) {
                    if (!d.endsWith(".php") && !domainsList.contains(d)) domainsList.add(d)
                }
            }
        }
        val chosenDomain = if (domainsList.isNotEmpty()) domainsList.random() else "tempmailapi.io.vn"

        val customCreate = ApiConfigStore.customCreateUrl
        val createUrl = if (customCreate.isNotBlank()) {
            customCreate
                .replace("{api_key}", enc(key))
                .replace("{domain}", enc(chosenDomain))
        } else {
            "$base?action=create&api_key=${enc(key)}&domain=${enc(chosenDomain)}"
        }

        val raw = httpGet(createUrl)
        val parsedEmail = extractEmailFromRaw(raw)
        if (parsedEmail.isNullOrBlank()) error("No email in response: ${raw.take(70)}")
        address = parsedEmail
        token = ""
        provider = Provider.PRIMARY_VN
    }

    private fun extractEmailFromRaw(raw: String): String? {
        val t = raw.trim()
        runCatching {
            val o = JSONObject(t)
            for (k in listOf("email", "address", "mail", "account")) {
                val v = o.optString(k).trim()
                if (v.contains("@")) return v
            }
            o.optJSONObject("data")?.let { d ->
                for (k in listOf("email", "address", "mail")) {
                    val v = d.optString(k).trim()
                    if (v.contains("@")) return v
                }
            }
        }
        return Regex("[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}").find(t)?.value
    }

    private fun createTempFastMail() {
        val req = Request.Builder()
            .url("https://tempfastmail.com/api/email-box")
            .header("User-Agent", Config.MOBILE_UA)
            .header("Accept", "application/json")
            .post("".toRequestBody(null))
            .build()
        val raw = client.newCall(req).execute().use { resp ->
            val t = resp.body?.string() ?: ""
            if (!resp.isSuccessful) error("fast ${resp.code}")
            t
        }
        val obj = JSONObject(raw)
        address = obj.getString("email")
        token = obj.getString("uuid")
        provider = Provider.TEMPFASTMAIL
    }

    private suspend fun createMailTm() {
        val domainsRaw = httpGet("https://api.mail.tm/domains")
        val members = JSONObject(domainsRaw).getJSONArray("hydra:member")
        if (members.length() == 0) error("no mail.tm domain")
        val domain = members.getJSONObject(0).getString("domain")

        val user = buildString {
            append("smc")
            repeat(10) { append(('a'..'z').random()) }
            append(Random.nextInt(100, 999))
        }
        address = "$user@$domain"
        val pool = ('a'..'z') + ('0'..'9')
        accountPassword = buildString { repeat(16) { append(pool.random()) } }
        provider = Provider.MAIL_TM

        postJson("https://api.mail.tm/accounts", JSONObject().apply {
            put("address", address); put("password", accountPassword)
        })
        delay(1200)
        val raw = postJson("https://api.mail.tm/token", JSONObject().apply {
            put("address", address); put("password", accountPassword)
        })
        token = JSONObject(raw).getString("token")
    }

    private fun postJson(url: String, body: JSONObject): String =
        client.newCall(
            Request.Builder().url(url)
                .header("User-Agent", Config.MOBILE_UA)
                .post(body.toString().toRequestBody(json)).build()
        ).execute().use { resp ->
            val text = resp.body?.string() ?: ""
            if (!resp.isSuccessful) error("$url -> ${resp.code}")
            text
        }

    private fun extractMessagesArray(raw: String): JSONArray {
        val t = raw.trim()
        if (t.startsWith("[")) return JSONArray(t)
        return runCatching {
            val o = JSONObject(t)
            for (k in listOf("emails", "messages", "data", "list", "items", "inbox")) {
                o.optJSONArray(k)?.let { return@runCatching it }
            }
            o.optJSONObject("data")?.let { d ->
                for (k in listOf("emails", "messages", "list", "items")) {
                    d.optJSONArray(k)?.let { return@runCatching it }
                }
            }
            JSONArray()
        }.getOrDefault(JSONArray())
    }

    private fun extractSixDigits(text: String): String? {
        val clean = text.replace(Regex("https?://\\S+"), " ")
            .replace(Regex("\\b\\d{2}:\\d{2}(:\\d{2})?\\b"), " ")
        Regex("(?i)(?:code|otp|pin|verification|confirm)[^\\d\\n]{0,16}(\\d{6})\\b").find(clean)?.let {
            return it.groupValues[1]
        }
        Regex("\\b(\\d{6})\\b").find(clean)?.let { return it.groupValues[1] }
        Regex("\\b(\\d{3})[-\\s](\\d{3})\\b").find(clean)?.let {
            return it.groupValues[1] + it.groupValues[2]
        }
        return null
    }

    private fun msgKey(e: JSONObject): String {
        val id = e.optString("id").ifBlank { e.optString("mail_id").ifBlank { e.optString("uuid") } }
        if (id.isNotBlank()) return id
        return "${e.optString("date")}|${e.optString("created_at")}|${e.optString("subject")}|${e.optString("from")}"
    }

    suspend fun pollForCode(timeoutMs: Long = 120_000): String? = withContext(Dispatchers.IO) {
        val deadline = System.currentTimeMillis() + timeoutMs
        val loggedIds = HashSet<String>()
        val noCodeIds = HashSet<String>()

        while (System.currentTimeMillis() < deadline) {
            try {
                when (provider) {
                    Provider.PRIMARY_VN -> {
                        val base = ApiConfigStore.baseUrl.trimEnd('/')
                        val key = ApiConfigStore.apiKey.trim()
                        val listUrl = if (ApiConfigStore.customListUrl.isNotBlank()) {
                            ApiConfigStore.customListUrl
                                .replace("{api_key}", enc(key))
                                .replace("{email}", enc(address))
                        } else {
                            "$base?action=list&api_key=${enc(key)}&email=${enc(address)}&limit=20"
                        }

                        val rawList = httpGet(listUrl)
                        val arr = extractMessagesArray(rawList)
                        for (i in 0 until arr.length()) {
                            val item = arr.getJSONObject(i)
                            val id = msgKey(item)
                            if (id in noCodeIds) continue

                            val sub = item.optString("subject")
                            val blob = listOf(
                                sub,
                                item.optString("text"),
                                item.optString("body"),
                                item.optString("content"),
                                item.optString("intro")
                            ).joinToString(" ")
                            if (loggedIds.add(id)) {
                                Logger.log("📬 Mail: ${sub.ifBlank { blob }.trim().take(50)}")
                            }
                            extractSixDigits(blob)?.let { return@withContext it }

                            val htmlInline = (item.optString("html") + " " + item.optString("body_html"))
                                .replace(Regex("<[^>]+>"), " ")
                            extractSixDigits(htmlInline)?.let { return@withContext it }

                            // Read full message via action=read
                            val readUrl = if (ApiConfigStore.customReadUrl.isNotBlank()) {
                                ApiConfigStore.customReadUrl
                                    .replace("{api_key}", enc(key))
                                    .replace("{email}", enc(address))
                                    .replace("{id}", enc(id))
                            } else if (item.optString("id").isNotBlank() || item.optString("mail_id").isNotBlank()) {
                                "$base?action=read&api_key=${enc(key)}&email=${enc(address)}&id=${enc(id)}"
                            } else {
                                "$base?action=read&api_key=${enc(key)}&email=${enc(address)}"
                            }
                            val rawRead = runCatching { httpGet(readUrl) }.getOrNull() ?: ""
                            if (rawRead.isNotBlank()) {
                                val cleanedRead = rawRead.replace(Regex("<[^>]+>"), " ")
                                extractSixDigits(cleanedRead)?.let { return@withContext it }
                            }
                            noCodeIds.add(id)
                        }

                        if (arr.length() == 0) {
                            val fallbackReadUrl = if (ApiConfigStore.customReadUrl.isNotBlank()) {
                                ApiConfigStore.customReadUrl
                                    .replace("{api_key}", enc(key))
                                    .replace("{email}", enc(address))
                                    .replace("{id}", "")
                            } else {
                                "$base?action=read&api_key=${enc(key)}&email=${enc(address)}"
                            }
                            val rawRead = runCatching { httpGet(fallbackReadUrl) }.getOrNull() ?: ""
                            if (rawRead.isNotBlank() && rawRead.contains("code", ignoreCase = true)) {
                                extractSixDigits(rawRead.replace(Regex("<[^>]+>"), " "))?.let { return@withContext it }
                            }
                        }
                    }

                    Provider.TEMPFASTMAIL -> {
                        val raw = httpGet("https://tempfastmail.com/api/email-box/$token/emails")
                        val arr = extractMessagesArray(raw)
                        for (i in 0 until arr.length()) {
                            val e = arr.getJSONObject(i)
                            val key = msgKey(e)
                            if (key in noCodeIds) continue
                            val sub = e.optString("subject")
                            val plain = "$sub ${e.optString("text")} ${e.optString("body")}"
                            if (loggedIds.add(key)) Logger.log("📬 Mail: ${sub.ifBlank { plain }.trim().take(50)}")
                            extractSixDigits(plain)?.let { return@withContext it }
                            val htmlClean = e.optString("html").replace(Regex("<[^>]+>"), " ")
                            extractSixDigits(htmlClean)?.let { return@withContext it }
                            noCodeIds.add(key)
                        }
                    }

                    Provider.MAIL_TM -> {
                        val raw = client.newCall(
                            Request.Builder().url("https://api.mail.tm/messages")
                                .header("Authorization", "Bearer $token").get().build()
                        ).execute().use { it.body?.string() ?: "" }
                        val list = JSONObject(raw).getJSONArray("hydra:member")
                        for (i in 0 until list.length()) {
                            val item = list.getJSONObject(i)
                            val id = item.getString("id")
                            if (id in noCodeIds) continue
                            val det = client.newCall(
                                Request.Builder().url("https://api.mail.tm/messages/$id")
                                    .header("Authorization", "Bearer $token").get().build()
                            ).execute().use { it.body?.string() ?: "" }
                            val d = JSONObject(det)
                            val sub = d.optString("subject")
                            if (loggedIds.add(id)) Logger.log("📬 Mail: ${sub.take(50)}")
                            extractSixDigits("$sub ${d.optString("text")}")?.let { return@withContext it }
                            extractSixDigits(d.optString("html").replace(Regex("<[^>]+>"), " "))?.let { return@withContext it }
                            noCodeIds.add(id)
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.log("⚠️ Mail poll: ${e.message?.take(45)}")
            }
            delay(3200)
        }
        null
    }
}
