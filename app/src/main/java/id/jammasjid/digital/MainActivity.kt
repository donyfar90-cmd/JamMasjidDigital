package id.jammasjid.digital

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.WindowManager
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import fi.iki.elonen.NanoHTTPD
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.UUID

class MainActivity : Activity() {
    private lateinit var server: LocalServer
    private lateinit var webView: WebView
    private var fileUploadCallback: ValueCallback<Array<Uri>>? = null

    companion object {
        private const val REQ_PICK_IMAGE = 1001
        private const val REQ_LOCATION = 1002
        const val PREFS_NAME = "smart_masjid_prefs"
        const val KEY_AUTO_START_ASKED = "auto_start_asked"
        const val KEY_AUTO_START_ENABLED = "auto_start_enabled"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Layar tetap menyala dan mode fullscreen
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = 5894 or 1024 or 512

        // Minta izin lokasi GPS (untuk koordinat jadwal salat otomatis)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(
                    arrayOf(
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    ),
                    REQ_LOCATION
                )
            }
        }

        // Jalankan server lokal NanoHTTPD pada port 8081 (bind 0.0.0.0 agar bisa diakses HP di Wi-Fi yang sama)
        server = LocalServer(this) { eventType ->
            runOnUiThread {
                if (::webView.isInitialized) {
                    if (eventType == "reload") {
                        webView.reload()
                    } else {
                        webView.evaluateJavascript("window.syncFromServer && window.syncFromServer(true);", null)
                    }
                }
            }
        }
        server.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false)

        // Konfigurasi WebView
        webView = WebView(this)
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            allowFileAccess = true
            setGeolocationEnabled(true)
            mediaPlaybackRequiresUserGesture = false
        }

        webView.addJavascriptInterface(AndroidBridge(this, server), "AndroidBridge")
        webView.webViewClient = WebViewClient()

        // Tangani pemilihan foto dari galeri & izin GPS dari halaman web
        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                fileUploadCallback?.onReceiveValue(null)
                fileUploadCallback = filePathCallback

                val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "image/*"
                    putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                }

                return try {
                    @Suppress("DEPRECATION")
                    startActivityForResult(
                        Intent.createChooser(intent, "Pilih Foto Latar"),
                        REQ_PICK_IMAGE
                    )
                    true
                } catch (_: Exception) {
                    fileUploadCallback = null
                    false
                }
            }

            override fun onGeolocationPermissionsShowPrompt(
                origin: String?,
                callback: GeolocationPermissions.Callback?
            ) {
                callback?.invoke(origin, true, false)
            }
        }

        setContentView(webView)
        webView.loadUrl("http://127.0.0.1:8081/")

        // Tampilkan pilihan auto-start saat pertama kali aplikasi dibuka
        showAutoStartDialogIfFirstRun()
    }

    private fun showAutoStartDialogIfFirstRun() {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val alreadyAsked = prefs.getBoolean(KEY_AUTO_START_ASKED, false)
        if (alreadyAsked) return

        AlertDialog.Builder(this)
            .setTitle("Auto-Start Saat TV Menyala")
            .setMessage("Apakah aplikasi Smart Masjid ingin otomatis tampil saat TV Android dinyalakan?")
            .setCancelable(false)
            .setPositiveButton("Ya, Auto-Start") { _, _ ->
                prefs.edit()
                    .putBoolean(KEY_AUTO_START_ASKED, true)
                    .putBoolean(KEY_AUTO_START_ENABLED, true)
                    .apply()
            }
            .setNegativeButton("Tidak") { _, _ ->
                prefs.edit()
                    .putBoolean(KEY_AUTO_START_ASKED, true)
                    .putBoolean(KEY_AUTO_START_ENABLED, false)
                    .apply()
            }
            .show()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PICK_IMAGE) {
            val results = mutableListOf<Uri>()
            if (resultCode == RESULT_OK && data != null) {
                val clipData = data.clipData
                if (clipData != null) {
                    for (i in 0 until clipData.itemCount) {
                        clipData.getItemAt(i).uri?.let { results.add(it) }
                    }
                } else {
                    data.data?.let { results.add(it) }
                }
            }
            fileUploadCallback?.onReceiveValue(results.toTypedArray())
            fileUploadCallback = null
        }
    }

    override fun onDestroy() {
        try {
            server.stop()
        } catch (_: Exception) {
        }
        super.onDestroy()
    }
}

