package com.metaai.localchat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.json.JSONTokener

class MainActivity : AppCompatActivity() {

    private lateinit var store: SecureStore
    private lateinit var repo: ConfigRepository
    private lateinit var client: MetaAiClient
    private lateinit var adapter: ChatAdapter

    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val messages = mutableListOf<ChatMessage>()
    private var isBusy = false

    private lateinit var tvTitle: TextView
    private lateinit var tvEmptyTitle: TextView
    private lateinit var tvStatusBadge: TextView
    private lateinit var emptyState: LinearLayout
    private lateinit var rvMessages: RecyclerView
    private lateinit var etPrompt: EditText
    private lateinit var btnSend: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        store = SecureStore(applicationContext)
        repo = ConfigRepository(store)
        client = MetaAiClient(repo)

        val desiredMode = if (repo.isDarkMode()) {
            AppCompatDelegate.MODE_NIGHT_YES
        } else {
            AppCompatDelegate.MODE_NIGHT_NO
        }
        if (AppCompatDelegate.getDefaultNightMode() != desiredMode) {
            AppCompatDelegate.setDefaultNightMode(desiredMode)
        }

        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvTitle = findViewById(R.id.tvTitle)
        tvEmptyTitle = findViewById(R.id.tvEmptyTitle)
        tvStatusBadge = findViewById(R.id.tvStatusBadge)
        emptyState = findViewById(R.id.emptyState)
        rvMessages = findViewById(R.id.rvMessages)
        etPrompt = findViewById(R.id.etPrompt)
        btnSend = findViewById(R.id.btnSend)

