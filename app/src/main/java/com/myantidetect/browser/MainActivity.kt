package com.myantidetect.browser

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.text.TextUtils
import android.util.Log
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONObject
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebRequestError

class MainActivity : AppCompatActivity() {

    companion object {
        private const val HOME = "https://browserleaks.com/ip"
        private const val EXTENSION_URI = "resource://android/assets/extension/"

        // GeckoRuntime bitta jarayonda faqat bir marta yaratiladi.
        private var runtime: GeckoRuntime? = null
        private var guard: WebExtension? = null
        private var ready = false
    }

    private lateinit var store: ProfileStore
    private lateinit var profile: Profile
    private lateinit var geckoView: GeckoView
    private lateinit var urlInput: EditText
    private var session: GeckoSession? = null
    private var canGoBack = false
    private var lastUrl = HOME
    private var lastError: String? = null
    private val handler = Handler(Looper.getMainLooper())

    private val messageDelegate = object : WebExtension.MessageDelegate {
        override fun onMessage(
            nativeApp: String,
            message: Any,
            sender: WebExtension.MessageSender
        ): GeckoResult<Any>? {
            return when ((message as? JSONObject)?.optString("type")) {
                "getConfig" -> GeckoResult.fromValue<Any>(profile.configJson())
                "ready" -> {
                    if (!ready) {
                        ready = true
                        // Proksi va himoya skriptlari qo'llanishi uchun sahifa qayta ochiladi.
                        session?.loadUri(lastUrl)
                    }
                    GeckoResult.fromValue<Any>("ok")
                }
                else -> null
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        store = ProfileStore(this)
        profile = store.active()
        bindViews()

        // Sessiya darhol ochiladi; extension alohida, fonda o'rnatiladi.
        openSession(HOME)
        installExtension()
    }

    private fun bindViews() {
        geckoView = findViewById(R.id.geckoView)
        urlInput = findViewById(R.id.inputUrl)

        val profileButton = findViewById<Button>(R.id.btnProfile)
        profileButton.text = profile.name
        profileButton.setOnClickListener { showProfiles() }
        findViewById<Button>(R.id.btnGo).setOnClickListener { navigate() }
        findViewById<Button>(R.id.btnBack).setOnClickListener { goBack() }
        findViewById<Button>(R.id.btnRefresh).setOnClickListener { session?.reload() }
        findViewById<Button>(R.id.btnClear).setOnClickListener { confirmClear() }

        urlInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO) {
                navigate()
                true
            } else {
                false
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (canGoBack) session?.goBack() else moveTaskToBack(true)
            }
        })
    }

    private fun createRuntime(): GeckoRuntime {
        val settings = GeckoRuntimeSettings.Builder()
            .configFilePath(GeckoConfig.write(this, profile))
            .locales(arrayOf(profile.locale))
            .consoleOutput(false)
            .build()
        return GeckoRuntime.create(applicationContext, settings)
    }

    private fun installExtension() {
        val rt = runtime ?: return
        val installed = guard
        if (installed != null) {
            installed.setMessageDelegate(messageDelegate, "browser")
            return
        }
        try {
            rt.webExtensionController
                .installBuiltIn(EXTENSION_URI)
                .accept(
                    { extension ->
                        guard = extension
                        extension?.setMessageDelegate(messageDelegate, "browser")
                    },
                    { error -> report("Extension o'rnatilmadi", error) }
                )
        } catch (e: Throwable) {
            report("Extension o'rnatishda xato", e)
        }
        handler.postDelayed({
            if (!ready) {
                val state = if (guard == null) "o'rnatilmadi" else "o'rnatildi, lekin javob bermadi"
                toast("Extension $state. Canvas/WebGL himoyasi va SOCKS5 login ishlamasligi mumkin.")
            }
        }, 20000)
    }

    private fun openSession(url: String) {
        try {
            val rt = runtime ?: createRuntime().also { runtime = it }
            closeSession()

            val settings = GeckoSessionSettings.Builder()
                .contextId(profile.id)
                .userAgentOverride(profile.userAgent)
                .userAgentMode(GeckoSessionSettings.USER_AGENT_MODE_MOBILE)
                .build()
            val newSession = GeckoSession(settings)
            attachDelegates(newSession)
            newSession.open(rt)
            geckoView.setSession(newSession)
            session = newSession
            lastUrl = url
            newSession.loadUri(url)
        } catch (e: Throwable) {
            report("Brauzerni ochishda xato", e)
        }
    }

    private fun attachDelegates(target: GeckoSession) {
        target.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
                this@MainActivity.canGoBack = canGoBack
            }

            override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession>? {
                session.loadUri(uri)
                return null
            }

            override fun onLoadError(
                session: GeckoSession,
                uri: String?,
                error: WebRequestError
            ): GeckoResult<String>? {
                val message = "Sahifa ochilmadi: ${describe(error.code)} " +
                    "(code=${error.code}, category=${error.category})"
                toast(message)
                val html = "<meta name='viewport' content='width=device-width, initial-scale=1'>" +
                    "<h3>$message</h3><p>${TextUtils.htmlEncode(uri ?: "")}</p>"
                return GeckoResult.fromValue("data:text/html;charset=utf-8," + Uri.encode(html))
            }
        }
        target.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onPageStart(session: GeckoSession, url: String) {
                if (url.startsWith("data:") || url == "about:blank") return
                lastUrl = url
                if (!urlInput.hasFocus()) urlInput.setText(url)
            }
        }
        target.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onCrash(session: GeckoSession) {
                toast("Gecko sahifa jarayoni qulab tushdi (crash)")
                handler.post { openSession("about:blank") }
            }

            override fun onKill(session: GeckoSession) {
                toast("Android sahifa jarayonini to'xtatdi (xotira yetishmasligi mumkin)")
                handler.post { openSession("about:blank") }
            }
        }
        // Extension ishlamasa ham HTTP proksi login/paroli kiritiladi.
        target.promptDelegate = object : GeckoSession.PromptDelegate {
            override fun onAuthPrompt(
                session: GeckoSession,
                prompt: GeckoSession.PromptDelegate.AuthPrompt
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse>? {
                val flags = prompt.authOptions.flags
                val proxy = (flags and GeckoSession.PromptDelegate.AuthPrompt.AuthOptions.Flags.PROXY) != 0
                val failed =
                    (flags and GeckoSession.PromptDelegate.AuthPrompt.AuthOptions.Flags.PREVIOUS_FAILED) != 0
                if (!proxy || profile.username.isEmpty()) return null
                if (failed) {
                    toast("Proksi login yoki paroli qabul qilinmadi")
                    return null
                }
                return GeckoResult.fromValue(prompt.confirm(profile.username, profile.password))
            }
        }
    }

    private fun describe(code: Int): String = when (code) {
        WebRequestError.ERROR_UNKNOWN_HOST -> "domen topilmadi"
        WebRequestError.ERROR_CONNECTION_REFUSED -> "ulanish rad etildi"
        WebRequestError.ERROR_NET_TIMEOUT -> "kutish vaqti tugadi"
        WebRequestError.ERROR_NET_RESET -> "ulanish uzildi"
        WebRequestError.ERROR_OFFLINE -> "internet yo'q"
        WebRequestError.ERROR_PROXY_CONNECTION_REFUSED -> "proksi ulanishni rad etdi"
        WebRequestError.ERROR_UNKNOWN_PROXY_HOST -> "proksi host topilmadi"
        WebRequestError.ERROR_SECURITY_SSL -> "SSL xatosi"
        WebRequestError.ERROR_SECURITY_BAD_CERT -> "sertifikat xatosi"
        else -> "tarmoq xatosi"
    }

    private fun report(title: String, error: Throwable?) {
        val message = "$title: ${error?.javaClass?.simpleName}: ${error?.message}"
        lastError = message
        Log.e("MyAntiBrowser", title, error)
        toast(message)
    }

    // "Google" -> https://google.com, bo'sh joyli matn -> qidiruv.
    private fun toUrl(input: String): String? {
        val text = input.trim()
        val search = "https://www.google.com/search?q=" + Uri.encode(text)
        return when {
            text.isEmpty() -> null
            text.contains("://") || text.startsWith("about:") -> text
            text.contains(' ') -> search
            text.contains('.') || text.contains(':') -> "https://$text"
            text.matches(Regex("[A-Za-z0-9-]+")) -> "https://${text.lowercase()}.com"
            else -> search
        }
    }

    private fun closeSession() {
        val current = session ?: return
        geckoView.releaseSession()
        current.close()
        session = null
        canGoBack = false
    }

    private fun navigate() {
        val url = toUrl(urlInput.text.toString()) ?: return
        urlInput.clearFocus()
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(urlInput.windowToken, 0)
        val current = session
        if (current == null) {
            lastError = null
            openSession(url)
            if (session == null) toast(lastError ?: "Sessiya ochilmadi: sabab aniqlanmadi")
        } else {
            lastUrl = url
            current.loadUri(url)
        }
    }

    private fun goBack() {
        if (canGoBack) session?.goBack() else toast("Orqaga sahifa yo'q")
    }

    private fun showProfiles() {
        val profiles = store.all()
        val labels = profiles.map {
            (if (it.id == profile.id) "● " else "○ ") + "${it.name}  [${it.proxyType.uppercase()}]"
        }
        AlertDialog.Builder(this)
            .setTitle("Profillar")
            .setItems(labels.toTypedArray()) { _, index -> showActions(profiles[index]) }
            .setPositiveButton("+ Yangi profil") { _, _ ->
                showProfileEditor(this, Profile(name = "Profil ${profiles.size + 1}")) {
                    store.save(it)
                    switchTo(it.id)
                }
            }
            .setNegativeButton("Yopish", null)
            .show()
    }

    private fun showActions(target: Profile) {
        AlertDialog.Builder(this)
            .setTitle(target.name)
            .setItems(arrayOf("Tanlash", "Tahrirlash", "O'chirish")) { _, index ->
                when (index) {
                    0 -> switchTo(target.id)
                    1 -> showProfileEditor(this, target) {
                        store.save(it)
                        if (it.id == profile.id) restart()
                    }
                    else -> confirmDelete(target)
                }
            }
            .show()
    }

    private fun confirmDelete(target: Profile) {
        if (store.all().size <= 1) {
            toast("Oxirgi profil o'chirilmaydi. Avval yangisini yarating.")
            return
        }
        AlertDialog.Builder(this)
            .setMessage("\"${target.name}\" va uning ma'lumotlari o'chirilsinmi?")
            .setPositiveButton("O'chirish") { _, _ -> delete(target) }
            .setNegativeButton("Bekor qilish", null)
            .show()
    }

    private fun delete(target: Profile) {
        val active = target.id == profile.id
        if (active) closeSession()
        runtime?.storageController?.clearDataForSessionContext(target.id)
        store.delete(target.id)
        if (active) {
            store.setActive(store.all().first().id)
            // Tozalash tugashiga vaqt beriladi.
            handler.postDelayed({ restart() }, 1200)
        }
    }

    private fun confirmClear() {
        AlertDialog.Builder(this)
            .setMessage("\"${profile.name}\" profilining cookie, cache va storage ma'lumotlari tozalansinmi?")
            .setPositiveButton("Tozalash") { _, _ ->
                closeSession()
                runtime?.storageController?.clearDataForSessionContext(profile.id)
                handler.postDelayed({ openSession(HOME) }, 800)
            }
            .setNegativeButton("Bekor qilish", null)
            .show()
    }

    private fun switchTo(id: String) {
        if (id == profile.id) return
        store.setActive(id)
        restart()
    }

    // Proksi, vaqt mintaqasi va til to'liq almashishi uchun jarayon qayta ishga tushadi.
    private fun restart() {
        closeSession()
        startActivity(
            Intent(this, RestartActivity::class.java)
                .putExtra("pid", Process.myPid())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        )
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        closeSession()
        super.onDestroy()
    }
}
