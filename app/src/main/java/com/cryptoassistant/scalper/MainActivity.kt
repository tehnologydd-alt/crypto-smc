package com.cryptoassistant.scalper

import android.app.Activity
import android.app.AlertDialog
import android.text.InputType
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.content.res.ColorStateList
import android.view.View
import android.view.Gravity
import android.view.WindowManager
import android.widget.*
import okhttp3.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private val account = VirtualAccount()
    private val ledger by lazy { SqlLedger(applicationContext) }
    private var storageReady=false
    private var storageError: String?=null
    private val assets = listOf("BTCUSDT","ETHUSDT","SOLUSDT","BNBUSDT","XRPUSDT")
    private val markets = assets.associateWith { name -> MarketState(Engine(account).apply { selectSymbol(name) }) }
    private val engine get() = markets.getValue(symbol).engine
    private val selected get() = markets.getValue(symbol)
    private var autoEntries = false
    private data class MarketState(val engine: Engine, var generation: Int = 0, var book: WebSocket? = null,
        var market: WebSocket? = null, var latest: Quote? = null, var marketAt: Long = 0,
        var liveCandle: Candle? = null, var status: String = "Отключено")
    private val handler = Handler(Looper.getMainLooper())
    private val client = OkHttpClient.Builder().connectTimeout(10,TimeUnit.SECONDS)
        .readTimeout(15,TimeUnit.SECONDS).pingInterval(30,TimeUnit.SECONDS).build()
    private var running = false
    private val latest get() = selected.latest
    private val marketAt get() = selected.marketAt
    private val status get() = selected.status
    private val liveCandle get() = selected.liveCandle
    private val marketRows = mutableMapOf<String,TextView>()
    private var symbol = "BTCUSDT"
    private lateinit var assetButton: Button
    private lateinit var configLabel: TextView
    private val prefs by lazy { getSharedPreferences("scalper-settings",MODE_PRIVATE) }
    private lateinit var panel: LinearLayout
    private lateinit var dashboard: TextView
    private lateinit var chart: MarketChart
    private lateinit var accountValue: TextView
    private lateinit var positionValue: TextView
    private lateinit var positionInfo: TextView
    private lateinit var progressText: TextView
    private lateinit var progress: ProgressBar
    private lateinit var stats: TextView
    private lateinit var recent: TextView
    private val green = Color.rgb(42,201,154)
    private val red = Color.rgb(247,103,119)
    private val blue = Color.rgb(96,165,250)
    private val muted = Color.rgb(148,163,184)
    private fun dp(v: Int) = (v*resources.displayMetrics.density+0.5f).toInt()
    private fun rounded(color: Int, radius: Int=16) = GradientDrawable().apply {
        setColor(color); cornerRadius=dp(radius).toFloat()
    }
    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation=LinearLayout.VERTICAL
        background=rounded(Color.rgb(22,34,50))
        setPadding(dp(14),dp(12),dp(14),dp(12))
        panel.addView(this,LinearLayout.LayoutParams(-1,-2).apply { bottomMargin=dp(10) })
    }
    private fun field(parent: LinearLayout, value: String, size: Int, color: Int=Color.WHITE): TextView =
        TextView(this).apply {
            text=value; textSize=size.toFloat(); setTextColor(color)
            setPadding(0,dp(3),0,dp(3)); parent.addView(this)
        }
    private lateinit var toggle: Button
    private val ticker = object : Runnable {
        override fun run() {
            if (!running) return
            val now = System.currentTimeMillis()
            markets.forEach { (name,m) ->
                if (m.latest?.let { now-it.time > 10_000 } == true || m.marketAt > 0 && now-m.marketAt > 15_000)
                    retry(name,m.generation,"Нет свежих данных")
            }
            render()
            handler.postDelayed(this,250)
        }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        symbol = prefs.getString("symbol","BTCUSDT").takeIf { it in assets } ?: "BTCUSDT"
        val initial = loadSettings()
        markets.values.forEach { it.engine.settings = initial }
        try {
            account.attach(ledger,assets.toSet())
            markets.values.forEach { it.engine.restore() }
            storageReady=true
        } catch(e: Exception) {
            storageError="Ошибка восстановления SQLite: "+(e.message ?: e.javaClass.simpleName)
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor = Color.rgb(13,20,33)
        window.navigationBarColor = Color.rgb(13,20,33)
        panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16),dp(12),dp(16),dp(20))
            setBackgroundColor(Color.rgb(13,20,33))
        }
        val scroll = ScrollView(this).apply { fitsSystemWindows=true; isFillViewport=true; addView(panel) }
        setContentView(scroll)
        label("CRYPTO ASSISTANT",26)
        label("MA SCALPER  /  VIRTUAL",12).setTextColor(blue)
        val account=card()
        field(account,"ВИРТУАЛЬНЫЙ БАЛАНС",12,muted)
        accountValue=field(account,"—",30)
        stats=field(account,"",13,muted)
        assetButton = Button(this).apply {
            text = symbol + " · Binance USDⓈ-M"
            setOnClickListener { selectAsset() }
        }
        panel.addView(assetButton)
        panel.addView(Button(this).apply {
            text = "Настройки скальпера"
            setOnClickListener { editSettings() }
        })
        toggle = Button(this).apply {
            text = "Включить виртуальные входы"
            setOnClickListener {
                if (!storageReady || storageError!=null) return@setOnClickListener
                autoEntries = !autoEntries
                markets.values.forEach { it.engine.enabled = autoEntries }
                text = if (autoEntries) "Отключить новые входы" else "Включить виртуальные входы"
                render()
            }
        }
        panel.addView(toggle)
        val radar=card()
        field(radar,"РАДАР · 5 АКТИВОВ",12,muted)
        assets.forEach { name ->
            marketRows[name]=field(radar,name,14).apply {
                setPadding(0,dp(10),0,dp(10))
                setOnClickListener { showAsset(name) }
            }
        }
        val market=card()
        dashboard=field(market,"",13,muted)
        chart=MarketChart(this)
        market.addView(chart,LinearLayout.LayoutParams(-1,dp(310)))
        val positionCard=card()
        field(positionCard,"АКТИВНАЯ ПОЗИЦИЯ",12,muted)
        positionValue=field(positionCard,"—",25)
        positionInfo=field(positionCard,"",14)
        progress=ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply {
            max=1000; progressTintList=ColorStateList.valueOf(green)
            progressBackgroundTintList=ColorStateList.valueOf(Color.rgb(50,65,82))
        }
        positionCard.addView(progress,LinearLayout.LayoutParams(-1,dp(12)))
        progressText=field(positionCard,"",12,muted)
        val journal=card()
        field(journal,"ПОСЛЕДНИЕ СДЕЛКИ",12,muted)
        recent=field(journal,"",13)
        val config=card()
        field(config,"ПАРАМЕТРЫ НОВЫХ СДЕЛОК",12,muted)
        configLabel=field(config,"",13,muted)
        render()
    }
    private fun label(value: String, size: Int): TextView = TextView(this).apply {
        text = value; textSize = size.toFloat(); setTextColor(Color.rgb(225,235,250)); setPadding(0,12,0,12)
        panel.addView(this)
    }
    private fun loadSettings(): Settings = try {
        val o = JSONObject(prefs.getString("settings","{}") ?: "{}")
        val d = Settings()
        Settings(o.optDouble("margin",d.margin),o.optInt("leverage",d.leverage),
            o.optDouble("fee",d.fee),o.optDouble("target",d.target),
            o.optDouble("initialLoss",d.initialLoss),o.optDouble("activation",d.activation),
            o.optDouble("trailGap",d.trailGap),o.optDouble("maxSpread",d.maxSpread))
    } catch (_: Exception) { Settings() }
    private fun saveSettings(s: Settings) {
        val o = JSONObject().put("margin",s.margin).put("leverage",s.leverage)
            .put("fee",s.fee).put("target",s.target).put("initialLoss",s.initialLoss)
            .put("activation",s.activation).put("trailGap",s.trailGap).put("maxSpread",s.maxSpread)
        prefs.edit().putString("settings",o.toString()).apply()
    }
    private fun showAsset(name: String) {
        symbol=name
        prefs.edit().putString("symbol",symbol).apply()
        assetButton.text=symbol+" · Binance USDⓈ-M"
        render()
    }
    private fun selectAsset() {
        AlertDialog.Builder(this).setTitle("График торговой пары")
            .setSingleChoiceItems(assets.toTypedArray(),assets.indexOf(symbol)) { dialog,index ->
                showAsset(assets[index]); dialog.dismiss()
            }.setNegativeButton("Отмена",null).show()
    }
    private fun editSettings() {
        val s = engine.settings
        val form = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32,16,32,16) }
        val names = listOf("Маржа (USDT)","Плечо (1–20)","Комиссия за сторону (%)",
            "Цель чистой прибыли (%)","Начальный чистый убыток (%)","Активация безубытка (%)",
            "Дистанция трейлинга (%)","Максимальный спред (%)")
        val values = listOf(s.margin,s.leverage.toDouble(),s.fee*100,s.target*100,s.initialLoss*100,
            s.activation*100,s.trailGap*100,s.maxSpread*100)
        val fields = names.mapIndexed { i, name ->
            form.addView(TextView(this).apply { text = name })
            EditText(this).apply {
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                setText(if(i==1) s.leverage.toString() else fmt(values[i]))
                form.addView(this)
            }
        }
        val dialog = AlertDialog.Builder(this).setTitle("Параметры новых сделок")
            .setView(ScrollView(this).apply { addView(form) })
            .setNegativeButton("Отмена",null).setPositiveButton("Сохранить",null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                try {
                    val v = fields.map { it.text.toString().replace(',','.').toDouble() }
                    require(v.all { it.isFinite() } && v[1] == v[1].toInt().toDouble())
                    require(v[0] <= engine.balance)
                    val next = Settings(v[0],v[1].toInt(),v[2]/100,v[3]/100,v[4]/100,v[5]/100,v[6]/100,v[7]/100)
                    markets.values.forEach { it.engine.settings = next }
                    saveSettings(next)
                    render()
                    dialog.dismiss()
                } catch (_: Exception) {
                    Toast.makeText(this,"Проверьте параметры: цель > активации ≥ дистанции > 0; SL должен превышать комиссии и допустимый спред",Toast.LENGTH_LONG).show()
                }
            }
        }
        dialog.show()
    }
    private fun fmt(v: Double) = String.format(Locale.US,"%.4f",v)
    private fun render() {
        val q = latest
        val p = engine.position
        val fresh = q != null && System.currentTimeMillis()-q.time in 0..3000
        val ready = fresh && engine.m1.averages()!=null && engine.m5.averages()!=null && System.currentTimeMillis()-marketAt in 0..5000
        val pnl = if (p!=null && q!=null && fresh) fmt(p.net(q.exit(p.side))) else "—"
        assetButton.isEnabled = true
        val s = engine.settings
        configLabel.text = "EMA 9 / 21 / 50 · M1 + M5\nЦель "+fmt(s.target*100)+"% · SL −"+fmt(s.initialLoss*100)+"%\nБезубыток "+fmt(s.activation*100)+"% · отступ "+fmt(s.trailGap*100)+"%\nМаржа "+fmt(s.margin)+" USDT · ×"+s.leverage+" · комиссия "+fmt(s.fee*100)+"%/сторона\nНастройки применяются к новым позициям. SQLite: баланс и сделки сохраняются. Сопровождение пока только на открытом экране."
        val closed=engine.history
        val wins=closed.count { it.net>0 }
        val now=System.currentTimeMillis()
        val active=markets.values.count { it.engine.position!=null }
        markets.forEach { (name,m) ->
            val mq=m.latest
            val mp=m.engine.position
            val valid=mq!=null && now-mq.time in 0..3000
            val marketReady=valid && now-m.marketAt in 0..5000 && m.engine.m1.averages()!=null && m.engine.m5.averages()!=null
            val direction=if(marketReady) m.engine.signal()?.name ?: "НЕТ СИГНАЛА" else "ОЖИДАНИЕ"
            val pnlText=if(mp!=null && mq!=null && valid) fmt(mp.net(mq.exit(mp.side)))+" USDT" else "—"
            marketRows.getValue(name).apply {
                text=(if(name==symbol) "▸ " else "")+name+"  ·  "+(if(mp!=null) mp.side.name+"  "+pnlText else direction)
                setTextColor(if(name==symbol) blue else if(mp!=null && mq!=null && valid) { if(mp.net(mq.exit(mp.side))>=0) green else red } else muted)
            }
        }
        recent.text=if(closed.isEmpty()) "Нет завершённых сделок" else closed.takeLast(5).asReversed().joinToString("\n") { it.symbol+" · "+it.side.name+" · "+it.reason+" · "+fmt(it.net)+" USDT" }
        accountValue.text=if(storageReady) String.format(Locale.US,"%.2f USDT",engine.balance) else "—"
        toggle.isEnabled=storageReady && storageError==null
        stats.text="Сделки: "+closed.size+"  ·  Win: "+(if(closed.isEmpty()) "—" else String.format(Locale.US,"%.1f%%",100.0*wins/closed.size))+"\nЧистый итог: "+fmt(closed.sumOf { it.net })+" USDT  ·  Комиссии: "+fmt(closed.sumOf { it.fee })+"\nПозиции: "+active+" / "+assets.size+"  ·  Резерв: "+fmt(account.reserved)+"\nСвободная маржа: "+fmt(account.available)+" USDT"
        dashboard.text=buildString {
            storageError?.let { appendLine(it+" · новые входы заблокированы") }
            appendLine(if (ready) "● Данные актуальны" else "○ "+status)
            appendLine("Bid / Ask: "+(if (fresh && q!=null) fmt(q.bid)+" / "+fmt(q.ask) else "—"))
            append("Сигнал: "+(if(ready) engine.signal()?.name ?: "НЕТ" else "ОЖИДАНИЕ"))
        }
        chart.update(symbol,engine.m1.chartPoints(if(ready) liveCandle else null),q,p,fresh)
        if(p==null) {
            positionValue.text="Нет позиции"; positionValue.setTextColor(muted)
            positionInfo.text=if(engine.enabled) "Поиск точки входа" else "Автоматические входы отключены"
            progress.progress=0; progress.visibility=View.GONE; progressText.text=""
        } else {
            val rate=if(q!=null && fresh) p.netRate(q.exit(p.side)) else null
            positionValue.text=p.side.name+"  "+(if(rate==null) "—" else fmt(rate*100)+"%")
            positionValue.setTextColor(if(rate==null) muted else if(rate>=0) green else red)
            positionInfo.text="Чистый PnL: "+pnl+" USDT\nВход: "+fmt(p.entry)+"  ·  ×"+p.settings.leverage+"\nSL: "+fmt(p.stopPrice())+" ("+fmt(p.stopNet*100)+"%)\nTP: "+fmt(p.targetPrice())+"  ·  Маржа: "+fmt(p.settings.margin)+" USDT"
            progress.visibility=View.VISIBLE
            progress.progress=if(rate==null) 0 else ((rate/p.settings.target).coerceIn(0.0,1.0)*1000).toInt()
            progressText.text=if(rate==null) "Нет свежей цены" else "Цель "+fmt(p.settings.target*100)+"%  ·  "+(if(p.stopNet>=0) "SL в безубытке или прибыли" else "Начальная защита")
        }
    }
    override fun onStart() {
        super.onStart()
        running = true
        if(storageReady) assets.forEach { connect(it) }
        handler.post(ticker)
    }
    override fun onStop() {
        running = false
        autoEntries = false
        markets.values.forEach { m ->
            m.generation++
            m.book?.cancel(); m.market?.cancel()
            m.latest=null; m.liveCandle=null; m.marketAt=0
            m.engine.invalidate(); m.engine.enabled=false
        }
        handler.removeCallbacksAndMessages(null)
        toggle.text = "Включить виртуальные входы"
        super.onStop()
    }
    override fun onDestroy() {
        ledger.close()
        super.onDestroy()
    }
    private fun retry(name: String,g: Int,why: String) {
        val m=markets.getValue(name)
        if (!running || m.generation != g) return
        m.generation++
        m.book?.cancel(); m.market?.cancel()
        m.latest=null; m.liveCandle=null; m.marketAt=0
        m.engine.invalidate(); m.status=why+" · переподключение"
        val next=m.generation
        handler.postDelayed({ if(running && m.generation==next) connect(name) },3000)
    }
    private fun connect(name: String) {
        val m=markets.getValue(name)
        val g=++m.generation
        val stream=name.lowercase(Locale.ROOT)
        m.status="Загрузка истории"
        thread {
            try {
                val rows=listOf("1m","5m").associateWith { interval ->
                    val url="https://fapi.binance.com/fapi/v1/klines?symbol="+name+"&interval="+interval+"&limit=250"
                    client.newCall(Request.Builder().url(url).build()).execute().use { res ->
                        check(res.isSuccessful) { "HTTP "+res.code }
                        val arr=JSONArray(res.body!!.string())
                        val now=System.currentTimeMillis()
                        (0 until arr.length()).map { arr.getJSONArray(it) }.filter { it.getLong(6)<now }
                            .map { Candle(it.getLong(0),it.getDouble(4),it.getDouble(5),it.getDouble(1),it.getDouble(2),it.getDouble(3)) }
                    }
                }
                handler.post {
                    if(!running || m.generation!=g) return@post
                    m.engine.invalidate()
                    rows.forEach { (interval,bars) -> bars.forEach { m.engine.candle(interval,it,false) } }
                    m.status="Ожидание потоков"
                    m.marketAt=System.currentTimeMillis()
                    m.book=socket(name,g,true,"wss://fstream.binance.com/public/ws/$stream@bookTicker")
                    m.market=socket(name,g,false,"wss://fstream.binance.com/market/stream?streams=$stream@kline_1m/$stream@kline_5m")
                    handler.postDelayed({ if(running && m.generation==g && m.latest==null) retry(name,g,"Нет котировок") },15000)
                }
            } catch(e:Exception) { handler.post { retry(name,g,"REST: "+(e.message ?: "ошибка")) } }
        }
    }
    private fun socket(name: String,g: Int,book: Boolean,url: String): WebSocket =
        client.newWebSocket(Request.Builder().url(url).build(),object: WebSocketListener() {
            override fun onMessage(webSocket: WebSocket,text: String) {
                try {
                    val raw=JSONObject(text)
                    val obj=raw.optJSONObject("data") ?: raw
                    if(obj.getString("s")!=name) return
                    val received=System.currentTimeMillis()
                    if(book) {
                        val q=Quote(obj.getDouble("b"),obj.getDouble("a"),obj.optLong("E",received))
                        handler.post {
                            val m=markets.getValue(name)
                            if(running && m.generation==g && q.valid && received-q.time in 0..3000 &&
                                q.time >= (m.latest?.time ?: 0L)) {
                                m.latest=q
                                if(storageReady && (m.engine.position!=null || received-m.marketAt in 0..5000)) {
                                    try { m.engine.quote(q,System.currentTimeMillis()) }
                                    catch(e:Exception) {
                                        storageError="Ошибка записи SQLite: "+(e.message ?: e.javaClass.simpleName)
                                        autoEntries=false
                                        markets.values.forEach { it.engine.enabled=false }
                                        toggle.text="Входы заблокированы"
                                    }
                                }
                            }
                        }
                    } else {
                        val k=obj.getJSONObject("k")
                        val candle=Candle(k.getLong("t"),k.getDouble("c"),k.getDouble("v"),k.getDouble("o"),k.getDouble("h"),k.getDouble("l"))
                        val interval=k.getString("i")
                        val closed=k.getBoolean("x")
                        handler.post {
                            val m=markets.getValue(name)
                            if(running && m.generation==g && candle.valid) {
                                m.marketAt=received
                                if(closed) m.engine.candle(interval,candle,true)
                                if(interval=="1m") m.liveCandle=if(closed) null else candle
                            }
                        }
                    }
                } catch(e:Exception) { handler.post { retry(name,g,"Ошибка данных") } }
            }
            override fun onFailure(webSocket:WebSocket,t:Throwable,response:Response?) {
                handler.post { retry(name,g,"WebSocket: "+(t.message ?: "ошибка")) }
            }
            override fun onClosed(webSocket:WebSocket,code:Int,reason:String) {
                handler.post { retry(name,g,"Поток закрыт") }
            }
        })
}
