package com.example.mytvbox

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.widget.*
import androidx.documentfile.provider.DocumentFile
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val client = OkHttpClient()
    private val exec = Executors.newSingleThreadExecutor()
    private var embyHost = ""
    private var embyToken = ""
    private val videoList = ArrayList<Pair<String, String>>()
    private lateinit var adapter: ArrayAdapter<String>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 80, 40, 20)
        }
        val btnEmby = Button(this).apply { text = "Emby Server" }
        val btnLocal = Button(this).apply { text = "Local Video" }
        val btnIptv = Button(this).apply { text = "IPTV (M3U8)" }
        val list = ListView(this)
        adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, ArrayList<String>())
        list.adapter = adapter
        list.setOnItemClickListener { _, _, pos, _ ->
            val url = videoList.getOrNull(pos)?.second ?: return@setOnItemClickListener
            startActivity(Intent(this, PlayerActivity::class.java).putExtra("url", url))
        }
        root.addView(btnEmby)
        root.addView(btnLocal)
        root.addView(btnIptv)
        root.addView(list)
        setContentView(root)

        btnEmby.setOnClickListener { showEmbyLogin() }
        btnLocal.setOnClickListener { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), 100) }
        btnIptv.setOnClickListener { showIptvInput() }
    }private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

private fun showEmbyLogin() {
    val ll = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(30, 20, 30, 20) }
    val etHost = EditText(this).apply { hint = "Server (http://ip:8096)"; setText(embyHost) }
    val etUser = EditText(this).apply { hint = "Username" }
    val etPwd = EditText(this).apply { hint = "Password"; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
    ll.addView(etHost)
    ll.addView(etUser)
    ll.addView(etPwd)
    AlertDialog.Builder(this).setTitle("Emby Login").setView(ll)
        .setPositiveButton("OK") { _, _ ->
            embyHost = etHost.text.toString().trim().trimEnd('/')
            loginEmby(embyHost, etUser.text.toString(), etPwd.text.toString())
        }
        .setNegativeButton("Cancel", null).show()
}

private fun loginEmby(host: String, user: String, pwd: String) {
    exec.execute {
        try {
            val auth = "MediaBrowser Client=\"MyTvBox\", Device=\"Android\", DeviceId=\"mytvbox\", Version=\"1.0\""
            val body = JSONObject().put("Username", user).put("Pw", pwd).toString().toRequestBody("application/json".toMediaType())
            val req = Request.Builder().url("$host/Users/AuthenticateByName").addHeader("X-Emby-Authorization", auth).post(body).build()
            val json = JSONObject(client.newCall(req).execute().body!!.string())
            embyToken = json.getString("AccessToken")
            runOnUiThread { toast("Login Success"); loadEmbyItems() }
        } catch (e: Exception) {
            runOnUiThread { toast("Login Failed: ${e.message}") }
        }
    }
}private fun loadEmbyItems() {
    exec.execute {
        try {
            val url = "$embyHost/Items?Recursive=true&IncludeItemTypes=Movie,Episode&api_key=$embyToken"
            val resp = client.newCall(Request.Builder().url(url).build()).execute()
            val items = JSONObject(resp.body!!.string()).getJSONArray("Items")
            val names = ArrayList<String>()
            val urls = ArrayList<Pair<String, String>>()
            for (i in 0 until items.length()) {
                val it = items.getJSONObject(i)
                val name = it.getString("Name")
                val id = it.getString("Id")
                names.add(name)
                urls.add(name to "$embyHost/Videos/$id/stream?static=true&api_key=$embyToken")
            }
            runOnUiThread { showList(names, urls) }
        } catch (e: Exception) {
            runOnUiThread { toast("Load Failed: ${e.message}") }
        }
    }
}

override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
    super.onActivityResult(requestCode, resultCode, data)
    if (requestCode == 100 && resultCode == RESULT_OK && data?.data != null) {
        val treeUri = data.data!!
        contentResolver.takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        exec.execute {
            val root = DocumentFile.fromTreeUri(this, treeUri) ?: return@execute
            val names = ArrayList<String>()
            val urls = ArrayList<Pair<String, String>>()
            fun walk(f: DocumentFile) {
                if (f.isDirectory) f.listFiles().forEach { walk(it) }
                else if (f.name?.matches(Regex(".*\\.(mp4|mkv|avi|mov|ts|m3u8|webm|flv)$", RegexOption.IGNORE_CASE)) == true) {
                    names.add(f.name!!)
                    urls.add(f.name!! to f.uri.toString())
                }
            }
            walk(root)
            runOnUiThread { showList(names, urls) }
        }
    }
}    private fun showIptvInput() {
        val et = EditText(this).apply { hint = "M3U URL (http/https)" }
        AlertDialog.Builder(this).setTitle("IPTV Source").setView(et)
            .setPositiveButton("Load") { _, _ -> loadM3u(et.text.toString().trim()) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun loadM3u(url: String) {
        exec.execute {
            try {
                val text = client.newCall(Request.Builder().url(url).build()).execute().body!!.string()
                val names = ArrayList<String>()
                val urls = ArrayList<Pair<String, String>>()
                var pending: String? = null
                for (line in text.lines()) {
                    val l = line.trim()
                    if (l.startsWith("#EXTINF")) pending = l.substringAfterLast(",").trim()
                    else if (l.isNotEmpty() && !l.startsWith("#") && pending != null) {
                        names.add(pending)
                        urls.add(pending to l)
                        pending = null
                    }
                }
                runOnUiThread { showList(names, urls) }
            } catch (e: Exception) {
                runOnUiThread { toast("Load Failed: ${e.message}") }
            }
        }
    }

    private fun showList(names: List<String>, urls: List<Pair<String, String>>) {
        videoList.clear()
        videoList.addAll(urls)
        adapter.clear()
        adapter.addAll(names)
        adapter.notifyDataSetChanged()
        if (names.isEmpty()) toast("No items found")
    }
}
