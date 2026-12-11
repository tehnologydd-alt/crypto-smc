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
    data class MarketState(val engine: Engine,var generation: Int=0,var latest: Quote?=null,var marketAt: Long=0,
        var liveCandle:Candle?=null,var status:String="Отключено",var audited:EntryDecision?=null,
        var warmup:Future<*>?=null,var warmupToken:AtomicBoolean?=null,var markAt:Long=0,
        var quotes:Long=0,var reconnects:Long=0,var bookAt:Long=0,var bookStatus:String="Отключено",
        var marketStatus:String="Отключено",var lastError:String="",var clockDelta:Long?=null,
        var historyReady:Boolean=false,var warmupFailures:Int=0,var retryAt:Long=0,var queueDelay:Long=0,
        val pending:MutableMap<String,MutableList<Candle>> = mutableMapOf())
    private data class GroupState(var connection:BinanceSocket?=null,var generation:Long=0,
        var started:Long=0,var lastMessage:Long=0,var failures:Int=0,var retryAt:Long=0)
    private val groups=FeedGroup.entries.associateWith { GroupState() }
    var markets=assets.associateWith { name -> MarketState(Engine(account,realistic=true).apply { selectSymbol(name) }) }
        private set
    private val handler=Handler(Looper.getMainLooper())
    private val warmups=Executors.newFixedThreadPool(3)
    private val restClient=OkHttpClient.Builder().connectTimeout(10,TimeUnit.SECONDS)
        .readTimeout(15,TimeUnit.SECONDS).callTimeout(20,TimeUnit.SECONDS).build()
    @Volatile private var exchangeOffset=0L
    private var clockSyncAt=0L
    private var clockSyncing=false
    private var clockGeneration=0L
    private var clockError:String?=null
    fun exchangeNow():Long=System.currentTimeMillis()+exchangeOffset
    private fun syncClock() {
        if(clockSyncing || !running) return
        clockSyncing=true
        val gen=clockGeneration
        warmups.submit {
            try {
                val start=System.currentTimeMillis()
                val server=restClient.newCall(Request.Builder().url("https://fapi.binance.com/fapi/v1/time").build()).execute().use { r ->
                    check(r.isSuccessful) { "HTTP "+r.code }
                    JSONObject(r.body!!.string()).getLong("serverTime")
                }
                val end=System.currentTimeMillis()
                require(end-start in 0..2000 && server>0) { "Большая задержка синхронизации" }
                val offset=server-(start+(end-start)/2)
                handler.post {
                    if(!running || gen!=clockGeneration) return@post
                    exchangeOffset=offset; clockSyncAt=System.currentTimeMillis(); clockSyncing=false; clockError=null
                }
            } catch(e:Exception) {
                handler.post {
                    if(!running || gen!=clockGeneration) return@post
                    clockSyncing=false; clockSyncAt=System.currentTimeMillis()-270_000
                    clockError=e.message ?: e.javaClass.simpleName
                }
            }
        }
    }
    var running=false
        private set
    var autoEntries=false
        private set
    private val prefs=context.getSharedPreferences("scalper-settings",Context.MODE_PRIVATE)
    var selectedAssets:Set<String> = prefs.getStringSet("tracked-assets",null)?.filter { it in assets }?.toSet()?.takeIf { it.isNotEmpty() }
        ?: setOf(prefs.getString("symbol","BTCUSDT")?.takeIf { it in assets } ?: "BTCUSDT")
        private set
    private var subscribed:List<String> = emptyList()
    val monitoredAssets:List<String> get()=if(running) subscribed else effectiveAssets()
    private fun effectiveAssets()=assets.filter { it in selectedAssets || markets.getValue(it).engine.position!=null }
    fun setTrackedAssets(names:Set<String>) {
        require(names.isNotEmpty() && names.all { it in assets })
        if(names==selectedAssets) return
        selectedAssets=names.toSet()
        prefs.edit().putStringSet("tracked-assets",selectedAssets).apply()
        setEntries(autoEntries)
        if(running) reconnectNow()
    }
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
    fun readyCount(now:Long=exchangeNow())=monitoredAssets.count { name ->
        val m=markets.getValue(name)
        m.latest?.let { now-it.time in 0..3000 }==true && now-m.marketAt in 0..5000 &&
            m.historyReady && m.engine.m1.ready && m.engine.m5.ready && m.engine.mark?.let { now-it.time in 0..5000 }==true
    }
    fun setEntries(enabled:Boolean) {
        autoEntries=enabled && running && storageReady && storageError==null
        markets.forEach { (name,m) -> m.engine.enabled=autoEntries && name in selectedAssets }
    }
    fun connectionStatus(name:String):String {
        val m=markets.getValue(name)
        val now=exchangeNow()
        fun age(t:Long)=if(t>0) ((now-t).coerceAtLeast(0)/1000).toString()+" с" else "—"
        return "Bid/Ask: "+m.bookStatus+" · возраст "+age(m.bookAt)+
            "\nСвечи: "+m.marketStatus+" · возраст "+age(m.marketAt)+
            "\nMark: "+age(m.markAt)+
            (m.clockDelta?.let { "\nЗадержка по времени Binance: "+it+" мс" } ?: "")+
            "\nПоправка часов: "+exchangeOffset+" мс · очередь "+m.queueDelay+" мс"+
            (clockError?.let { " · время: "+it } ?: "")+
            (if(m.lastError.isNotEmpty()) "\nПоследний сбой: "+m.lastError else "")
    }
    private val watchdog=object:Runnable {
        override fun run() {
            if(!running) return
            val local=System.currentTimeMillis()
            val now=exchangeNow()
            if(local-clockSyncAt>300_000) syncClock()
            groups.forEach { (kind,g) ->
                if(g.connection==null && local>=g.retryAt) connectGroup(kind)
                else if(g.connection!=null && local-maxOf(g.started,g.lastMessage)>25_000)
                    failGroup(kind,g.generation,"Нет сообщений WebSocket")
            }
            if(subscribed!=effectiveAssets()) reconnectNow()
            markets.forEach { (name,m) ->
                if(name !in subscribed) return@forEach
                if(m.warmup==null && !m.historyReady && local>=m.retryAt) warmup(name,m)
                if(m.historyReady && m.warmup==null && m.marketAt>0 &&
                    (!m.engine.m1.ready || !m.engine.m5.ready ||
                    m.engine.m1.lastTime+120_000L<now-5_000L || m.engine.m5.lastTime+600_000L<now-5_000L)) {
                    m.historyReady=false
                    m.marketStatus="Восстановление свечей"
                    warmup(name,m)
                }
                if(m.bookAt>0 && now-m.bookAt>5000) m.bookStatus="Устарели котировки"
                if(m.markAt>0 && now-m.markAt>5000) m.marketStatus="Устарел Mark Price"
            }
            handler.postDelayed(this,1000)
        }
    }
    fun start() {
        if(running || !storageReady) return
        running=true
        subscribed=effectiveAssets()
        clockGeneration++; clockSyncAt=0; syncClock()
        groups.values.forEach { it.retryAt=0; it.failures=0 }
        markets.forEach { (name,m) -> m.generation++; m.historyReady=false; m.retryAt=0; if(name in subscribed) warmup(name,m) else { m.bookStatus="Не отслеживается"; m.marketStatus="Не отслеживается" } }
        FeedGroup.entries.forEach { connectGroup(it) }
        handler.post(watchdog)
    }
    fun stop() {
        setEntries(false); running=false; subscribed=emptyList(); clockGeneration++; clockSyncing=false
        handler.removeCallbacksAndMessages(null)
        groups.values.forEach { g -> g.generation++; g.connection?.stop(); g.connection=null; g.retryAt=0 }
        markets.values.forEach { m ->
            m.generation++
            cancelWarmup(m); m.historyReady=false; m.pending.clear()
            m.latest=null; m.liveCandle=null; m.marketAt=0; m.markAt=0; m.bookAt=0
            m.engine.invalidate(); m.status="Остановлено"; m.bookStatus="Остановлено"; m.marketStatus="Остановлено"
        }
    }
    private fun cancelWarmup(m:MarketState) {
        m.warmupToken?.set(true); m.warmup?.cancel(true)
        m.warmup=null; m.warmupToken=null
    }
    private fun connectGroup(kind:FeedGroup) {
        val state=groups.getValue(kind)
        if(!running || state.connection!=null) return
        val gen=++state.generation
        state.started=System.currentTimeMillis(); state.lastMessage=0
        subscribed.forEach { name -> val m=markets.getValue(name); if(kind==FeedGroup.BOOK) m.bookStatus="Подключение" else m.marketStatus="Подключение" }
        val connection=BinanceSocket(BinanceStreams.url(subscribed,kind),
            opened={ handler.post {
                if(running && state.generation==gen) subscribed.forEach { name ->
                    val m=markets.getValue(name)
                    if(kind==FeedGroup.BOOK) m.bookStatus="WS открыт" else m.marketStatus="WS открыт"
                }
            } },
            message={ raw ->
                val arrival=android.os.SystemClock.elapsedRealtime()
                try {
                    val obj=BinanceStreams.payload(raw)
                    if(obj!=null) handler.post {
                        if(running && state.generation==gen) {
                            try { receive(kind,obj,state,arrival) } catch(e:Exception) {
                                val error="Разбор "+kind.name+": "+(e.message ?: e.javaClass.simpleName)
                                subscribed.forEach { markets.getValue(it).lastError=error }
                            }
                        }
                    }
                } catch(e:Exception) { handler.post {
                    if(running && state.generation==gen) subscribed.forEach { markets.getValue(it).lastError="JSON: "+e.message }
                } }
            },
            failed={ why -> handler.post { failGroup(kind,gen,why) } })
        state.connection=connection; connection.start()
    }
    private fun failGroup(kind:FeedGroup,gen:Long,why:String) {
        val state=groups.getValue(kind)
        if(!running || state.generation!=gen || state.connection==null) return
        state.generation++; state.connection?.stop(); state.connection=null
        val delay=RuntimePolicy.reconnectDelay(state.failures,activeCount>0).coerceAtMost(15_000L)
        state.failures=(state.failures+1).coerceAtMost(10)
        state.retryAt=System.currentTimeMillis()+delay
        subscribed.forEach { name ->
            val m=markets.getValue(name)
            m.reconnects++; m.lastError=kind.name+": "+why
            if(kind==FeedGroup.BOOK) { m.latest=null; m.bookAt=0; m.bookStatus="Повтор через "+delay/1000+" с" }
            else {
                m.marketAt=0; m.markAt=0; m.liveCandle=null; m.historyReady=false
                m.engine.clearMark(); cancelWarmup(m); m.pending.clear(); m.retryAt=state.retryAt
                m.marketStatus="Повтор через "+delay/1000+" с"
            }
        }
    }
    fun reconnectNow() {
        if(!running) return
        val next=effectiveAssets()
        FeedGroup.entries.forEach { kind ->
            val g=groups.getValue(kind)
            if(g.connection!=null) failGroup(kind,g.generation,"Ручное переподключение")
            g.retryAt=0; g.failures=0
        }
        subscribed=next
        markets.forEach { (name,m) ->
            cancelWarmup(m); m.historyReady=false; m.retryAt=0; m.latest=null; m.bookAt=0; m.marketAt=0; m.markAt=0; m.engine.clearMark()
            if(name in subscribed) warmup(name,m) else { m.bookStatus="Не отслеживается"; m.marketStatus="Не отслеживается" }
        }
        FeedGroup.entries.forEach { connectGroup(it) }
    }
    private fun warmup(name:String,m:MarketState) {
        if(!running || name !in subscribed || m.warmup!=null) return
        val gen=m.generation
        val token=AtomicBoolean(false)
        m.warmupToken=token
        m.pending.clear()
        m.warmup=warmups.submit {
            try {
                val rows=listOf("1m","5m").associateWith { interval ->
                    check(!token.get() && !Thread.currentThread().isInterrupted)
                    val url="https://fapi.binance.com/fapi/v1/klines?symbol="+name+"&interval="+interval+"&limit=250"
                    restClient.newCall(Request.Builder().url(url).build()).execute().use { res ->
                        check(res.isSuccessful) { "HTTP "+res.code+" "+(res.body?.string()?.take(180) ?: "") }
                        val arr=JSONArray(res.body!!.string())
                        val now=exchangeNow()
                        (0 until arr.length()).map { arr.getJSONArray(it) }.filter { it.getLong(6)<now }
                            .map { Candle(it.getLong(0),it.getDouble(4),it.getDouble(5),it.getDouble(1),it.getDouble(2),it.getDouble(3)) }
                    }
                }
                handler.post {
                    if(!running || m.generation!=gen || token.get()) return@post
                    m.warmup=null; m.warmupToken=null
                    m.engine.reloadCandles()
                    rows.forEach { (interval,bars) ->
                        bars.forEach { m.engine.candle(interval,it,false) }
                        m.pending[interval].orEmpty().sortedBy { it.time }.forEach { m.engine.candle(interval,it,true) }
                    }
                    m.pending.clear()
                    m.historyReady=m.engine.m1.ready && m.engine.m5.ready
                    m.warmupFailures=0; m.retryAt=System.currentTimeMillis()+3000
                    if(!m.historyReady) m.lastError="REST: недостаточно непрерывных свечей"
                }
            } catch(e:Exception) {
                handler.post {
                    if(!running || m.generation!=gen || token.get()) return@post
                    m.warmup=null; m.warmupToken=null
                    m.lastError="REST: "+(e.message ?: "ошибка")
                    m.retryAt=System.currentTimeMillis()+RuntimePolicy.reconnectDelay(m.warmupFailures,m.engine.position!=null)
                    m.warmupFailures=(m.warmupFailures+1).coerceAtMost(10)
                }
            }
        }
    }
    private fun receive(kind:FeedGroup,obj:JSONObject,state:GroupState,arrival:Long) {
        val name=obj.optString("s")
        if(name !in subscribed) return
        val m=markets[name] ?: return
        val local=System.currentTimeMillis()
        val now=exchangeNow()
        val queueAge=(android.os.SystemClock.elapsedRealtime()-arrival).coerceAtLeast(0)
        m.queueDelay=queueAge
        state.lastMessage=local-queueAge
        if(local-state.started>30_000) state.failures=0
        if(kind==FeedGroup.BOOK) {
            val q=Quote(obj.getDouble("b"),obj.getDouble("a"),obj.optLong("E",0L))
            if(!q.valid || q.time<=0) return
            m.bookAt=now-queueAge; m.clockDelta=now-q.time
            if(now-q.time !in 0..3000) { m.bookStatus="Время котировки не совпадает"; return }
            if(q.time<(m.latest?.time ?: 0L)) return
            m.latest=q; m.quotes++; m.bookStatus="LIVE"
            if(storageReady && (m.engine.position!=null || m.historyReady && now-m.marketAt in 0..5000)) safeQuote(name,m,q,now)
        } else if(obj.optString("e")=="markPriceUpdate") {
            val tick=MarkTick(obj.getDouble("p"),obj.getDouble("r"),obj.getLong("T"),obj.getLong("E"))
            if(!tick.valid || now-tick.time !in 0..5000) return
            try {
                m.engine.markTick(tick,now); m.markAt=now
                val q=m.latest
                if(q!=null && now-q.time in 0..3000 && m.engine.position?.liquidated(tick.price)==true) safeQuote(name,m,q,now)
            } catch(e:Exception) { storageError="Funding: "+(e.message ?: e.javaClass.simpleName); setEntries(false) }
        } else if(obj.optString("e")=="kline") {
            val k=obj.getJSONObject("k")
            val candle=Candle(k.getLong("t"),k.getDouble("c"),k.getDouble("v"),k.getDouble("o"),k.getDouble("h"),k.getDouble("l"))
            val interval=k.getString("i")
            if(!candle.valid || interval !in listOf("1m","5m")) return
            m.marketAt=now-queueAge; m.marketStatus="LIVE"
            val closed=k.getBoolean("x")
            if(closed) {
                if(m.warmup!=null) {
                    val pending=m.pending.getOrPut(interval) { mutableListOf() }
                    pending.add(candle); if(pending.size>300) pending.removeAt(0)
                } else if(m.historyReady) m.engine.candle(interval,candle,true)
            }
            if(interval=="1m") m.liveCandle=if(closed) null else candle
        }
    }
    private fun safeQuote(name:String,m:MarketState,q:Quote,now:Long) {
        try { processQuote(name,m,q,now) }
        catch(e:Exception) {
            val msg="Ошибка записи SQLite: "+(e.message ?: e.javaClass.simpleName)
            if(storageError!=msg) events.publish(TradeEvent(EventKind.ERROR,name,now,"Ошибка торгового ядра",msg))
            storageError=msg; setEntries(false)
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
}