class AndroidBridge(private val context: Context, private val server: LocalServer) {
    @JavascriptInterface
    fun getNetworkInfo(): String {
        return server.getNetworkInfoJson().toString()
    }
}

class LocalServer(
    private val activity: Activity,
    private val onStateChanged: (String) -> Unit
) : NanoHTTPD("0.0.0.0", 8081) {

    private val configFile = File(activity.filesDir, "settings_v2.json")
    private val legacyConfigFile = File(activity.filesDir, "settings.json")
    private val photosDir = File(activity.filesDir, "photos").apply { mkdirs() }
    private val prefs = activity.getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE)

    private fun getOrCreatePairingPin(): String {
        var pin = prefs.getString("pairing_pin", null)
        if (pin.isNullOrBlank()) {
            pin = (1000..9999).random().toString()
            prefs.edit().putString("pairing_pin", pin).apply()
        }
        return pin
    }

    private fun setPairingPin(newPin: String) {
        val clean = newPin.trim().filter { it.isDigit() }.take(8)
        if (clean.length >= 4) {
            prefs.edit().putString("pairing_pin", clean).apply()
        }
    }

    private fun getLocalIpAddresses(): List<String> {
        val ips = mutableListOf<String>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces != null && interfaces.hasMoreElements()) {
                val intf = interfaces.nextElement()
                if (!intf.isUp || intf.isLoopback) continue
                val addrs = intf.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (!addr.isLoopbackAddress && addr is Inet4Address) {
                        val ip = addr.hostAddress
                        if (!ip.isNullOrBlank() && !ips.contains(ip)) {
                            ips.add(ip)
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }
        return ips
    }

    fun getNetworkInfoJson(): JSONObject {
        val ips = getLocalIpAddresses()
        val primaryIp = ips.firstOrNull { it.startsWith("192.168.") || it.startsWith("10.") || it.startsWith("172.") }
            ?: ips.firstOrNull()
            ?: "127.0.0.1"
        val pin = getOrCreatePairingPin()
        val urls = JSONArray()
        ips.forEach { ip ->
            urls.put("http://$ip:8081/remote")
        }
        return JSONObject().apply {
            put("ok", true)
            put("port", 8081)
            put("primaryIp", primaryIp)
            put("ips", JSONArray(ips))
            put("remoteUrl", "http://$primaryIp:8081/remote")
            put("adminUrl", "http://$primaryIp:8081/admin")
            put("allRemoteUrls", urls)
            put("pin", pin)
        }
    }

    private fun defaultConfig(): JSONObject {
        return JSONObject().apply {
            put("displayMode", "background")
            put("infoSlideDuration", 12)
            put("mosque", "Masjid Nurul Himmah")
            put("location", "Surabaya, Jawa Timur")
            put("scheduleMode", "auto")
            put("latitude", -7.2575)
            put("longitude", 112.7521)
            put("timezone", 7)
            put("hijriOffset", 0)
            put("fridayMode", "auto")
            put("times", JSONArray(listOf("04:05", "05:23", "11:44", "15:07", "17:57", "19:11")))
            put("iq", JSONArray(listOf("15", "0", "10", "10", "5", "10")))
            put("offsets", JSONArray(listOf("2", "0", "2", "2", "2", "2")))
            put("kasAwal", 12500000)
            put("kasMasuk", 2350000)
            put("kasKeluar", 850000)
            put("kasNote", "Infaq Jumat & Kotak Amal Masjid")
            put("jumatKhatib", "Ustadz H. Ahmad Fauzi, Lc.")
            put("jumatImam", "Ustadz Muhammad Ridwan")
            put("jumatMuadzin", "Bapak Sutrisno")
            put("jumatTema", "Memakmurkan Masjid sebagai Pusat Peradaban Umat")
            put("announcement", "1. Kajian Rutin Ahad Ba'da Subuh bersama Ustadz Ahmad.\n2. Mari jaga kebersihan dan ketertiban lingkungan masjid.")
            put("report", "Program Santunan Anak Yatim & Dhuafa akan dilaksanakan pada hari Ahad pekan depan pukul 09.00 WIB.")
            put("message", "Selamat datang di masjid kami • Harap matikan atau senyapkan nada dering ponsel saat memasuki area salat • Luruskan dan rapatkan shaf.")
            put("youtube", "")
            put("backgroundUrl", "")
            put("slideDuration", 15)
            put("updatedAt", 0L)
        }
    }

    @Synchronized
    private fun readConfig(): JSONObject {
        val base = defaultConfig()
        try {
            if (configFile.exists()) {
                val saved = JSONObject(configFile.readText())
                val keys = saved.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    base.put(k, saved.get(k))
                }
            } else if (legacyConfigFile.exists()) {
                val legacy = JSONObject(legacyConfigFile.readText())
                if (legacy.has("mosque")) base.put("mosque", legacy.optString("mosque"))
                if (legacy.has("location")) base.put("location", legacy.optString("location"))
                if (legacy.has("text")) base.put("message", legacy.optString("text"))
            }
        } catch (_: Exception) {
        }
        base.put("serverPhotos", listPhotosJson())
        base.put("pairingPin", getOrCreatePairingPin())
        return base
    }

    @Synchronized
    private fun writeConfig(incoming: JSONObject): JSONObject {
        val current = readConfig()
        val keys = incoming.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            if (k != "serverPhotos") {
                current.put(k, incoming.get(k))
            }
        }
        if (incoming.has("newPairingPin")) {
            setPairingPin(incoming.optString("newPairingPin"))
            current.remove("newPairingPin")
        }
        current.put("updatedAt", System.currentTimeMillis())
        configFile.writeText(current.toString(2))
        current.put("serverPhotos", listPhotosJson())
        current.put("pairingPin", getOrCreatePairingPin())
        return current
    }

    private fun listPhotosJson(): JSONArray {
        val arr = JSONArray()
        val files = photosDir.listFiles()?.filter { it.isFile }?.sortedBy { it.name } ?: emptyList()
        for (f in files) {
            arr.put(JSONObject().apply {
                put("id", f.name)
                put("url", "/photos/${f.name}?t=${f.lastModified()}")
                put("size", f.length())
            })
        }
        return arr
    }

    private fun isAuthorized(session: IHTTPSession): Boolean {
        val remoteIp = session.remoteIpAddress ?: ""
        if (remoteIp == "127.0.0.1" || remoteIp == "::1" || remoteIp == "0:0:0:0:0:0:0:1" || remoteIp == "localhost") {
            return true
        }
        val expectedPin = getOrCreatePairingPin()
        val headerPin = session.headers["x-pairing-pin"] ?: ""
        val queryPin = session.parms["pin"] ?: ""
        return headerPin == expectedPin || queryPin == expectedPin
    }

    private fun jsonResponse(status: Response.IStatus, content: String): Response {
        return newFixedLengthResponse(status, "application/json; charset=utf-8", content).apply {
            addHeader("Access-Control-Allow-Origin", "*")
            addHeader("Access-Control-Allow-Methods", "GET, POST, DELETE, OPTIONS")
            addHeader("Access-Control-Allow-Headers", "Content-Type, X-Pairing-Pin")
            addHeader("Cache-Control", "no-store, no-cache, must-revalidate")
        }
    }

    private fun parseJsonBody(session: IHTTPSession): JSONObject {
        val files = HashMap<String, String>()
        session.parseBody(files)
        val raw = files["postData"] ?: "{}"
        return if (raw.isBlank()) JSONObject() else JSONObject(raw)
    }

    override fun serve(session: IHTTPSession): Response {
        val uri = session.uri ?: "/"
        val method = session.method

        if (method == Method.OPTIONS) {
            return jsonResponse(Response.Status.OK, """{"ok":true}""")
        }

        // Endpoint info pairing & discovery (tanpa PIN agar HP bisa menemukan TV/perangkat)
        if (uri == "/api/info" || uri == "/api/ping") {
            val info = getNetworkInfoJson()
            info.remove("pin") // Jangan bocorkan PIN sebelum pairing
            info.put("app", "Smart Masjid V2")
            info.put("mosque", readConfig().optString("mosque", "Smart Masjid"))
            return jsonResponse(Response.Status.OK, info.toString())
        }

        // Endpoint verifikasi pairing PIN
        if (uri == "/api/pair" && method == Method.POST) {
            return try {
                val body = parseJsonBody(session)
                val pin = body.optString("pin", "").trim()
                if (pin == getOrCreatePairingPin()) {
                    val res = getNetworkInfoJson()
                    res.put("paired", true)
                    res.put("mosque", readConfig().optString("mosque", "Smart Masjid"))
                    jsonResponse(Response.Status.OK, res.toString())
                } else {
                    jsonResponse(Response.Status.UNAUTHORIZED, """{"ok":false,"error":"PIN Pairing salah"}""")
                }
            } catch (e: Exception) {
                jsonResponse(Response.Status.BAD_REQUEST, """{"ok":false,"error":"${e.message}"}""")
            }
        }

        // Endpoint baca/simpan pengaturan lengkap
        if (uri == "/api/config" || uri == "/api/settings") {
            if (!isAuthorized(session)) {
                return jsonResponse(Response.Status.UNAUTHORIZED, """{"ok":false,"error":"PIN Pairing diperlukan"}""")
            }
            if (method == Method.GET) {
                return jsonResponse(Response.Status.OK, readConfig().toString())
            }
            if (method == Method.POST) {
                return try {
                    val incoming = parseJsonBody(session)
                    val updated = writeConfig(incoming)
                    onStateChanged("config")
                    jsonResponse(Response.Status.OK, JSONObject().apply {
                        put("ok", true)
                        put("config", updated)
                    }.toString())
                } catch (e: Exception) {
                    jsonResponse(Response.Status.BAD_REQUEST, """{"ok":false,"error":"${e.message}"}""")
                }
            }
        }

        // Endpoint daftar foto
        if (uri == "/api/photos" && method == Method.GET) {
            if (!isAuthorized(session)) {
                return jsonResponse(Response.Status.UNAUTHORIZED, """{"ok":false,"error":"PIN Pairing diperlukan"}""")
            }
            return jsonResponse(Response.Status.OK, JSONObject().apply {
                put("ok", true)
                put("photos", listPhotosJson())
            }.toString())
        }

        // Endpoint upload foto (JSON base64 dataUrl agar stabil di semua HP & Android TV)
        if (uri == "/api/photos/upload" && method == Method.POST) {
            if (!isAuthorized(session)) {
                return jsonResponse(Response.Status.UNAUTHORIZED, """{"ok":false,"error":"PIN Pairing diperlukan"}""")
            }
            return try {
                val body = parseJsonBody(session)
                val dataUrl = body.optString("dataUrl", "")
                if (dataUrl.isBlank()) {
                    return jsonResponse(Response.Status.BAD_REQUEST, """{"ok":false,"error":"Data gambar kosong"}""")
                }
                val base64Part = if (dataUrl.contains(",")) dataUrl.substringAfter(",") else dataUrl
                val bytes = Base64.decode(base64Part, Base64.DEFAULT)
                val ext = when {
                    dataUrl.startsWith("data:image/png") -> "png"
                    dataUrl.startsWith("data:image/webp") -> "webp"
                    else -> "jpg"
                }
                val fileName = "bg_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}.$ext"
                val outFile = File(photosDir, fileName)
                outFile.writeBytes(bytes)

                // Perbarui timestamp config agar layar TV langsung memuat slideshow baru
                writeConfig(JSONObject())
                onStateChanged("photos")

                jsonResponse(Response.Status.OK, JSONObject().apply {
                    put("ok", true)
                    put("id", fileName)
                    put("url", "/photos/$fileName")
                    put("photos", listPhotosJson())
                }.toString())
            } catch (e: Exception) {
                jsonResponse(Response.Status.INTERNAL_ERROR, """{"ok":false,"error":"Gagal simpan foto: ${e.message}"}""")
            }
        }

        // Endpoint hapus satu atau semua foto
        if (uri == "/api/photos/delete" && method == Method.POST) {
            if (!isAuthorized(session)) {
                return jsonResponse(Response.Status.UNAUTHORIZED, """{"ok":false,"error":"PIN Pairing diperlukan"}""")
            }
            return try {
                val body = parseJsonBody(session)
                val id = body.optString("id", "")
                if (id == "ALL" || id.isBlank()) {
                    photosDir.listFiles()?.forEach { it.delete() }
                } else {
                    val safeName = File(id).name
                    File(photosDir, safeName).delete()
                }
                writeConfig(JSONObject())
                onStateChanged("photos")
                jsonResponse(Response.Status.OK, JSONObject().apply {
                    put("ok", true)
                    put("photos", listPhotosJson())
                }.toString())
            } catch (e: Exception) {
                jsonResponse(Response.Status.BAD_REQUEST, """{"ok":false,"error":"${e.message}"}""")
            }
        }

        // Endpoint aksi cepat (reload layar TV, tes iqomah, dll)
        if (uri == "/api/action" && method == Method.POST) {
            if (!isAuthorized(session)) {
                return jsonResponse(Response.Status.UNAUTHORIZED, """{"ok":false,"error":"PIN Pairing diperlukan"}""")
            }
            val body = parseJsonBody(session)
            val action = body.optString("action", "reload")
            onStateChanged(action)
            return jsonResponse(Response.Status.OK, """{"ok":true,"action":"$action"}""")
        }

        // Sajikan file gambar yang diupload dari HP/TV
        if (uri.startsWith("/photos/")) {
            val fileName = File(uri.removePrefix("/photos/")).name
            val targetFile = File(photosDir, fileName)
            if (targetFile.exists() && targetFile.isFile) {
                return newChunkedResponse(Response.Status.OK, mime(fileName), targetFile.inputStream()).apply {
                    addHeader("Access-Control-Allow-Origin", "*")
                    addHeader("Cache-Control", "public, max-age=3600")
                }
            }
            return newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "Foto tidak ditemukan")
        }

        // Halaman Remote / Pairing untuk HP
        if (uri == "/remote" || uri == "/remote/" || uri == "/pair" || uri == "/setting") {
            return try {
                val stream = activity.assets.open("remote.html")
                newChunkedResponse(Response.Status.OK, "text/html; charset=utf-8", stream).apply {
                    addHeader("Access-Control-Allow-Origin", "*")
                    addHeader("Cache-Control", "no-store")
                }
            } catch (_: Exception) {
                newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "remote.html tidak ditemukan")
            }
        }

        // Halaman Utama & Admin Lokal di TV/Perangkat
        val assetPath = when (uri) {
            "/", "/admin", "/admin/" -> "index.html"
            else -> uri.trimStart('/')
        }

        return try {
            val stream = activity.assets.open(assetPath)
            newChunkedResponse(Response.Status.OK, mime(assetPath), stream).apply {
                addHeader("Access-Control-Allow-Origin", "*")
                addHeader("Cache-Control", "no-store")
            }
        } catch (_: Exception) {
            newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "File tidak ditemukan: $assetPath")
        }
    }

    private fun mime(p: String) = when {
        p.endsWith(".html") -> "text/html; charset=utf-8"
        p.endsWith(".css") -> "text/css; charset=utf-8"
        p.endsWith(".js") -> "application/javascript; charset=utf-8"
        p.endsWith(".json") -> "application/json; charset=utf-8"
        p.endsWith(".png") -> "image/png"
        p.endsWith(".jpg") || p.endsWith(".jpeg") -> "image/jpeg"
        p.endsWith(".webp") -> "image/webp"
        p.endsWith(".svg") -> "image/svg+xml"
        else -> "application/octet-stream"
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action == Intent.ACTION_BOOT_COMPLETED ||
            action == "android.intent.action.QUICKBOOT_POWERON" ||
            action == "com.htc.intent.action.QUICKBOOT_POWERON"
        ) {
            val prefs = context.getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE)
            val autoStartEnabled = prefs.getBoolean(MainActivity.KEY_AUTO_START_ENABLED, true)
            if (!autoStartEnabled) return

            val launchIntent = Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(launchIntent)
        }
    }
}
