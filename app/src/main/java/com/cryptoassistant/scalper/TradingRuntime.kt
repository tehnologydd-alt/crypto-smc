package com.cryptoassistant.scalper

import android.content.Context
import android.os.Handler
import android.os.Looper
import okhttp3.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean

// Shared by the service and screen, accessed exclusively on the main looper.
class TradingRuntime private constructor(private val context: Context) {
    companion object {
        private var instance: TradingRuntime?=null
        fun get(context: Context): TradingRuntime = instance ?: TradingRuntime(context.applicationContext).also { instance=it }
    }
    var account=VirtualAccount()
        private set
    private val ledger=SqlLedger(context)
    val events=EventCenter(context)
    val signalAudit=SignalAudit(context)
    var storageReady=false
        private set
    var storageError: String?=null
        private set
    val assets=listOf("BTCUSDT","ETHUSDT","SOLUSDT","BNBUSDT","XRPUSDT")
    data class MarketState(val engine: Engine,var generation: Int=0,var book: WebSocket?=null,
        var market: WebSocket?=null,var latest: Quote?=null,var marketAt: Long=0,
        var liveCandle: Candle?=null,var status: String="Отключено",var audited:EntryDecision?=null,
        var failures:Int=0,var connectedAt:Long=0,var warmup:Future<*>?=null,var warmupToken:AtomicBoolean?=null,
        var markAt:Long=0,var quotes:Long=0,var reconnects:Long=0,
        var bookAt:Long=0,var bookStarted:Long=0,var marketStarted:Long=0,
        var bookFailures:Int=0,var marketFailures:Int=0,var bookStatus:String="Отключено",var marketStatus:String="Отключено",
        var lastError:String="",var clockDelta:Long?=null)
    var markets=assets.associateWith { name -> MarketState(Engine(account,realistic=true).apply { selectSymbol(name) }) }
        private set
    private val handler=Handler(Looper.getMainLooper())
    private val warmups=Executors.newFixedThreadPool(3)
    private val client=OkHttpClient.Builder().connectTimeout(10,TimeUnit.SECONDS)
        .readTimeout(0,TimeUnit.SECONDS).pingInterval(30,TimeUnit.SECONDS).build()
    private val restClient=client.newBuilder().readTimeout(15,TimeUnit.SECONDS).callTimeout(20,TimeUnit.SECONDS).build()
    var running=false
        private set
    var autoEntries=false
        private set
    private val prefs=context.getSharedPreferences("scalper-settings",Context.MODE_PRIVATE)
    init {
        val settings=try {
            val o=JSONObject(prefs.getString("settings","{}") ?: "{}")
            val d=Settings()
            Settings(o.optDouble("margin",d.margin),o.optInt("leverage",d.leverage),o.optDouble("fee",d.fee),
                o.optDouble("target",d.target),o.optDouble("initialLoss",d.initialLoss),o.optDouble("activation",d.activation),
                o.optDouble("trailGap",d.trailGap),o.optDouble("maxSpread",d.maxSpread))
        } catch(_:Exception) { Settings() }
        markets.values.forEach { it.engine.settings=settings }
        try {
            val persisted=ledger.loadSettings() ?: settings.also { ledger.saveSettings(it) }
            markets.values.forEach { it.engine.settings=persisted }
            account.attach(ledger,assets.toSet())
            markets.values.forEach { it.engine.restore() }
            storageReady=true
        } catch(e:Exception) { storageError="Ошибка восстановления SQLite: "+(e.message ?: e.javaClass.simpleName) }
    }
    fun updateSettings(settings:Settings) {
        check(storageReady && storageError==null)
        ledger.saveSettings(settings)
        markets.values.forEach { it.engine.settings=settings }
    }
    fun exportBackup():ByteArray {
        check(storageReady && storageError==null)
        val snapshot=ledger.load()
        BackupCodec.validate(snapshot,assets.toSet())
        return BackupCodec.encode(PortableBackup(snapshot,markets.values.first().engine.settings,System.currentTimeMillis()))
    }
    private val rollbackFile get()=android.util.AtomicFile(java.io.File(context.filesDir,"before-restore.json"))
    fun previousBackup():ByteArray=rollbackFile.openRead().use { BackupCodec.read(it) }
    fun hasPreviousBackup():Boolean=rollbackFile.baseFile.exists()
    fun restoreBackup(backup:PortableBackup) {
        check(!running && activeCount==0 && storageReady && storageError==null) { "Остановите мониторинг и завершите позиции" }
        BackupCodec.validate(backup.snapshot,assets.toSet())
        // Preserve the current state before replacing any records.
        val previous=exportBackup()
        val file=rollbackFile
        val output=file.startWrite()
        try { output.write(previous); file.finishWrite(output) }
        catch(e:Exception) { file.failWrite(output); throw e }
        val seed=(markets.values.maxOfOrNull { it.generation } ?: 0)+1
        ledger.replaceFromBackup(backup.snapshot,backup.settings)
        try {
            val next=VirtualAccount()
            next.attach(ledger,assets.toSet())
            val nextMarkets=assets.associateWith { name ->
                MarketState(Engine(next,realistic=true).apply { selectSymbol(name); settings=backup.settings; restore() },generation=seed)
            }
            account=next
            markets=nextMarkets
            setEntries(false)
        } catch(e:Exception) {
            storageReady=false
            storageError="Ошибка загрузки после восстановления: "+(e.message ?: e.javaClass.simpleName)
            throw e
        }
    }
    val activeCount get()=markets.values.count { it.engine.position!=null }
    fun readyCount(now:Long=System.currentTimeMillis())=markets.values.count { m ->
        m.latest?.let { now-it.time in 0..3000 }==true && now-m.marketAt in 0..5000 &&
            m.engine.m1.ready && m.engine.m5.ready && m.engine.mark?.let { now-it.time in 0..5000 }==true
    }
    fun setEntries(enabled:Boolean) {
        autoEntries=enabled && running && storageReady && storageError==null
        markets.values.forEach { it.engine.enabled=autoEntries }
    }
    fun connectionStatus(name:String):String {
        val m=markets.getValue(name)
        val now=System.currentTimeMillis()
        fun age(t:Long)=if(t>0) ((now-t).coerceAtLeast(0)/1000).toString()+" с" else "—"
        return "Bid/Ask: "+m.bookStatus+" · возраст "+age(m.bookAt)+
            "\nСвечи: "+m.marketStatus+" · возраст "+age(m.marketAt)+
            "\nMark: "+age(m.markAt)+
            (m.clockDelta?.let { "\nРазница времени E/телефон: "+it+" мс" } ?: "")+
            (if(m.lastError.isNotEmpty()) "\nПоследний сбой: "+m.lastError else "")
    }
    private val watchdog=object:Runnable {
        override fun run() {
            if(!running) return
            val now=System.currentTimeMillis()
            markets.forEach { (name,m) ->
                if(m.book!=null && now-maxOf(m.bookAt,m.bookStarted)>25_000)
                    retryBook(name,m.generation,m.book,"Bid/Ask: нет сообщений")
                if(m.market!=null && now-m.marketStarted>20_000) {
                    val stale=now-maxOf(m.marketAt,m.marketStarted)>20_000 || now-maxOf(m.markAt,m.marketStarted)>20_000
                    val gap=!m.engine.m1.ready || !m.engine.m5.ready ||
                        m.engine.m1.lastTime+120_000L<now-5_000L || m.engine.m5.lastTime+600_000L<now-5_000L
                    if(stale || gap) retryMarket(name,m.generation,m.market,if(stale) "Market: нет свечей/Mark" else "Market: разрыв истории")
                }
            }
            handler.postDelayed(this,1000)
        }
    }
    fun start() {
        if(running || !storageReady) return
        running=true
        assets.forEachIndexed { i,name ->
            val m=markets.getValue(name); val g=++m.generation
            handler.postDelayed({ if(running && m.generation==g) {
                connectBook(name,g); connectMarket(name,g)
            } },i*250L)
        }
        handler.post(watchdog)
    }
    fun stop() {
        setEntries(false)
        running=false
        handler.removeCallbacksAndMessages(null)
        markets.values.forEach { m ->
            m.generation++
            cancelFeed(m)
            m.bookFailures=0; m.marketFailures=0
            m.engine.invalidate(); m.status="Остановлено"
            m.bookStatus="Остановлено"; m.marketStatus="Остановлено"
        }
    }
    private fun cancelFeed(m:MarketState) {
        m.warmupToken?.set(true); m.warmup?.cancel(true)
        m.warmup=null; m.warmupToken=null
        val book=m.book; val market=m.market
        m.book=null; m.market=null
        book?.cancel(); market?.cancel()
        m.latest=null; m.liveCandle=null; m.marketAt=0; m.markAt=0
        m.bookAt=0; m.bookStarted=0; m.marketStarted=0
    }
    private fun retryBook(name:String,g:Int,source:WebSocket?,why:String) {
        val m=markets.getValue(name)
        if(!running || m.generation!=g || source==null || m.book!==source) return
        m.book=null; source.cancel(); m.latest=null; m.bookAt=0
        val delay=RuntimePolicy.reconnectDelay(m.bookFailures,m.engine.position!=null)
        m.bookFailures=(m.bookFailures+1).coerceAtMost(10)
        m.reconnects++; m.lastError=why; m.bookStatus="Повтор через "+delay/1000+" с"
        handler.postDelayed({ if(running && m.generation==g && m.book==null) connectBook(name,g) },delay)
    }
    private fun retryMarket(name:String,g:Int,source:WebSocket?,why:String) {
        val m=markets.getValue(name)
        if(!running || m.generation!=g || (source!=null && m.market!==source)) return
        val old=m.market
        m.market=null; old?.cancel()
        m.warmupToken?.set(true); m.warmup?.cancel(true); m.warmup=null; m.warmupToken=null
        m.marketAt=0; m.markAt=0; m.liveCandle=null
        val delay=RuntimePolicy.reconnectDelay(m.marketFailures,m.engine.position!=null)
        m.marketFailures=(m.marketFailures+1).coerceAtMost(10)
        m.reconnects++; m.lastError=why; m.marketStatus="Повтор через "+delay/1000+" с"
        handler.postDelayed({ if(running && m.generation==g && m.market==null && m.warmup==null) connectMarket(name,g) },delay)
    }
    fun reconnectNow() {
        if(!running) return
        markets.forEach { (name,m) ->
            val g=++m.generation
            cancelFeed(m); m.bookFailures=0; m.marketFailures=0
            // Preserve closed candles for display; new entries require fresh streams.
            connectBook(name,g); connectMarket(name,g)
        }
    }
    private fun connectBook(name:String,g:Int) {
        val m=markets.getValue(name)
        if(!running || m.generation!=g || m.book!=null) return
        val stream=name.lowercase(Locale.ROOT)
        m.bookStarted=System.currentTimeMillis(); m.bookStatus="Подключение"
        m.book=socket(name,g,true,"wss://fstream.binance.com/public/ws/$stream@bookTicker")
    }
    private fun connectMarket(name:String,g:Int) {
        val m=markets.getValue(name)
        if(!running || m.generation!=g || m.market!=null || m.warmup!=null) return
        val stream=name.lowercase(Locale.ROOT)
        m.marketStatus="Загрузка истории REST"
        val token=AtomicBoolean(false)
        m.warmupToken=token
        m.warmup=warmups.submit {
            try {
                val rows=listOf("1m","5m").associateWith { interval ->
                    check(!token.get() && !Thread.currentThread().isInterrupted)
                    val url="https://fapi.binance.com/fapi/v1/klines?symbol="+name+"&interval="+interval+"&limit=250"
                    restClient.newCall(Request.Builder().url(url).build()).execute().use { res ->
                        check(res.isSuccessful) { "HTTP "+res.code+" "+(res.body?.string()?.take(180) ?: "") }
                        val arr=JSONArray(res.body!!.string())
                        val now=System.currentTimeMillis()
                        (0 until arr.length()).map { arr.getJSONArray(it) }.filter { it.getLong(6)<now }
                            .map { Candle(it.getLong(0),it.getDouble(4),it.getDouble(5),it.getDouble(1),it.getDouble(2),it.getDouble(3)) }
                    }
                }
                handler.post {
                    if(!running || m.generation!=g || token.get()) return@post
                    m.warmup=null; m.warmupToken=null
                    m.engine.invalidate()
                    rows.forEach { (interval,bars) -> bars.forEach { m.engine.candle(interval,it,false) } }
                    m.marketStatus="Ожидание WebSocket"
                    m.marketStarted=System.currentTimeMillis()
                    m.market=socket(name,g,false,"wss://fstream.binance.com/market/stream?streams=$stream@kline_1m/$stream@kline_5m/$stream@markPrice@1s")
                }
            } catch(e:Exception) {
                if(!token.get()) handler.post { if(!token.get()) retryMarket(name,g,null,"REST: "+(e.message ?: "ошибка")) }
            }
        }
    }
    fun receivedQuotes():Long=markets.values.sumOf { it.quotes }
    fun reconnectCount():Long=markets.values.sumOf { it.reconnects }
    private fun format(v:Double)=String.format(Locale.US,"%.5f",v)
    private fun processQuote(name:String,m:MarketState,q:Quote,now:Long) {
        val before=m.engine.position
        val oldCount=account.history.size
        m.engine.quote(q,now)
        val decision=m.engine.lastDecision
        if(decision!=null && decision!=m.audited && signalAudit.record(name,decision)) m.audited=decision
        val after=m.engine.position
        if(before==null && after!=null) {
            events.publish(TradeEvent(EventKind.ENTRY,name,now,name+" · "+after.side.name,
                "Вход "+format(after.entry)+" | TP "+format(after.targetPrice())+" | SL "+format(after.stopPrice())))
        } else if(before!=null && after==null && account.history.size>oldCount) {
            val t=account.history.last()
            val kind=EventRules.close(t.reason,t.net)
            events.publish(TradeEvent(kind,name,now,name+" · "+kind.label,
                t.side.name+" | Чистый итог "+format(t.net)+" USDT | Цена "+format(t.exit)))
        } else if(before!=null && after!=null) {
            val kind=EventRules.trail(before.stopNet,after.stopNet)
            if(kind!=null) events.publish(TradeEvent(kind,name,now,name+" · "+kind.label,
                "SL "+format(after.stopPrice())+" | Защищённый уровень "+format(after.stopNet*100)+"% (без гарантии исполнения)"))
        }
    }
    private fun socket(name: String,g: Int,book: Boolean,url: String): WebSocket =
        client.newWebSocket(Request.Builder().url(url).build(),object: WebSocketListener() {
            override fun onOpen(webSocket:WebSocket,response:Response) {
                handler.post {
                    val m=markets.getValue(name)
                    if(running && m.generation==g && (if(book) m.book===webSocket else m.market===webSocket)) {
                        if(book) m.bookStatus="WS открыт" else m.marketStatus="WS открыт"
                    }
                }
            }
            override fun onMessage(webSocket: WebSocket,text: String) {
                try {
                    val raw=JSONObject(text)
                    val obj=raw.optJSONObject("data") ?: raw
                    if(obj.optString("s")!=name) return
                    val received=System.currentTimeMillis()
                    if(book) {
                        val q=Quote(obj.getDouble("b"),obj.getDouble("a"),obj.optLong("E",received))
                        handler.post {
                            val m=markets.getValue(name)
                            if(!running || m.generation!=g || m.book!==webSocket || !q.valid) return@post
                            m.bookAt=received; m.clockDelta=received-q.time
                            if(received-q.time !in 0..3000) { m.bookStatus="Время котировки не совпадает"; return@post }
                            if(q.time >= (m.latest?.time ?: 0L)) {
                                m.bookStatus="LIVE"; m.bookFailures=0
                                m.latest=q
                                m.quotes++
                                if(storageReady && (m.engine.position!=null || received-m.marketAt in 0..5000)) {
                                    try { processQuote(name,m,q,System.currentTimeMillis()) }
                                    catch(e:Exception) {
                                        val message="Ошибка записи SQLite: "+(e.message ?: e.javaClass.simpleName)
                                        if(storageError!=message) events.publish(TradeEvent(EventKind.ERROR,name,System.currentTimeMillis(),"Ошибка торгового ядра",message))
                                        storageError=message
                                        autoEntries=false
                                        markets.values.forEach { it.engine.enabled=false }
                                        
                                    }
                                }
                            }
                        }
                    } else if(obj.optString("e")=="markPriceUpdate") {
                        val tick=MarkTick(obj.getDouble("p"),obj.getDouble("r"),obj.getLong("T"),obj.getLong("E"))
                        handler.post {
                            val m=markets.getValue(name)
                            if(running && m.generation==g && m.market===webSocket && tick.valid) {
                                try {
                                    val now=System.currentTimeMillis()
                                    m.engine.markTick(tick,now)
                                    if(now-tick.time in 0..5000) { m.markAt=now; if(m.marketAt>0) { m.marketStatus="LIVE"; m.marketFailures=0 } }
                                    val q=m.latest
                                    if(q!=null && now-q.time in 0..3000 && m.engine.position!=null &&
                                        m.engine.mark?.let { now-it.time in 0..5000 && m.engine.position?.liquidated(it.price)==true }==true)
                                        processQuote(name,m,q,now)
                                } catch(e:Exception) {
                                    storageError="Ошибка сохранения funding: "+(e.message ?: e.javaClass.simpleName)
                                    setEntries(false)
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
                            if(running && m.generation==g && m.market===webSocket && candle.valid) {
                                m.marketAt=received
                                if(m.markAt>0) m.marketStatus="LIVE"
                                if(closed) m.engine.candle(interval,candle,true)
                                if(interval=="1m") m.liveCandle=if(closed) null else candle
                            }
                        }
                    }
                } catch(e:Exception) { handler.post {
                    val why="Разбор "+(if(book) "Bid/Ask" else "Market")+": "+(e.message ?: e.javaClass.simpleName)
                    if(book) retryBook(name,g,webSocket,why) else retryMarket(name,g,webSocket,why)
                } }
            }
            override fun onFailure(webSocket:WebSocket,t:Throwable,response:Response?) {
                handler.post {
                    val why=(if(book) "Public" else "Market")+" WS "+(response?.code?.toString() ?: "")+": "+(t.message ?: "ошибка")
                    if(book) retryBook(name,g,webSocket,why) else retryMarket(name,g,webSocket,why)
                }
            }
            override fun onClosed(webSocket:WebSocket,code:Int,reason:String) {
                handler.post { if(book) retryBook(name,g,webSocket,"Public закрыт "+code+" "+reason) else retryMarket(name,g,webSocket,"Market закрыт "+code+" "+reason) }
            }
        })
}