        adapter = ChatAdapter(messages) { text ->
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("reply", text))
            Toast.makeText(this, getString(R.string.btn_copied), Toast.LENGTH_SHORT).show()
        }

        rvMessages.layoutManager = LinearLayoutManager(this)
        rvMessages.adapter = adapter

        messages.clear()
        messages.addAll(repo.loadHistory())
        adapter.notifyDataSetChanged()
        updateEmptyState()
        if (messages.isNotEmpty()) {
            rvMessages.scrollToPosition(messages.size - 1)
        }

        refreshHeaderStatus()

        findViewById<View>(R.id.btnNewChat).setOnClickListener {
            messages.clear()
            repo.saveHistory(messages)
            adapter.notifyDataSetChanged()
            updateEmptyState()
        }

        findViewById<View>(R.id.btnTheme).setOnClickListener {
            val nextDark = !repo.isDarkMode()
            repo.setDarkMode(nextDark)
            AppCompatDelegate.setDefaultNightMode(
                if (nextDark) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO
            )
        }

        findViewById<View>(R.id.btnSettings).setOnClickListener { openSettingsDialog() }
        findViewById<View>(R.id.btnEmptySettings).setOnClickListener { openSettingsDialog() }
        btnSend.setOnClickListener { sendCurrentPrompt() }
    }

    override fun onDestroy() {
        super.onDestroy()
        uiScope.cancel()
    }

    private fun updateEmptyState() {
        val isEmpty = messages.isEmpty()
        emptyState.visibility = if (isEmpty) View.VISIBLE else View.GONE
        rvMessages.visibility = if (isEmpty) View.GONE else View.VISIBLE
    }

    private fun refreshHeaderStatus() {
        val s = repo.loadSettings()
        tvTitle.text = s.aiName
        tvEmptyTitle.text = s.aiName

        val isIg = s.mode == "ig"
        val authOk = if (isIg) repo.igSessionId.isNotEmpty() else repo.hasEctoSess()
        val docOk = s.docId.trim().isNotEmpty()

        val (label, bgRes, txtRes) = when {
            authOk && docOk -> Triple(
                if (isIg) "جاهز (IG)" else "جاهز (Meta AI)",
                R.color.badge_ok_bg,
                R.color.badge_ok_text
            )
            !authOk -> Triple(
                "يحتاج تسجيل دخول",
                R.color.badge_err_bg,
                R.color.badge_err_text
            )
            else -> Triple(
                "يحتاج doc_id",
                R.color.badge_warn_bg,
                R.color.badge_warn_text
            )
        }

        tvStatusBadge.text = label
        tvStatusBadge.setTextColor(ContextCompat.getColor(this, txtRes))
        val bg = tvStatusBadge.background.mutate() as? GradientDrawable
        bg?.setColor(ContextCompat.getColor(this, bgRes))
    }

    private fun sendCurrentPrompt() {
        if (isBusy) return
        val prompt = etPrompt.text.toString().trim()
        if (prompt.isEmpty()) return

        val settings = repo.loadSettings()
        val historySnapshot = messages.toList()

        messages.add(ChatMessage("user", prompt))
        repo.saveHistory(messages)
        adapter.notifyItemInserted(messages.size - 1)
        updateEmptyState()
        rvMessages.scrollToPosition(messages.size - 1)
        etPrompt.setText("")

        isBusy = true
        btnSend.isEnabled = false
        btnSend.text = getString(R.string.btn_sending)

        uiScope.launch {
            val result = withContext(Dispatchers.IO) {
                client.sendChat(prompt, historySnapshot, settings)
            }
            when (result) {
                is ChatResult.Success -> {
                    messages.add(ChatMessage("assistant", result.reply, result.raw))
                }
                is ChatResult.Error -> {
                    messages.add(ChatMessage("error", result.message, result.raw))
                }
            }
            repo.saveHistory(messages)
            adapter.notifyItemInserted(messages.size - 1)
            updateEmptyState()
            rvMessages.scrollToPosition(messages.size - 1)

            isBusy = false
            btnSend.isEnabled = true
            btnSend.text = getString(R.string.btn_send)
        }
    }

    private fun openSettingsDialog() {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_settings, null)
        val dialog = AlertDialog.Builder(this).setView(view).create()

        val s = repo.loadSettings()

        val settingsScroll = view.findViewById<ScrollView>(R.id.settingsScroll)
        val tvFeedback = view.findViewById<TextView>(R.id.tvSettingsFeedback)
        val etAiName = view.findViewById<EditText>(R.id.etAiName)
        val etSystemPrompt = view.findViewById<EditText>(R.id.etSystemPrompt)
        val cbIncludeSystem = view.findViewById<CheckBox>(R.id.cbIncludeSystem)
        val cbIncludeHistory = view.findViewById<CheckBox>(R.id.cbIncludeHistory)
        val spMode = view.findViewById<Spinner>(R.id.spMode)
        val etProxy = view.findViewById<EditText>(R.id.etProxy)

        val layoutMetaAuth = view.findViewById<LinearLayout>(R.id.layoutMetaAuth)
        val tvMetaAuthStatus = view.findViewById<TextView>(R.id.tvMetaAuthStatus)
        val etFrlToken = view.findViewById<EditText>(R.id.etFrlToken)
        val btnMetaLogin = view.findViewById<Button>(R.id.btnMetaLogin)
        val btnMetaRefresh = view.findViewById<Button>(R.id.btnMetaRefresh)
        val btnClearMeta = view.findViewById<Button>(R.id.btnClearMeta)

        val layoutIgAuth = view.findViewById<LinearLayout>(R.id.layoutIgAuth)
        val tvIgAuthStatus = view.findViewById<TextView>(R.id.tvIgAuthStatus)
        val spIgHost = view.findViewById<Spinner>(R.id.spIgHost)
        val etIgSession = view.findViewById<EditText>(R.id.etIgSession)
        val etIgCsrf = view.findViewById<EditText>(R.id.etIgCsrf)
        val btnClearIg = view.findViewById<Button>(R.id.btnClearIg)

        val layoutMetaGraphqlExtras = view.findViewById<LinearLayout>(R.id.layoutMetaGraphqlExtras)
        val etDocId = view.findViewById<EditText>(R.id.etDocId)
        val etMetaEndpoint = view.findViewById<EditText>(R.id.etMetaEndpoint)
        val spRequestFormat = view.findViewById<Spinner>(R.id.spRequestFormat)
        val etVariables = view.findViewById<EditText>(R.id.etVariables)
        val etExtraHeaders = view.findViewById<EditText>(R.id.etExtraHeaders)
        val etResponsePath = view.findViewById<EditText>(R.id.etResponsePath)

        val modes = listOf("Meta AI (metaai_client)", "Instagram (ig_genai)")
        spMode.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, modes).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        spMode.setSelection(if (s.mode == "ig") 1 else 0)

        val igHosts = listOf("ig (genai-graph.instagram.com)", "www (instagram.com/graphql/query)")
        spIgHost.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, igHosts).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        spIgHost.setSelection(if (s.igHost == "www") 1 else 0)

        val reqFormats = listOf("form (doc_id & variables)", "json ({\"doc_id\", \"variables\"})")
        spRequestFormat.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, reqFormats).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        spRequestFormat.setSelection(if (s.requestFormat == "json") 1 else 0)

        etAiName.setText(s.aiName)
        etSystemPrompt.setText(s.systemPrompt)
        cbIncludeSystem.isChecked = s.includeSystem
        cbIncludeHistory.isChecked = s.includeHistory
        etProxy.setText(s.proxy)
        etDocId.setText(s.docId)
        etMetaEndpoint.setText(s.metaEndpoint)
        etVariables.setText(s.variablesTemplate)
        etExtraHeaders.setText(s.extraHeaders)
        etResponsePath.setText(s.responsePath)

        fun updateAuthLabels() {
            val acc = repo.metaAccountId
            tvMetaAuthStatus.text =
                "توكن FRL: " + (if (repo.frlToken.isNotEmpty()) "محفوظ" else "غير موجود") +
                    " | كوكي ecto_1_sess: " + (if (repo.hasEctoSess()) "نشط" else "غير موجود") +
                    (if (acc.isNotEmpty()) " | الحساب: $acc" else "")

            tvIgAuthStatus.text =
                "sessionid: " + (if (repo.igSessionId.isNotEmpty()) "محفوظ" else "غير موجود") +
                    " | csrftoken: " + (if (repo.igCsrf.isNotEmpty()) "محفوظ" else "غير محفوظ")
        }

        fun updateModeVisibility(pos: Int) {
            val isIg = pos == 1
            layoutMetaAuth.visibility = if (isIg) View.GONE else View.VISIBLE
            layoutMetaGraphqlExtras.visibility = if (isIg) View.GONE else View.VISIBLE
            layoutIgAuth.visibility = if (isIg) View.VISIBLE else View.GONE
        }

        fun showFeedback(msg: String, ok: Boolean) {
            tvFeedback.visibility = View.VISIBLE
            tvFeedback.text = msg
            val bg = tvFeedback.background.mutate() as? GradientDrawable
            bg?.setColor(ContextCompat.getColor(this, if (ok) R.color.badge_ok_bg else R.color.bubble_err_bg))
            bg?.setStroke(2, ContextCompat.getColor(this, if (ok) R.color.accent else R.color.bubble_err_border))
            tvFeedback.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
            settingsScroll.post { settingsScroll.smoothScrollTo(0, 0) }
        }

        updateAuthLabels()
        updateModeVisibility(spMode.selectedItemPosition)

        spMode.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, v: View?, position: Int, id: Long) {
                updateModeVisibility(position)
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        view.findViewById<View>(R.id.btnCloseSettings).setOnClickListener {
            dialog.dismiss()
        }

        btnMetaLogin.setOnClickListener {
            btnMetaLogin.isEnabled = false
            btnMetaRefresh.isEnabled = false
            showFeedback("جاري تنفيذ تسجيل الدخول (3 خطوات)...", true)
            val tok = etFrlToken.text.toString().trim()
            val px = etProxy.text.toString().trim()
            uiScope.launch {
                val res = withContext(Dispatchers.IO) { client.runLogin(tok, px) }
                btnMetaLogin.isEnabled = true
                btnMetaRefresh.isEnabled = true
                when (res) {
                    is AuthResult.Success -> {
                        etFrlToken.setText("")
                        showFeedback(res.log, true)
                        updateAuthLabels()
                        refreshHeaderStatus()
                    }
                    is AuthResult.Error -> showFeedback(res.message, false)
                }
            }
        }

        btnMetaRefresh.setOnClickListener {
            btnMetaLogin.isEnabled = false
            btnMetaRefresh.isEnabled = false
            showFeedback("جاري تجديد ecto1_token...", true)
            val tok = etFrlToken.text.toString().trim()
            val px = etProxy.text.toString().trim()
            uiScope.launch {
                val res = withContext(Dispatchers.IO) { client.runRefresh(tok, px) }
                btnMetaLogin.isEnabled = true
                btnMetaRefresh.isEnabled = true
                when (res) {
                    is AuthResult.Success -> {
                        etFrlToken.setText("")
                        showFeedback(res.log, true)
                        updateAuthLabels()
                        refreshHeaderStatus()
                    }
                    is AuthResult.Error -> showFeedback(res.message, false)
                }
            }
        }

        btnClearMeta.setOnClickListener {
            repo.clearMetaSession()
            updateAuthLabels()
            refreshHeaderStatus()
            showFeedback("تم مسح جلسة Meta AI المحفوظة.", true)
        }

        btnClearIg.setOnClickListener {
            repo.clearIgSecrets()
            updateAuthLabels()
            refreshHeaderStatus()
            showFeedback("تم مسح كوكيز إنستغرام المحفوظة.", true)
        }

        view.findViewById<View>(R.id.btnSaveSettings).setOnClickListener {
            val varsText = etVariables.text.toString().ifBlank { "{}" }
            val hdrsText = etExtraHeaders.text.toString().ifBlank { "{}" }

            try {
                JSONTokener(varsText).nextValue()
            } catch (e: Exception) {
                showFeedback("قالب variables ليس JSON صالحاً: ${e.message}", false)
                return@setOnClickListener
            }
            try {
                val v = JSONTokener(hdrsText).nextValue()
                if (v !is JSONObject) {
                    showFeedback("حقل extra_headers يجب أن يكون كائن JSON.", false)
                    return@setOnClickListener
                }
            } catch (e: Exception) {
                showFeedback("حقل extra_headers ليس JSON صالحاً: ${e.message}", false)
                return@setOnClickListener
            }

            val igSessIn = etIgSession.text.toString().trim()
            val igCsrfIn = etIgCsrf.text.toString().trim()
            if (igSessIn.isNotEmpty()) repo.igSessionId = igSessIn
            if (igCsrfIn.isNotEmpty()) repo.igCsrf = igCsrfIn
            etIgSession.setText("")
            etIgCsrf.setText("")

            val updated = AppSettings(
                mode = if (spMode.selectedItemPosition == 1) "ig" else "metaai",
                aiName = etAiName.text.toString().trim().ifEmpty { "مساعدي الخاص" },
                systemPrompt = etSystemPrompt.text.toString(),
                includeSystem = cbIncludeSystem.isChecked,
                includeHistory = cbIncludeHistory.isChecked,
                proxy = etProxy.text.toString().trim(),
                docId = etDocId.text.toString().trim(),
                metaEndpoint = etMetaEndpoint.text.toString().trim().ifEmpty { "/api/graphql" },
                requestFormat = if (spRequestFormat.selectedItemPosition == 1) "json" else "form",
                igHost = if (spIgHost.selectedItemPosition == 1) "www" else "ig",
                variablesTemplate = varsText,
                extraHeaders = hdrsText,
                responsePath = etResponsePath.text.toString().trim(),
                darkMode = repo.isDarkMode()
            )
            repo.saveSettings(updated)
            updateAuthLabels()
            refreshHeaderStatus()
            showFeedback("تم حفظ الإعدادات بنجاح.", true)
        }

        dialog.show()
        dialog.window?.setLayout(
            (resources.displayMetrics.widthPixels * 0.96).toInt(),
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    private class ChatAdapter(
        private val items: List<ChatMessage>,
        private val onCopy: (String) -> Unit
    ) : RecyclerView.Adapter<ChatAdapter.MsgVH>() {

        class MsgVH(view: View) : RecyclerView.ViewHolder(view) {
            val outer: LinearLayout = view.findViewById(R.id.msgOuter)
            val bubble: LinearLayout = view.findViewById(R.id.msgBubble)
            val tvText: TextView = view.findViewById(R.id.tvMsgText)
            val btnCopy: TextView = view.findViewById(R.id.btnCopyMsg)
            val btnToggleRaw: TextView = view.findViewById(R.id.btnToggleRaw)
            val tvRaw: TextView = view.findViewById(R.id.tvRawJson)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): MsgVH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_message, parent, false)
            return MsgVH(v)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: MsgVH, position: Int) {
            val m = items[position]
            val ctx = holder.itemView.context

            holder.tvText.text = m.text
            holder.tvRaw.visibility = View.GONE
            holder.btnToggleRaw.text = ctx.getString(R.string.btn_show_raw)

            val lp = holder.bubble.layoutParams as LinearLayout.LayoutParams
            val screenW = ctx.resources.displayMetrics.widthPixels
            val maxW = (screenW * 0.85).toInt()

            when (m.role) {
                "user" -> {
                    holder.outer.gravity = Gravity.START
                    lp.width = ViewGroup.LayoutParams.WRAP_CONTENT
                    holder.bubble.setBackgroundResource(R.drawable.bg_msg_user)
                    holder.tvText.setTextColor(ContextCompat.getColor(ctx, R.color.bubble_user_text))
                    holder.btnCopy.setTextColor(ColorStateList.valueOf(0xCCFFFFFF.toInt()))
                    holder.tvText.maxWidth = maxW
                }
                "error" -> {
                    holder.outer.gravity = Gravity.FILL_HORIZONTAL
                    lp.width = ViewGroup.LayoutParams.MATCH_PARENT
                    holder.bubble.setBackgroundResource(R.drawable.bg_msg_error)
                    holder.tvText.setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
                    holder.btnCopy.setTextColor(ContextCompat.getColor(ctx, R.color.text_muted))
                    holder.tvText.maxWidth = Integer.MAX_VALUE
                }
                else -> {
                    holder.outer.gravity = Gravity.END
                    lp.width = ViewGroup.LayoutParams.WRAP_CONTENT
                    holder.bubble.setBackgroundResource(R.drawable.bg_msg_bot)
                    holder.tvText.setTextColor(ContextCompat.getColor(ctx, R.color.bubble_bot_text))
                    holder.btnCopy.setTextColor(ContextCompat.getColor(ctx, R.color.text_muted))
                    holder.tvText.maxWidth = maxW
                }
            }
            holder.bubble.layoutParams = lp

            holder.btnCopy.setOnClickListener { onCopy(m.text) }

            if (m.raw.isNotEmpty()) {
                holder.btnToggleRaw.visibility = View.VISIBLE
                holder.tvRaw.text = m.raw
                holder.btnToggleRaw.setOnClickListener {
                    val show = holder.tvRaw.visibility != View.VISIBLE
                    holder.tvRaw.visibility = if (show) View.VISIBLE else View.GONE
                    holder.btnToggleRaw.text = ctx.getString(
                        if (show) R.string.btn_hide_raw else R.string.btn_show_raw
                    )
                }
            } else {
                holder.btnToggleRaw.visibility = View.GONE
                holder.tvRaw.text = ""
            }
        }
    }
}
