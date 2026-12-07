package id.jammasjid.digital

import android.content.Context
import android.os.Environment
import fi.iki.elonen.NanoHTTPD
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream

class MasjidRemoteServer(
    private val context: Context? = null,
    port: Int = 8081,
    private val pairingPin: String = "5660",
    private val onRemoteCommand: (action: String, payload: String) -> String = { action, payload ->
        "{\"ok\":true,\"action\":\"$action\",\"payload\":\"$payload\"}"
    }
) : NanoHTTPD(port) {

    private val uploadDir: File by lazy {
        val base = context?.getExternalFilesDir(Environment.DIRECTORY_PICTURES)
            ?: File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "JamMasjidBackground")
        val dir = File(base, "background_tv")
        if (!dir.exists()) dir.mkdirs()
        dir
    }

    override fun serve(session: IHTTPSession): Response {
        val uri = session.uri ?: "/"
        val method = session.method
        val params = session.parms ?: emptyMap()

        if (method == Method.OPTIONS) {
            return corsResponse(newFixedLengthResponse(Response.Status.OK, MIME_PLAINTEXT, ""))
        }

        return when {
            uri == "/" || uri == "/remot" || uri == "/remote" || uri == "/remot/" || uri == "/remote/" -> {
                corsResponse(newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", buildRemoteWebHtml()))
            }

            uri == "/api/status" -> {
                val json = JSONObject().apply {
                    put("ok", true)
                    put("app", "Jam Masjid Digital")
                    put("package", "id.jammasjid.digital")
                    put("endpoint", "/remot")
                    put("uploadEndpoint", "/api/upload-photo")
                }
                corsResponse(newFixedLengthResponse(Response.Status.OK, "application/json; charset=utf-8", json.toString()))
            }

            uri == "/api/pair" || uri == "/pair" -> {
                val pin = (params["pin"] ?: "").trim()
                if (pin == pairingPin || pairingPin.isEmpty()) {
                    val json = JSONObject().apply {
                        put("ok", true)
                        put("paired", true)
                        put("message", "Terhubung & Paired ke TV Jam Masjid Digital")
                    }
                    corsResponse(newFixedLengthResponse(Response.Status.OK, "application/json; charset=utf-8", json.toString()))
                } else {
                    val json = JSONObject().apply {
                        put("ok", false)
                        put("paired", false)
                        put("message", "PIN pairing salah")
                    }
                    corsResponse(newFixedLengthResponse(Response.Status.UNAUTHORIZED, "application/json; charset=utf-8", json.toString()))
                }
            }

            uri.startsWith("/api/command") || uri == "/command" -> {
                val pin = (params["pin"] ?: "").trim()
                if (pairingPin.isNotEmpty() && pin != pairingPin) {
                    return corsResponse(
                        newFixedLengthResponse(
                            Response.Status.UNAUTHORIZED,
                            "application/json; charset=utf-8",
                            "{\"ok\":false,\"message\":\"PIN tidak valid\"}"
                        )
                    )
                }
                val action = params["action"] ?: "ping"
                val value = params["value"] ?: ""
                val resultJson = onRemoteCommand(action, value)
                corsResponse(newFixedLengthResponse(Response.Status.OK, "application/json; charset=utf-8", resultJson))
            }

            uri == "/api/photos" -> {
                val arr = JSONArray()
                uploadDir.listFiles()?.sortedByDescending { it.lastModified() }?.forEach { file ->
                    if (file.isFile) {
                        arr.put(JSONObject().apply {
                            put("name", file.name)
                            put("size", file.length())
                            put("path", file.absolutePath)
                        })
                    }
                }
                val json = JSONObject().apply {
                    put("ok", true)
                    put("count", arr.length())
                    put("photos", arr)
                }
                corsResponse(newFixedLengthResponse(Response.Status.OK, "application/json; charset=utf-8", json.toString()))
            }

            uri == "/api/upload-photo" && (method == Method.POST || method == Method.PUT) -> {
                val pin = (params["pin"] ?: session.headers["x-pairing-pin"] ?: "").trim()
                if (pairingPin.isNotEmpty() && pin != pairingPin) {
                    return corsResponse(
                        newFixedLengthResponse(
                            Response.Status.UNAUTHORIZED,
                            "application/json; charset=utf-8",
                            "{\"ok\":false,\"message\":\"PIN tidak valid untuk upload foto\"}"
                        )
                    )
                }

                val rawName = params["filename"] ?: session.headers["x-filename"] ?: "bg_${System.currentTimeMillis()}.jpg"
                val safeName = rawName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
                val outFile = File(uploadDir, safeName)

                val bytes = readRequestBodyBytes(session)
                if (bytes.isEmpty()) {
                    return corsResponse(
                        newFixedLengthResponse(
                            Response.Status.BAD_REQUEST,
                            "application/json; charset=utf-8",
                            "{\"ok\":false,\"message\":\"Data file kosong\"}"
                        )
                    )
                }

                FileOutputStream(outFile).use { fos ->
                    fos.write(bytes)
                    fos.flush()
                }

                val json = JSONObject().apply {
                    put("ok", true)
                    put("message", "Foto background tersimpan ke TV")
                    put("filename", outFile.name)
                    put("bytes", bytes.size)
                    put("path", outFile.absolutePath)
                }
                corsResponse(newFixedLengthResponse(Response.Status.OK, "application/json; charset=utf-8", json.toString()))
            }

            else -> {
                val json = JSONObject().apply {
                    put("ok", false)
                    put("message", "Endpoint tidak ditemukan: $uri. Gunakan /remot, /api/pair, /api/command, atau /api/upload-photo")
                }
                corsResponse(newFixedLengthResponse(Response.Status.NOT_FOUND, "application/json; charset=utf-8", json.toString()))
            }
        }
    }

    private fun readRequestBodyBytes(session: IHTTPSession): ByteArray {
        val contentLength = session.headers["content-length"]?.toIntOrNull() ?: 0
        val input = session.inputStream ?: return ByteArray(0)
        val buffer = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var totalRead = 0
        while (true) {
            if (contentLength > 0 && totalRead >= contentLength) break
            val toRead = if (contentLength > 0) minOf(buf.size, contentLength - totalRead) else buf.size
            val n = input.read(buf, 0, toRead)
            if (n <= 0) break
            buffer.write(buf, 0, n)
            totalRead += n
        }
        return buffer.toByteArray()
    }

    private fun corsResponse(response: Response): Response {
        response.addHeader("Access-Control-Allow-Origin", "*")
        response.addHeader("Access-Control-Allow-Methods", "GET, POST, PUT, OPTIONS")
        response.addHeader("Access-Control-Allow-Headers", "Content-Type, X-Pairing-Pin, X-Filename")
        return response
    }

    private fun buildRemoteWebHtml(): String = """
        <!doctype html>
        <html lang="id">
        <head>
          <meta charset="utf-8" />
          <meta name="viewport" content="width=device-width, initial-scale=1" />
          <title>Remote Pairing Smart Masjid</title>
          <style>
            body { font-family: sans-serif; background: #0b192c; color: #f8fafc; padding: 16px; }
            .card { background: #13294b; border-radius: 12px; padding: 16px; margin-bottom: 14px; }
            input, button, select { width: 100%; padding: 10px; margin-top: 8px; border-radius: 8px; border: none; font-size: 14px; box-sizing: border-box; }
            button { background: #facc15; color: #0f172a; font-weight: bold; cursor: pointer; }
            .btn-sec { background: #2563eb; color: #ffffff; }
            .grid2 { display: grid; grid-template-columns: 1fr 1fr; gap: 8px; }
          </style>
        </head>
        <body>
          <div class="card">
            <h2>Remote Pairing Smart Masjid</h2>
            <p>Endpoint aktif: <b>/remot</b> &bull; <b>/api/pair</b> &bull; <b>/api/command</b> &bull; <b>/api/upload-photo</b></p>
            <label>PIN Pairing</label>
            <input id="pin" value="5660" />
            <button onclick="pairNow()">Hubungkan &amp; Pairing</button>
          </div>
          <div class="card">
            <h3>Menu Kontrol TV</h3>
            <div class="grid2">
              <button class="btn-sec" onclick="sendCmd('mode','jam')">Mode Jam</button>
              <button class="btn-sec" onclick="sendCmd('mode','iqomah')">Mode Iqomah</button>
              <button class="btn-sec" onclick="sendCmd('mode','slideshow')">Slideshow Foto</button>
              <button class="btn-sec" onclick="sendCmd('refresh','all')">Refresh Jadwal</button>
            </div>
            <input id="runningText" placeholder="Teks berjalan masjid..." />
            <button onclick="sendCmd('running_text', document.getElementById('runningText').value)">Kirim Teks Berjalan</button>
          </div>
          <div class="card">
            <h3>Upload Foto Background TV</h3>
            <input type="file" id="photoFile" accept="image/*" />
            <button onclick="uploadPhoto()">Upload Foto ke TV Masjid</button>
            <pre id="out">Siap...</pre>
          </div>
          <script>
            function getPin() { return encodeURIComponent(document.getElementById('pin').value.trim()); }
            async function pairNow() {
              const res = await fetch('/api/pair?pin=' + getPin());
              document.getElementById('out').textContent = await res.text();
            }
            async function sendCmd(action, value) {
              const url = '/api/command?pin=' + getPin() + '&action=' + encodeURIComponent(action) + '&value=' + encodeURIComponent(value);
              const res = await fetch(url);
              document.getElementById('out').textContent = await res.text();
            }
            async function uploadPhoto() {
              const f = document.getElementById('photoFile').files[0];
              if (!f) { document.getElementById('out').textContent = 'Pilih file foto terlebih dahulu.'; return; }
              const res = await fetch('/api/upload-photo?pin=' + getPin() + '&filename=' + encodeURIComponent(f.name), {
                method: 'POST',
                headers: { 'Content-Type': f.type || 'image/jpeg', 'X-Filename': f.name },
                body: f
              });
              document.getElementById('out').textContent = await res.text();
            }
          </script>
        </body>
        </html>
    """.trimIndent()
}
