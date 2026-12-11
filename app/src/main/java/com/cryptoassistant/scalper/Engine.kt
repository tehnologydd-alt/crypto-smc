package com.cryptoassistant.scalper

import kotlin.math.*

enum class Side(val sign: Int) { LONG(1), SHORT(-1) }
data class Candle(val time: Long, val close: Double, val volume: Double,
    val open: Double = close, val high: Double = close, val low: Double = close) {
    val valid get() = listOf(open,high,low,close,volume).all { it.isFinite() } &&
        low > 0 && high >= max(open,close) && low <= min(open,close) && volume >= 0
}
data class ChartPoint(val candle: Candle, val fast: Double, val mid: Double, val slow: Double)
data class Quote(val bid: Double, val ask: Double, val time: Long) {
    val valid get() = bid.isFinite() && ask.isFinite() && bid > 0 && ask >= bid
    fun entry(side: Side) = if (side == Side.LONG) ask else bid
    fun exit(side: Side) = if (side == Side.LONG) bid else ask
}
data class Settings(val margin: Double = 10.0, val leverage: Int = 5,
    val fee: Double = 0.0005, val target: Double = 0.0035,
    val initialLoss: Double = 0.0025, val activation: Double = 0.001,
    val trailGap: Double = 0.001, val maxSpread: Double = 0.0003) {
    init {
        require(margin.isFinite() && margin > 0 && leverage in 1..20)
        require(fee in 0.0..0.01 && target in 0.0..0.1 && target > activation)
        require(initialLoss in 0.000001..0.1 && activation > 0 && trailGap > 0 && trailGap <= activation)
        require(initialLoss > fee * 2 + maxSpread)
        require(maxSpread in 0.000001..0.01)
    }
}
data class Position(val side: Side, val entry: Double, val quantity: Double,
    val settings: Settings, val openedAt: Long, var stopNet: Double = -settings.initialLoss,
    var peakNet: Double = Double.NEGATIVE_INFINITY,
    val slippage:Double=0.0,val maintenanceRate:Double=0.0,val entrySlippage:Double=0.0,
    var funding:Double=0.0,var nextFunding:Long=0L,var fundingIncomplete:Boolean=false) {
    val nominal get() = entry * quantity
    fun exitFill(quote:Double)=ExecutionModel.exit(side,quote,slippage)
    fun netFilled(fill:Double):Double = side.sign*(fill-entry)*quantity-settings.fee*(entry+fill)*quantity+funding
    fun net(exit:Double)=netFilled(exitFill(exit))
    fun netRate(exit:Double)=net(exit)/nominal
    private fun priceFor(rate:Double)=entry*(side.sign+settings.fee+rate-funding/nominal)/(side.sign-settings.fee)/(1-side.sign*slippage)
    fun stopPrice():Double=priceFor(stopNet)
    fun targetPrice():Double=priceFor(settings.target)
    fun liquidationPrice():Double? {
        if(maintenanceRate<=0) return null
        val value=(side.sign*entry-settings.margin/quantity+settings.fee*entry-funding/quantity)/
            (side.sign-maintenanceRate-settings.fee)
        return value.takeIf { it.isFinite() && it>0 }
    }
    fun liquidated(mark:Double):Boolean {
        if(maintenanceRate<=0) return false
        val equity=settings.margin+side.sign*(mark-entry)*quantity-settings.fee*entry*quantity+funding
        return equity <= mark*quantity*(maintenanceRate+settings.fee)
    }
    fun update(exit: Double): String? {
        val rate = netRate(exit)
        if (rate <= stopNet) return "SL"
        if (rate >= settings.target) return "TP"
        peakNet = max(peakNet, rate)
        if (peakNet >= settings.activation) stopNet = max(stopNet, max(0.0, peakNet - settings.trailGap))
        return null
    }
}
data class Trade(val side: Side, val entry: Double, val exit: Double, val net: Double, val fee: Double, val reason: String, val symbol: String = "BTCUSDT", val openedAt: Long = 0, val closedAt: Long = 0, val funding:Double=0.0,val slippageCost:Double=0.0,val liquidationAdjustment:Double=0.0,val fundingIncomplete:Boolean=false)
data class Averages(val fast: Double, val mid: Double, val slow: Double, val previousMid: Double)

