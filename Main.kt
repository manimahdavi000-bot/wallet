package com.wallet.app

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Telephony
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import org.json.JSONArray
import org.json.JSONObject

object Store {
    private fun prefs(c: Context) = c.getSharedPreferences("wallet", Context.MODE_PRIVATE)

    private fun arr(c: Context, name: String): JSONArray {
        return try { JSONArray(prefs(c).getString(name, "[]")) } catch (e: Exception) { JSONArray() }
    }

    @Synchronized
    fun add(c: Context, rial: String, mmdd: String, hhmm: String): String? {
        val key = "$rial-$mmdd-$hhmm"
        val seen = arr(c, "seen")
        for (i in 0 until seen.length()) {
            if (seen.getString(i) == key) return null
        }
        seen.put(key)
        val trimmed = JSONArray()
        val from = if (seen.length() > 300) seen.length() - 300 else 0
        for (i in from until seen.length()) trimmed.put(seen.getString(i))
        val items = arr(c, "items")
        items.put(JSONObject().put("k", key).put("rial", rial).put("mmdd", mmdd).put("hhmm", hhmm))
        prefs(c).edit().putString("seen", trimmed.toString()).putString("items", items.toString()).apply()
        return key
    }

    @Synchronized
    fun setNote(c: Context, key: String, note: String) {
        val notes = arr(c, "notes")
        val out = JSONArray()
        for (i in 0 until notes.length()) {
            val o = notes.getJSONObject(i)
            if (o.getString("k") != key) out.put(o)
        }
        out.put(JSONObject().put("k", key).put("note", note))
        prefs(c).edit().putString("notes", out.toString()).apply()
    }

    @Synchronized
    fun queue(c: Context): String {
        return JSONObject().put("items", arr(c, "items")).put("notes", arr(c, "notes")).toString()
    }

    @Synchronized
    fun ack(c: Context, keys: List<String>) {
        val items = arr(c, "items")
        val outI = JSONArray()
        for (i in 0 until items.length()) {
            val o = items.getJSONObject(i)
            if (!keys.contains(o.getString("k"))) outI.put(o)
        }
        val notes = arr(c, "notes")
        val outN = JSONArray()
        for (i in 0 until notes.length()) {
            val o = notes.getJSONObject(i)
            if (!keys.contains(o.getString("k") + "#n")) outN.put(o)
        }
        prefs(c).edit().putString("items", outI.toString()).putString("notes", outN.toString()).apply()
    }
}

private fun norm(s: String): String {
    val sb = StringBuilder()
    for (ch in s) {
        if (ch in '۰'..'۹') sb.append('0' + (ch - '۰'))
        else if (ch in '٠'..'٩') sb.append('0' + (ch - '٠'))
        else sb.append(ch)
    }
    return sb.toString()
}

fun handleSms(c: Context, from: String, rawBody: String) {
    if (!from.contains("98700717")) return
    val body = norm(rawBody)
    val m = Regex(":([0-9,]+)-").find(body) ?: return
    val d = Regex("(\\d{4})-(\\d{2}):(\\d{2})").find(body) ?: return
    val rial = m.groupValues[1].replace(",", "")
    if (rial.length < 3) return
    val key = Store.add(c, rial, d.groupValues[1], d.groupValues[2] + d.groupValues[3]) ?: return
    notifyTx(c, key, rial, d.groupValues[2], d.groupValues[3])
}

fun notifyTx(c: Context, key: String, rial: String, hh: String, mm: String) {
    val nm = c.getSystemService(NotificationManager::class.java)
    nm.createNotificationChannel(NotificationChannel("tx", "خریدها", NotificationManager.IMPORTANCE_HIGH))
    val raw = rial.toDouble() / 10000.0
    var a = Math.round(raw / 5.0) * 5
    if (a <= 0L) a = Math.max(1L, Math.round(raw))
    val ri = RemoteInput.Builder("note").setLabel("برای چی بود؟").build()
    val intent = Intent(c, ReplyReceiver::class.java).putExtra("key", key)
    var flags = PendingIntent.FLAG_UPDATE_CURRENT
    if (Build.VERSION.SDK_INT >= 31) flags = flags or PendingIntent.FLAG_MUTABLE
    val pi = PendingIntent.getBroadcast(c, key.hashCode(), intent, flags)
    val act = Notification.Action.Builder(Icon.createWithResource(c, android.R.drawable.ic_menu_edit), "بنویس", pi)
        .addRemoteInput(ri).build()
    val open = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
    val n = Notification.Builder(c, "tx")
        .setSmallIcon(android.R.drawable.ic_dialog_info)
        .setContentTitle("کسر $a (ساعت $hh:$mm) — برای چی بود؟")
        .setContentText("اینجا بنویس، مثلاً: پیتزا ۳ نفر")
        .setContentIntent(open)
        .setAutoCancel(true)
        .addAction(act)
        .build()
    nm.notify(key.hashCode(), n)
}

