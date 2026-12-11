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
        var markAt:Long=0,var quotes:Long=0,var reconnects:Long=0)
    var markets=assets.associateWith { name -> MarketState(Engine(account,realistic=true).apply { selectSymbol(name) }) }
        private set
    private val handler=Handler(Looper.getMainLooper())
    private val warmups=Executors.newFixedThreadPool(3)
    private val client=OkHttpClient.Builder().connectTimeout(10,TimeUnit.SECONDS)
        .readTimeout(15,TimeUnit.SECONDS).pingInterval(30,TimeUnit.SECONDS).build()
    private val restClient=client.newBuilder().callTimeout(20,TimeUnit.SECONDS).build()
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
    private val watchdog=object:Runnable {
        override fun run() {
            if(!running) return
            val now=System.currentTimeMillis()
            markets.forEach { (name,m) ->
                val bookStale=m.book!=null && now-(m.latest?.time ?: m.connectedAt)>10_000
                val marketStale=m.market!=null && (now-m.marketAt>15_000 || now-m.markAt>12_000)
                val missingBar=m.market!=null && now-m.marketAt in 0..15_000 && now-m.connectedAt>15_000 &&
                    (!m.engine.m1.ready || !m.engine.m5.ready || (m.engine.m1.lastTime+120_000L < now-5_000L) || (m.engine.m5.lastTime+600_000L < now-5_000L))
                if(bookStale || marketStale || missingBar) retry(name,m.generation,if(missingBar) "Пропуск свечи" else "Нет свежих данных")
                else if(m.connectedAt>0 && now-m.connectedAt>30_000 && m.market!=null && m.latest?.let { now-it.time in 0..3000 }==true &&
                    now-m.markAt in 0..5000 && m.engine.m1.ready && m.engine.m5.ready) m.failures=0
            }
            handler.postDelayed(this,1000)
        }
    }
    fun start() {
        if(running || !storageReady) return
        running=true
        assets.forEach { connect(it) }
        handler.post(watchdog)
    }
    fun stop() {
        setEntries(false)
        running=false
        handler.removeCallbacksAndMessages(null)
        markets.values.forEach { m ->
            m.generation++
            cancelFeed(m)
            m.failures=0
            m.engine.invalidate(); m.status="Остановлено"
        }
    }
    private fun cancelFeed(m:MarketState) {
        m.warmupToken?.set(true); m.warmup?.cancel(true)
        m.warmup=null; m.warmupToken=null
        m.book?.cancel(); m.market?.cancel(); m.book=null; m.market=null
        m.latest=null; m.liveCandle=null; m.marketAt=0; m.markAt=0; m.connectedAt=0
    }
    private fun retry(name:String,g:Int,why:String) {
        val m=markets.getValue(name)
        if(!running || m.generation!=g) return
        m.generation++
        cancelFeed(m)
        m.engine.invalidate()
        val delay=RuntimePolicy.reconnectDelay(m.failures,m.engine.position!=null)
        m.failures=(m.failures+1).coerceAtMost(10)
        m.reconnects++
        m.status=why+" · повтор через "+delay/1000+" с"
        val next=m.generation
        handler.postDelayed({ if(running && m.generation==next) connect(name) },delay)
    }
    private fun connect(name:String) {
        val m=markets.getValue(name)
        val g=++m.generation
        val stream=name.lowercase(Locale.ROOT)
        m.status="Загрузка истории"
        m.connectedAt=System.currentTimeMillis()
        // Quotes can manage restored positions while candle history warms up.
        m.book=socket(name,g,true,"wss://fstream.binance.com/public/ws/$stream@bookTicker")
        val token=AtomicBoolean(false)
        m.warmupToken=token
        m.warmup=warmups.submit {
            try {
                val rows=listOf("1m","5m").associateWith { interval ->
                    check(!token.get() && !Thread.currentThread().isInterrupted)
                    val url="https://fapi.binance.com/fapi/v1/klines?symbol="+name+"&interval="+interval+"&limit=250"
                    restClient.newCall(Request.Builder().url(url).build()).execute().use { res ->
                        check(res.isSuccessful) { "HTTP "+res.code }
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
                    m.status="Ожидание потоков"
                    m.marketAt=System.currentTimeMillis(); m.markAt=m.marketAt
                    m.market=socket(name,g,false,"wss://fstream.binance.com/market/stream?streams=$stream@kline_1m/$stream@kline_5m/$stream@markPrice@1s")
                }
            } catch(e:Exception) {
                if(!token.get()) handler.post { retry(name,g,"REST: "+(e.message ?: "ошибка")) }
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
                            if(running && m.generation==g && tick.valid) {
                                try {
                                    val now=System.currentTimeMillis()
                                    m.engine.markTick(tick,now)
                                    if(now-tick.time in 0..5000) m.markAt=now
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
