package com.metaai.localchat

import okhttp3.Authenticator
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.Credentials
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

sealed class AuthResult {
    data class Success(val log: String) : AuthResult()
    data class Error(val message: String) : AuthResult()
}

sealed class ChatResult {
    data class Success(val reply: String, val raw: String, val extracted: Boolean) : ChatResult()
    data class Error(val message: String, val raw: String = "") : ChatResult()
}

private class MetaCookieJar(initial: Map<String, String>) : CookieJar {
    val store: ConcurrentHashMap<String, String> = ConcurrentHashMap(initial)

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (!url.host.endsWith("meta.ai")) return
        val now = System.currentTimeMillis()
        for (c in cookies) {
            if (c.value.isEmpty() || c.expiresAt < now) {
                store.remove(c.name)
            } else {
                store[c.name] = c.value
            }
        }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        if (!url.host.endsWith("meta.ai")) return emptyList()
        val result = mutableListOf<Cookie>()
        for ((k, v) in store) {
            if (k.isBlank() || v.isBlank()) continue
            try {
                result.add(
                    Cookie.Builder()
                        .name(k)
                        .value(v)
                        .domain(url.host)
                        .path("/")
                        .build()
                )
            } catch (_: IllegalArgumentException) {
                // ignore malformed cookie entries
            }
        }
        return result
    }
}

/**
 * Direct Kotlin/OkHttp port of metaai_client.py and ig_genai.py.
 */
class MetaAiClient(private val repo: ConfigRepository) {

    companion object {
        const val API_BASE = "https://api.meta.ai"
        const val WEB_BASE = "https://www.meta.ai"

        const val UA_APP = "stella/303.0.0.32.161 (Linux; Android 14; arm64-v8a)"
        const val UA_WEB =
            "Mozilla/5.0 (Linux; Android 14; SM-S918B) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

        const val IG_APP_ID = "936619743392459"
        const val UA_IG =
            "Mozilla/5.0 (Linux; Android 14; SM-S918B) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36 " +
                "Instagram 361.0.0.42.86 Android"

        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }

    private fun buildClient(proxyStr: String, cookieJar: CookieJar?): OkHttpClient {
        val b = OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)

        if (cookieJar != null) {
            b.cookieJar(cookieJar)
        }

        val trimmed = proxyStr.trim()
        if (trimmed.isNotEmpty()) {
            val uri = try {
                URI(trimmed)
            } catch (e: Exception) {
                throw IllegalArgumentException("صيغة البروكسي غير صالحة: ${e.message}")
            }
            val host = uri.host ?: throw IllegalArgumentException("عنوان مضيف البروكسي مفقود.")
            val scheme = (uri.scheme ?: "http").lowercase()
            val proxyType = when {
                scheme.startsWith("socks") -> Proxy.Type.SOCKS
                scheme == "http" || scheme == "https" -> Proxy.Type.HTTP
                else -> throw IllegalArgumentException("بروتوكول البروكسي غير مدعوم: $scheme (استخدم http أو socks5)")
            }
            val port = if (uri.port != -1) uri.port else if (proxyType == Proxy.Type.SOCKS) 1080 else 8080
            b.proxy(Proxy(proxyType, InetSocketAddress(host, port)))

            val userInfo = uri.userInfo
            if (!userInfo.isNullOrEmpty() && proxyType == Proxy.Type.HTTP) {
                val sep = userInfo.indexOf(':')
                val user = if (sep >= 0) userInfo.substring(0, sep) else userInfo
                val pass = if (sep >= 0) userInfo.substring(sep + 1) else ""
                val cred = Credentials.basic(user, pass)
                b.proxyAuthenticator(Authenticator { _, response ->
                    if (response.request.header("Proxy-Authorization") != null) {
                        null
                    } else {
                        response.request.newBuilder()
                            .header("Proxy-Authorization", cred)
                            .build()
                    }
                })
            }
        }