class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val msgs = Telephony.Sms.Intents.getMessagesFromIntent(i) ?: return
        if (msgs.isEmpty()) return
        val from = msgs[0].originatingAddress ?: ""
        val sb = StringBuilder()
        for (m in msgs) sb.append(m.messageBody ?: "")
        handleSms(c, from, sb.toString())
    }
}

class ReplyReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val key = i.getStringExtra("key") ?: return
        val res = RemoteInput.getResultsFromIntent(i)
        val note = res?.getCharSequence("note")?.toString()?.trim() ?: ""
        if (note.isNotEmpty()) Store.setNote(c, key, note)
        val nm = c.getSystemService(NotificationManager::class.java)
        val done = Notification.Builder(c, "tx")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(if (note.isNotEmpty()) "ثبت شد" else "توضیحی نوشته نشد")
            .setContentText(note)
            .setTimeoutAfter(5000)
            .build()
        nm.notify(key.hashCode(), done)
    }
}

fun initLast(c: Context) {
    val p = c.getSharedPreferences("wallet", Context.MODE_PRIVATE)
    if (!p.contains("last")) p.edit().putLong("last", System.currentTimeMillis()).apply()
}

fun scanInbox(c: Context) {
    if (c.checkSelfPermission(Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED) return
    val p = c.getSharedPreferences("wallet", Context.MODE_PRIVATE)
    val last = p.getLong("last", System.currentTimeMillis())
    var mx = last
    try {
        val cur = c.contentResolver.query(
            Uri.parse("content://sms/inbox"),
            arrayOf("address", "body", "date"),
            "date > ?",
            arrayOf(last.toString()),
            "date ASC"
        )
        cur?.use {
            while (it.moveToNext()) {
                val addr = it.getString(0) ?: ""
                val body = it.getString(1) ?: ""
                val dt = it.getLong(2)
                if (dt > mx) mx = dt
                handleSms(c, addr, body)
            }
        }
    } catch (e: Exception) {
    }
    if (mx > last) p.edit().putLong("last", mx).apply()
}

class Bridge(private val c: Context) {
    @JavascriptInterface
    fun takeQueue(): String = Store.queue(c)

    @JavascriptInterface
    fun ack(keys: String) {
        Store.ack(c, keys.split(","))
    }

    @JavascriptInterface
    fun copy(t: String) {
        val cm = c.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("wallet", t))
    }
}

class MainActivity : Activity() {
    private var web: WebView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val w = WebView(this)
        web = w
        setContentView(w)
        w.settings.javaScriptEnabled = true
        w.settings.domStorageEnabled = true
        w.webChromeClient = WebChromeClient()
        w.addJavascriptInterface(Bridge(this), "Android")
        w.loadUrl("file:///android_asset/index.html")
        initLast(this)
        val perms = ArrayList<String>()
        perms.add(Manifest.permission.RECEIVE_SMS)
        perms.add(Manifest.permission.READ_SMS)
        if (Build.VERSION.SDK_INT >= 33) perms.add(Manifest.permission.POST_NOTIFICATIONS)
        val need = perms.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (need.isNotEmpty()) requestPermissions(need.toTypedArray(), 1)
    }

    override fun onResume() {
        super.onResume()
        scanInbox(this)
        web?.evaluateJavascript("if(window.nativeSync)nativeSync()", null)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        scanInbox(this)
        web?.evaluateJavascript("if(window.nativeSync)nativeSync()", null)
    }
}