class Series(private val interval: Long) {
    private val bars = mutableListOf<Candle>()
    val lastTime get() = bars.lastOrNull()?.time ?: 0L
    private var closedChart:List<ChartPoint>?=null
    private var cachedAverages:Averages?=null
    private fun invalidateCache() { closedChart=null; cachedAverages=null }
    fun clear() { bars.clear(); invalidateCache() }
    val ready get()=bars.size>=100
    fun recent(limit:Int):List<Candle> = bars.takeLast(limit)
    fun chartPoints(live: Candle? = null, limit: Int = 60): List<ChartPoint> {
        if(bars.isEmpty()) return emptyList()
        val closed=closedChart ?: run {
            var f=bars.first().close; var m=f; var sl=f
            bars.map { c ->
                f+=2.0/10*(c.close-f); m+=2.0/22*(c.close-m); sl+=2.0/51*(c.close-sl)
                ChartPoint(c,f,m,sl)
            }.also { closedChart=it }
        }
        val n=limit.coerceAtLeast(1)
        if(live!=null && live.valid && live.time==lastTime+interval) {
            val last=closed.last()
            return closed.takeLast(n-1)+ChartPoint(live,last.fast+2.0/10*(live.close-last.fast),
                last.mid+2.0/22*(live.close-last.mid),last.slow+2.0/51*(live.close-last.slow))
        }
        return closed.takeLast(n)
    }
    fun add(c: Candle): Boolean {
        if (!c.valid) return false
        if (bars.isNotEmpty() && c.time <= lastTime) return false
        if (bars.isNotEmpty() && c.time != lastTime + interval) bars.clear()
        bars.add(c)
        if (bars.size > 300) bars.removeAt(0)
        invalidateCache()
        return true
    }
    fun averages():Averages? {
        if(!ready) return null
        return cachedAverages ?: chartPoints(limit=2).let { points ->
            val last=points.last()
            Averages(last.fast,last.mid,last.slow,points.first().mid).also { cachedAverages=it }
        }
    }
    fun direction(): Side? {
        val a = averages() ?: return null
        if (abs(a.fast-a.slow)/a.slow < 0.0003) return null
        return when {
            a.fast > a.mid && a.mid > a.slow && a.mid > a.previousMid -> Side.LONG
            a.fast < a.mid && a.mid < a.slow && a.mid < a.previousMid -> Side.SHORT
            else -> null
        }
    }
    fun volumeOk(): Boolean = bars.size >= 21 &&
        bars.last().volume >= bars.takeLast(21).dropLast(1).map { it.volume }.average()
}

data class SavedPosition(val symbol: String, val position: Position, val usedBar: Long)
data class CashFlow(val amount: Double,val time: Long)
data class LedgerSnapshot(val balance: Double, val trades: List<Trade>, val positions: List<SavedPosition>, val usedBars: Map<String,Long>, val cashFlows: List<CashFlow> = emptyList())
interface LedgerStore {
    fun load(): LedgerSnapshot
    fun open(saved: SavedPosition)
    fun trail(saved: SavedPosition)
    fun close(trade: Trade, balance: Double, usedBar: Long)
    fun cashFlow(flow: CashFlow,balance: Double) { error("Cash flow storage not implemented") }
}