        return b.build()
    }

    fun runLogin(tokenInput: String, proxyStr: String): AuthResult {
        val frl = tokenInput.trim().ifEmpty { repo.frlToken }
        if (frl.isEmpty()) {
            return AuthResult.Error("أدخل frl_access_token أولاً.")
        }

        val jar = MetaCookieJar(repo.loadMetaCookies())
        val client = try {
            buildClient(proxyStr, jar)
        } catch (e: Exception) {
            return AuthResult.Error(e.message ?: "خطأ في إعداد البروكسي.")
        }

        val logs = mutableListOf<String>()
        return try {
            // 1) POST /proton/login
            val loginBody = JSONObject().put("frl_access_token", frl).toString()
            val loginReq = Request.Builder()
                .url("$API_BASE/proton/login")
                .header("User-Agent", UA_APP)
                .header("Accept", "application/json")
                .header("Authorization", "Bearer $frl")
                .post(loginBody.toRequestBody(JSON_MEDIA))
                .build()

            client.newCall(loginReq).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                val json = safeJsonObject(text)
                if (resp.code != 200) {
                    return AuthResult.Error("proton/login HTTP ${resp.code}: ${text.take(400)}")
                }
                val abra = json?.safeStr("access_token").orEmpty()
                if (abra.isEmpty()) {
                    return AuthResult.Error("proton/login لم يرجع access_token: ${text.take(400)}")
                }
                val accId = json?.safeStr("meta_account_id")
                    .orEmpty()
                    .ifEmpty { json?.safeStr("account_id").orEmpty() }

                repo.frlToken = frl
                repo.abraToken = abra
                repo.metaAccountId = accId
                logs.add("[+] proton/login OK  account=$accId")
            }

            // 2 + 3) ecto1_token + token-exchange
            val step23 = doEctoAndExchange(client, jar, frl, logs)
            if (step23 is AuthResult.Error) return step23

            AuthResult.Success(logs.joinToString("\n"))
        } catch (e: IOException) {
            AuthResult.Error("خطأ في الشبكة: ${e.message}")
        } catch (e: Exception) {
            AuthResult.Error("خطأ غير متوقع: ${e.message}")
        }
    }

    fun runRefresh(tokenInput: String, proxyStr: String): AuthResult {
        val frl = tokenInput.trim().ifEmpty { repo.frlToken }
        if (frl.isEmpty()) {
            return AuthResult.Error("لا يوجد frl_access_token محفوظ. أدخله أولاً.")
        }

        val jar = MetaCookieJar(repo.loadMetaCookies())
        val client = try {
            buildClient(proxyStr, jar)
        } catch (e: Exception) {
            return AuthResult.Error(e.message ?: "خطأ في إعداد البروكسي.")
        }

        val logs = mutableListOf<String>()
        return try {
            val res = doEctoAndExchange(client, jar, frl, logs)
            if (res is AuthResult.Error) res else {
                repo.frlToken = frl
                AuthResult.Success(logs.joinToString("\n"))
            }
        } catch (e: IOException) {
            AuthResult.Error("خطأ في الشبكة: ${e.message}")
        } catch (e: Exception) {
            AuthResult.Error("خطأ غير متوقع: ${e.message}")
        }
    }

    private fun doEctoAndExchange(
        client: OkHttpClient,
        jar: MetaCookieJar,
        frl: String,
        logs: MutableList<String>
    ): AuthResult {
        // 2) POST /proton/ecto1_token (fallback GET query)
        val bodyStr = JSONObject().put("frl_access_token", frl).toString()
        val postReq = Request.Builder()
            .url("$API_BASE/proton/ecto1_token")
            .header("User-Agent", UA_APP)
            .header("Accept", "application/json")
            .header("Authorization", "Bearer $frl")
            .post(bodyStr.toRequestBody(JSON_MEDIA))
            .build()

        var ectoText = ""
        var ectoCode = 0
        client.newCall(postReq).execute().use { resp ->
            ectoCode = resp.code
            ectoText = resp.body?.string().orEmpty()
        }

        if (ectoCode >= 400) {
            val getUrl = "$API_BASE/proton/ecto1_token".toHttpUrlOrNull()!!
                .newBuilder()
                .addQueryParameter("frl_access_token", frl)
                .build()
            val getReq = Request.Builder()
                .url(getUrl)
                .header("User-Agent", UA_APP)
                .header("Accept", "application/json")
                .header("Authorization", "Bearer $frl")
                .get()
                .build()
            client.newCall(getReq).execute().use { resp ->
                ectoCode = resp.code
                ectoText = resp.body?.string().orEmpty()
            }
        }

        if (ectoCode != 200) {
            return AuthResult.Error("ecto1_token HTTP $ectoCode: ${ectoText.take(400)}")
        }
        val ectoTok = safeJsonObject(ectoText)?.safeStr("ecto1_token").orEmpty()
        if (ectoTok.isEmpty()) {
            return AuthResult.Error("ecto1_token مفقود في الرد: ${ectoText.take(400)}")
        }
        repo.ecto1Token = ectoTok
        logs.add("[+] ecto1_token OK  len=${ectoTok.length}")

        // 3) POST www.meta.ai/api/auth/token-exchange
        val exBody = JSONObject().put("ecto1_token", ectoTok).toString()
        val exReq = Request.Builder()
            .url("$WEB_BASE/api/auth/token-exchange")
            .header("User-Agent", UA_WEB)
            .header("Accept", "application/json")
            .post(exBody.toRequestBody(JSON_MEDIA))
            .build()

        var exCode = 0
        var exText = ""
        client.newCall(exReq).execute().use { resp ->
            exCode = resp.code
            exText = resp.body?.string().orEmpty()
        }

        repo.saveMetaCookies(jar.store)
        val sess = jar.store["ecto_1_sess"]
        if (!sess.isNullOrEmpty()) {
            logs.add("[+] token-exchange OK  ecto_1_sess=${sess.take(16)}...")
        } else {
            logs.add("[?] HTTP $exCode دون كوكي ecto_1_sess: ${exText.take(300)}")
        }
        return AuthResult.Success(logs.joinToString("\n"))
    }

    fun sendChat(message: String, history: List<ChatMessage>, settings: AppSettings): ChatResult {
        val docId = settings.docId.trim()
        if (docId.isEmpty()) {
            return ChatResult.Error("حقل doc_id فارغ. افتح الإعدادات وأدخل رقم doc_id الملتقط من DevTools.")
        }

        val tplObj = try {
            JSONTokener(settings.variablesTemplate.ifBlank { "{}" }).nextValue()
        } catch (e: Exception) {
            return ChatResult.Error("قالب variables ليس بصيغة JSON صالحة: ${e.message}")
        }

        val extraHeadersObj = try {
            val v = JSONTokener(settings.extraHeaders.ifBlank { "{}" }).nextValue()
            if (v !is JSONObject) return ChatResult.Error("حقل extra_headers يجب أن يكون كائن JSON.")
            v
        } catch (e: Exception) {
            return ChatResult.Error("حقل extra_headers ليس بصيغة JSON صالحة: ${e.message}")
        }

        val fullPrompt = buildPromptText(message, history, settings)
        val variables = replacePrompt(tplObj, fullPrompt)
        val variablesJson = when (variables) {
            is JSONObject -> variables.toString()
            is JSONArray -> variables.toString()
            else -> "{}"
        }

        return try {
            if (settings.mode == "ig") {
                sendViaInstagram(docId, variablesJson, extraHeadersObj, settings)
            } else {
                sendViaMetaAi(docId, variables, variablesJson, extraHeadersObj, settings)
            }
        } catch (e: IllegalArgumentException) {
            ChatResult.Error(e.message ?: "إعدادات اتصال غير صالحة.")
        } catch (e: IOException) {
            ChatResult.Error("تعذّر الاتصال بالخادم: ${e.message}")
        } catch (e: Exception) {
            ChatResult.Error("خطأ غير متوقع: ${e.message}")
        }
    }

    private fun sendViaInstagram(
        docId: String,
        variablesJson: String,
        extraHeaders: JSONObject,
        settings: AppSettings
    ): ChatResult {
        val sessionId = repo.igSessionId
        val csrf = repo.igCsrf
        if (sessionId.isEmpty()) {
            return ChatResult.Error("لم يتم حفظ sessionid الخاص بإنستغرام بعد. افتح الإعدادات وأضفه.")
        }

        val url = when (settings.igHost) {
            "www" -> "https://www.instagram.com/graphql/query"
            else -> "https://genai-graph.instagram.com/graphql_www"
        }

        val cookieHeader = buildString {
            append("sessionid=$sessionId")
            if (csrf.isNotEmpty()) append("; csrftoken=$csrf")
        }

        val form = FormBody.Builder()
            .add("doc_id", docId)
            .add("variables", variablesJson)
            .add("server_timestamps", "true")
            .build()

        val lsd = UUID.randomUUID().toString().replace("-", "").take(23)
        val rb = Request.Builder()
            .url(url)
            .header("User-Agent", UA_IG)
            .header("X-IG-App-ID", IG_APP_ID)
            .header("X-IG-WWW-Claim", "0")
            .header("X-ASBD-ID", "129477")
            .header("X-Requested-With", "XMLHttpRequest")
            .header("Origin", "https://www.instagram.com")
            .header("Referer", "https://www.instagram.com/")
            .header("Accept", "*/*")
            .header("X-FB-Friendly-Name", "")
            .header("X-FB-LSD", lsd)
            .header("Cookie", cookieHeader)
            .post(form)

        if (csrf.isNotEmpty()) {
            rb.header("X-CSRFToken", csrf)
        }
        applyExtraHeaders(rb, extraHeaders)

        val client = buildClient(settings.proxy, null)
        return executeAndHandle(client, rb.build(), settings)
    }

    private fun sendViaMetaAi(
        docId: String,
        variablesObj: Any?,
        variablesJson: String,
        extraHeaders: JSONObject,
        settings: AppSettings
    ): ChatResult {
        val cookies = repo.loadMetaCookies()
        if (!cookies.containsKey("ecto_1_sess")) {
            return ChatResult.Error("لا توجد جلسة ecto_1_sess محفوظة. أدخل frl_access_token واضغط دخول في الإعدادات.")
        }

        val endpoint = settings.metaEndpoint.trim().ifEmpty { "/api/graphql" }
        val url = if (endpoint.startsWith("http://") || endpoint.startsWith("https://")) {
            endpoint
        } else {
            val path = if (endpoint.startsWith("/")) endpoint else "/$endpoint"
            "$WEB_BASE$path"
        }

        val rb = Request.Builder()
            .url(url)
            .header("User-Agent", UA_WEB)
            .header("Origin", WEB_BASE)
            .header("Referer", "$WEB_BASE/")
            .header("Accept", "*/*")

        if (settings.requestFormat == "json") {
            val payload = JSONObject().apply {
                put("doc_id", docId)
                put("variables", variablesObj ?: JSONObject())
            }.toString()
            rb.post(payload.toRequestBody(JSON_MEDIA))
        } else {
            val form = FormBody.Builder()
                .add("doc_id", docId)
                .add("variables", variablesJson)
                .add("server_timestamps", "true")
                .build()
            rb.post(form)
        }

        applyExtraHeaders(rb, extraHeaders)

        val jar = MetaCookieJar(cookies)
        val client = buildClient(settings.proxy, jar)
        val res = executeAndHandle(client, rb.build(), settings)
        repo.saveMetaCookies(jar.store)
        return res
    }

    private fun executeAndHandle(
        client: OkHttpClient,
        request: Request,
        settings: AppSettings
    ): ChatResult {
        client.newCall(request).execute().use { resp ->
            val rawText = resp.body?.string().orEmpty()
            val parsed = ResponseParser.parse(rawText, settings.responsePath)

            if (resp.code == 429) {
                val reset = resp.header("x-rate-limit-reset").orEmpty()
                val hint = if (reset.isNotEmpty()) " (إعادة الضبط: $reset)" else ""
                return ChatResult.Error(
                    "تم تجاوز حد الطلبات (HTTP 429)$hint. انتظر قليلاً ثم أعد المحاولة.",
                    parsed.rawPreview
                )
            }
            if (resp.code == 401 || resp.code == 403) {
                val hint = if (settings.mode == "metaai") {
                    "جرّب زر (تجديد ecto1) أو أعد إدخال frl_access_token."
                } else {
                    "تحقق من صلاحية sessionid و csrftoken لإنستغرام."
                }
                return ChatResult.Error(
                    "رُفضت الجلسة (HTTP ${resp.code}). $hint",
                    parsed.rawPreview
                )
            }
            if (resp.code >= 400) {
                return ChatResult.Error(
                    "أرجع الخادم خطأ (HTTP ${resp.code}). تحقق من doc_id وقالب variables أو افتح الرد الخام.",
                    parsed.rawPreview
                )
            }
            return ChatResult.Success(parsed.reply, parsed.rawPreview, parsed.extracted)
        }
    }

    private fun applyExtraHeaders(rb: Request.Builder, extra: JSONObject) {
        val keys = extra.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val v = extra.safeStr(k)
            if (k.isNotBlank() && v.isNotEmpty()) {
                rb.header(k, v)
            }
        }
    }

    private fun buildPromptText(
        message: String,
        history: List<ChatMessage>,
        settings: AppSettings
    ): String {
        val parts = mutableListOf<String>()
        val sys = settings.systemPrompt.trim()
        if (settings.includeSystem && sys.isNotEmpty()) {
            parts.add("[تعليمات المساعد:\n$sys]")
        }
        if (settings.includeHistory && history.isNotEmpty()) {
            val recent = history.takeLast(6)
            val lines = mutableListOf<String>()
            for (item in recent) {
                if (item.role == "error") continue
                val roleLabel = if (item.role == "user") "المستخدم" else "المساعد"
                val txt = item.text.trim()
                if (txt.isNotEmpty()) {
                    lines.add("$roleLabel: ${txt.take(800)}")
                }
            }
            if (lines.isNotEmpty()) {
                parts.add("[سياق المحادثة السابقة:\n${lines.joinToString("\n")}]")
            }
        }
        parts.add(message)
        return parts.joinToString("\n\n")
    }

    private fun replacePrompt(node: Any?, prompt: String): Any? {
        return when (node) {
            is String -> node.replace("{{PROMPT}}", prompt)
            is JSONArray -> {
                val arr = JSONArray()
                for (i in 0 until node.length()) {
                    arr.put(replacePrompt(node.opt(i), prompt))
                }
                arr
            }
            is JSONObject -> {
                val obj = JSONObject()
                val keys = node.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    obj.put(k, replacePrompt(node.opt(k), prompt))
                }
                obj
            }
            else -> node
        }
    }

    private fun JSONObject.safeStr(key: String): String {
        return if (!has(key) || isNull(key)) "" else optString(key, "")
    }

    private fun safeJsonObject(text: String): JSONObject? {
        return try {
            JSONObject(text)
        } catch (_: Exception) {
            null
        }
    }
}
