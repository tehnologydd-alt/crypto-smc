package com.cryptoassistant.scalper

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.graphics.Color
import android.view.WindowManager
import android.widget.*
import okhttp3.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private val engine = Engine()
    private val handler = Handler(Looper.getMainLooper())
    private val client = OkHttpClient.Builder().connectTimeout(10,TimeUnit.SECONDS)
        .readTimeout(15,TimeUnit.SECONDS).pingInterval(30,TimeUnit.SECONDS).build()
    private var generation = 0
    private var running = false
    private var quoteSocket: WebSocket? = null
    private var marketSocket: WebSocket? = null
    private var latest: Quote? = null
    private var marketAt = 0L
    private var status = "Отключено"
    private lateinit var panel: LinearLayout
    private lateinit var dashboard: TextView
    private lateinit var toggle: Button
    private val ticker = object : Runnable {
        override fun run() {
            if (!running) return
            val now = System.currentTimeMillis()
            if (latest != null && now-latest!!.time > 10_000 || marketAt > 0 && now-marketAt > 15_000) retry(generation,"Нет свежих данных")
            render()
            handler.postDelayed(this,250)
        }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor = Color.rgb(13,20,33)
        window.navigationBarColor = Color.rgb(13,20,33)
        panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32,48,32,32)
            setBackgroundColor(Color.rgb(13,20,33))
        }
        val scroll = ScrollView(this).apply { addView(panel) }
        setContentView(scroll)
        label("CRYPTO ASSISTANT",26)
        label("MA SCALPER  /  VIRTUAL",14)
        label("BTCUSDT · Binance USDⓈ-M",16)
        toggle = Button(this).apply {
            text = "Включить виртуальные входы"
            setOnClickListener {
                engine.enabled = !engine.enabled
                text = if (engine.enabled) "Отключить новые входы" else "Включить виртуальные входы"
                render()
            }
        }
        panel.addView(toggle)
        dashboard = label("",18)
        label("EMA 9 / 21 / 50 · M1 + M5\nЦель +0,35% · SL −0,25%\nБезубыток +0,10% · отступ 0,10%\nМаржа 10 USDT · ×5 · комиссия 0,05%/сторона\nПроценты от номинала. Сессия только на открытом экране.",14)
        render()
    }
    private fun label(value: String, size: Int): TextView = TextView(this).apply {
        text = value; textSize = size.toFloat(); setTextColor(Color.rgb(225,235,250)); setPadding(0,12,0,12)
        panel.addView(this)
    }
    private fun fmt(v: Double) = String.format(Locale.US,"%.4f",v)
    private fun render() {
        val q = latest
        val p = engine.position
        val fresh = q != null && System.currentTimeMillis()-q.time in 0..3000
        val ready = fresh && engine.m1.averages()!=null && engine.m5.averages()!=null && System.currentTimeMillis()-marketAt in 0..5000
        val pnl = if (p!=null && q!=null && fresh) fmt(p.net(q.exit(p.side))) else "—"
        dashboard.text = buildString {
            appendLine(if (ready) "● Данные актуальны" else "○ "+status)
            appendLine("\nБаланс: "+fmt(engine.balance)+" USDT")
            appendLine("Bid / Ask: "+(if (fresh && q!=null) fmt(q.bid)+" / "+fmt(q.ask) else "—"))
            val a = engine.m1.averages()
            appendLine("EMA M1: "+(a?.let { fmt(it.fast)+" / "+fmt(it.mid)+" / "+fmt(it.slow) } ?: "прогрев"))
            appendLine("Сигнал: "+(if (ready) engine.signal()?.name ?: "НЕТ" else "ОЖИДАНИЕ"))
            appendLine("\nПозиция: "+(p?.side?.name ?: "НЕТ"))
            if (p!=null) {
                appendLine("Вход: "+fmt(p.entry))
                appendLine("Чистый PnL: "+pnl+" USDT")
                appendLine("SL: "+fmt(p.stopPrice())+" ("+fmt(p.stopNet*100)+"%)")
                appendLine("TP: "+fmt(p.targetPrice()))
            }
            appendLine("\nЗакрыто: "+engine.history.size)
            appendLine("Комиссии: "+fmt(engine.history.sumOf { it.fee })+" USDT")
            engine.history.takeLast(5).asReversed().forEach { appendLine(it.side.name+" "+it.reason+" "+fmt(it.net)+" USDT") }
        }
    }
    override fun onStart() {
        super.onStart()
        running = true
        connect()
        handler.post(ticker)
    }
    override fun onStop() {
        running = false
        generation++
        quoteSocket?.cancel(); marketSocket?.cancel()
        handler.removeCallbacksAndMessages(null)
        latest = null; marketAt = 0; engine.invalidate(); engine.enabled = false
        toggle.text = "Включить виртуальные входы"
        super.onStop()
    }
    private fun retry(g: Int, why: String) {
        if (!running || generation != g) return
        generation++
        quoteSocket?.cancel(); marketSocket?.cancel()
        latest = null; marketAt = 0; engine.invalidate(); status = why + " · переподключение"
        val next = generation
        handler.postDelayed({ if (running && generation==next) connect() },3000)
    }
    private fun connect() {
        val g = ++generation
        status = "Загрузка истории"
        thread {
            try {
                val rows = listOf("1m","5m").associateWith { interval ->
                    val url = "https://fapi.binance.com/fapi/v1/klines?symbol=BTCUSDT&interval="+interval+"&limit=250"
                    client.newCall(Request.Builder().url(url).build()).execute().use { res ->
                        check(res.isSuccessful) { "HTTP "+res.code }
                        val arr = JSONArray(res.body!!.string())
                        val now = System.currentTimeMillis()
                        (0 until arr.length()).map { arr.getJSONArray(it) }.filter { it.getLong(6)<now }
                            .map { Candle(it.getLong(0),it.getDouble(4),it.getDouble(5)) }
                    }
                }
                handler.post {
                    if (!running || generation!=g) return@post
                    engine.invalidate()
                    rows.forEach { (interval,bars) -> bars.forEach { engine.candle(interval,it,false) } }
                    status = "Ожидание потоков"
                    marketAt = System.currentTimeMillis()
                    quoteSocket = socket(g,true,"wss://fstream.binance.com/public/ws/btcusdt@bookTicker")
                    marketSocket = socket(g,false,"wss://fstream.binance.com/market/stream?streams=btcusdt@kline_1m/btcusdt@kline_5m")
                    handler.postDelayed({ if (running && generation==g && latest==null) retry(g,"Нет котировок") },15000)
                }
            } catch (e: Exception) { handler.post { retry(g,"REST: "+(e.message ?: "ошибка")) } }
        }
    }
    private fun socket(g: Int, book: Boolean, url: String): WebSocket =
        client.newWebSocket(Request.Builder().url(url).build(),object: WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                try {
                    val raw = JSONObject(text)
                    val obj = raw.optJSONObject("data") ?: raw
                    val received = System.currentTimeMillis()
                    if (book) {
                        val q = Quote(obj.getDouble("b"),obj.getDouble("a"),obj.optLong("E",received))
                        handler.post {
                            if (running && generation==g && q.valid && received-q.time in 0..3000) {
                                latest = q
                                if (engine.position!=null || received-marketAt in 0..5000) engine.quote(q,System.currentTimeMillis())
                            }
                        }
                    } else {
                        val k = obj.getJSONObject("k")
                        val c = Candle(k.getLong("t"),k.getDouble("c"),k.getDouble("v"))
                        val interval = k.getString("i")
                        val closed = k.getBoolean("x")
                        handler.post {
                            if (running && generation==g) {
                                marketAt = received
                                if (closed) engine.candle(interval,c,true)
                            }
                        }
                    }
                } catch (e: Exception) { handler.post { retry(g,"Ошибка данных") } }
            }
            override fun onFailure(webSocket: WebSocket,t: Throwable,response: Response?) {
                handler.post { retry(g,"WebSocket: "+(t.message ?: "ошибка")) }
            }
            override fun onClosed(webSocket: WebSocket,code: Int,reason: String) {
                handler.post { retry(g,"Поток закрыт") }
            }
        })
}