// All engines and the shared account are confined to one event thread.
class VirtualAccount(initialBalance: Double = 100.0) {
    init { require(initialBalance.isFinite() && initialBalance >= 0) }
    var balance = initialBalance
        private set
    private val reservations = mutableMapOf<String,Double>()
    private val ledger = mutableListOf<Trade>()
    private val flows=mutableListOf<CashFlow>()
    val cashFlows: List<CashFlow> get()=flows
    var netFunding:Double=0.0
        private set
    private var store: LedgerStore? = null
    private var restored: Map<String,SavedPosition> = emptyMap()
    private var bars: Map<String,Long> = emptyMap()
    fun attach(storage: LedgerStore, symbols: Set<String>) {
        check(store == null && reservations.isEmpty() && ledger.isEmpty())
        val snapshot=storage.load()
        require(snapshot.balance.isFinite())
        require(snapshot.positions.map { it.symbol }.distinct().size == snapshot.positions.size)
        require(snapshot.positions.all { it.symbol in symbols && it.position.entry.isFinite() &&
            it.position.entry>0 && it.position.quantity.isFinite() && it.position.quantity>0 &&
            it.position.stopNet.isFinite() && it.position.stopNet >= -it.position.settings.initialLoss &&
            it.position.stopNet < it.position.settings.target })
        balance=snapshot.balance
        ledger.addAll(snapshot.trades)
        require(snapshot.cashFlows.all { it.amount.isFinite() && it.amount!=0.0 })
        flows.addAll(snapshot.cashFlows)
        netFunding=flows.sumOf { it.amount }
        restored=snapshot.positions.associateBy { it.symbol }
        bars=snapshot.usedBars
        restored.forEach { (symbol,saved) -> reservations[symbol]=saved.position.settings.margin }
        store=storage
    }
    fun restoredPosition(symbol: String): SavedPosition? = restored[symbol]
    fun restoredBar(symbol: String): Long = bars[symbol] ?: 0L
    fun openPosition(saved: SavedPosition): Boolean {
        val margin=saved.position.settings.margin
        if (!margin.isFinite() || margin<=0 || margin>available || saved.symbol in reservations) return false
        store?.open(saved)
        reservations[saved.symbol]=margin
        return true
    }
    fun saveTrail(saved: SavedPosition) { store?.trail(saved) }
    val history: List<Trade> get() = ledger
    val reserved: Double get() = reservations.values.sum()
    val available: Double get() = (balance-reserved).coerceAtLeast(0.0)
    fun adjustFunds(amount:Double,time:Long): Boolean {
        if(!amount.isFinite() || amount==0.0 || time<=0 || (amount<0 && -amount>available)) return false
        val next=balance+amount
        if(!next.isFinite()) return false
        val flow=CashFlow(amount,time)
        store?.cashFlow(flow,next)
        flows.add(flow)
        netFunding+=amount
        balance=next
        return true
    }
    fun reserve(symbol: String, margin: Double): Boolean {
        if (!margin.isFinite() || margin <= 0 || margin > available || symbol in reservations) return false
        reservations[symbol] = margin
        return true
    }
    fun settle(trade: Trade, usedBar: Long = 0) {
        check(trade.symbol in reservations)
        val next=balance+trade.net
        check(next.isFinite())
        store?.close(trade,next,usedBar)
        reservations.remove(trade.symbol)
        ledger.add(trade)
        balance += trade.net
    }
}

class Engine(private val account: VirtualAccount = VirtualAccount(),private val realistic:Boolean=false) {
    var mark:MarkTick?=null
        private set
    val m1 = Series(60_000)
    val m5 = Series(300_000)
    var settings = Settings()
    val balance: Double get() = account.balance
    var position: Position? = null
        private set
    val history: List<Trade> get() = account.history
    var enabled = false
    var symbol = "BTCUSDT"
        private set
    fun selectSymbol(value: String) {
        require(position == null)
        if (symbol == value) return
        enabled = false
        symbol = value
        usedBar = 0L
        invalidate()
    }
    private var usedBar = 0L
    private var candidate = 0L
    var lastDecision:EntryDecision?=null
        private set
    private var cachedAssessment:SignalAssessment?=null
    private var assessmentKey:Triple<Long,Long,Settings>?=null
    fun restore() {
        check(position==null)
        val saved=account.restoredPosition(symbol)
        position=saved?.position?.copy()
        usedBar=max(account.restoredBar(symbol),saved?.usedBar ?: 0L)
    }
    fun reloadCandles() { m1.clear(); m5.clear(); candidate=0L; assessmentKey=null; lastDecision=null }
    fun clearMark() { mark=null }
    fun invalidate() { reloadCandles(); clearMark() }
    fun candle(interval: String, c: Candle, live: Boolean) {
        val series = if (interval == "1m") m1 else if (interval == "5m") m5 else return
        if (series.add(c) && live && interval == "1m") candidate = c.time
    }
    fun assessment():SignalAssessment {
        val key=Triple(m1.lastTime,m5.lastTime,settings)
        if(key!=assessmentKey || cachedAssessment==null) {
            cachedAssessment=SignalQuality.assess(m1,m5,settings)
            assessmentKey=key
        }
        return cachedAssessment!!
    }
    fun signal(): Side?=assessment().let { if(it.reason==SignalReason.READY) it.side else null }
    private fun decision(reason:SignalReason,side:Side?=null) { lastDecision=EntryDecision(candidate,reason,side) }
    fun markTick(t:MarkTick,now:Long) {
        if(!t.valid || now-t.time !in 0..5000 || t.time< (mark?.time ?: 0L)) return
        val previous=mark
        val p=position
        if(p!=null && p.maintenanceRate>0 && p.nextFunding!=t.nextFunding) {
            val next=p.copy()
            if(p.nextFunding>0 && p.nextFunding<=t.time && p.openedAt<p.nextFunding) {
                if(previous!=null && previous.nextFunding==p.nextFunding && p.nextFunding-previous.time in 0..5000 &&
                    t.time-p.nextFunding in 0..5000) {
                    next.funding+=ExecutionModel.funding(p.side,p.quantity,t.price,previous.rate)
                } else next.fundingIncomplete=true
            }
            next.nextFunding=t.nextFunding
            account.saveTrail(SavedPosition(symbol,next,usedBar))
            position=next
        }
        mark=t
    }
    fun quote(q: Quote, now: Long) {
        if (!q.valid || now-q.time !in 0..3000) return
        val p = position
        if (p != null) {
            val exit = q.exit(p.side)
            val updated=p.copy()
            val freshMark=mark?.takeIf { now-it.time in 0..5000 }
            val reason=if(freshMark!=null && p.liquidated(freshMark.price)) "LIQUIDATION" else updated.update(exit)
            if (reason != null) {
                val fill=p.exitFill(exit)
                val rawNet=p.netFilled(fill)
                val net=if(reason=="LIQUIDATION") -p.settings.margin else if(p.maintenanceRate>0) max(-p.settings.margin,rawNet) else rawNet
                val closedBar=maxOf(usedBar,candidate,(now/60_000L)*60_000L-60_000L)
                val uncertain=p.fundingIncomplete || (p.nextFunding>0 && p.nextFunding<=now)
                account.settle(Trade(p.side,p.entry,fill,net,p.settings.fee*(p.entry+fill)*p.quantity,
                    reason,symbol,p.openedAt,now,p.funding,p.entrySlippage+abs(fill-exit)*p.quantity,net-rawNet,uncertain),closedBar)
                position = null
                usedBar = closedBar
            } else if(updated.stopNet!=p.stopNet || updated.peakNet!=p.peakNet) {
                account.saveTrail(SavedPosition(symbol,updated,usedBar))
                position=updated
            }
            return
        }
        if(!enabled || candidate==0L || candidate<=usedBar) return
        if(candidate+60_000 != (now/60_000)*60_000) return
        if(m5.lastTime+300_000 != (now/300_000)*300_000) {
            decision(SignalReason.STALE); return
        }
        val assessment=assessment()
        val side=assessment.side
        if(assessment.reason!=SignalReason.READY || side==null) { decision(assessment.reason,side); return }
        if((q.ask-q.bid)/q.ask>settings.maxSpread) { decision(SignalReason.SPREAD,side); return }
        val rawEntry=q.entry(side)
        val tick=mark?.takeIf { now-it.time in 0..5000 && it.nextFunding>now }
        if(realistic && tick==null) { decision(SignalReason.MARK,side); return }
        val slip=if(realistic) ExecutionModel.SLIPPAGE else 0.0
        val entry=ExecutionModel.entry(side,rawEntry,slip)
        val close=m1.recent(1).last().close
        // Do not chase a quote that has moved far from the confirmed signal.
        if(abs(entry-close)/close>min(0.0015,settings.target/2)) { decision(SignalReason.QUOTE_DRIFT,side); return }
        if(account.available<settings.margin) { decision(SignalReason.MARGIN,side); return }
        val quantity=settings.margin*settings.leverage/entry
        val next=Position(side,entry,quantity,settings,now,slippage=slip,
            maintenanceRate=if(realistic) ExecutionModel.MAINTENANCE else 0.0,
            entrySlippage=abs(entry-rawEntry)*quantity,nextFunding=if(realistic) tick!!.nextFunding else 0L)
        if(next.netRate(q.exit(side))<=next.stopNet) { decision(SignalReason.COST,side); return }
        if(!account.openPosition(SavedPosition(symbol,next,candidate))) { decision(SignalReason.MARGIN,side); return }
        position=next
        usedBar=candidate
        decision(SignalReason.ENTERED,side)
    }
}
