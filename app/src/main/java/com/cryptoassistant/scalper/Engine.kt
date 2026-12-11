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
    var peakNet: Double = Double.NEGATIVE_INFINITY) {
    val nominal get() = entry * quantity
    fun net(exit: Double): Double = side.sign * (exit - entry) * quantity -
        settings.fee * (entry + exit) * quantity
    fun netRate(exit: Double) = net(exit) / nominal
    fun stopPrice(): Double = entry * (side.sign + settings.fee + stopNet) / (side.sign - settings.fee)
    fun targetPrice(): Double = entry * (side.sign + settings.fee + settings.target) / (side.sign - settings.fee)
    fun update(exit: Double): String? {
        val rate = netRate(exit)
        if (rate <= stopNet) return "SL"
        if (rate >= settings.target) return "TP"
        peakNet = max(peakNet, rate)
        if (peakNet >= settings.activation) stopNet = max(stopNet, max(0.0, peakNet - settings.trailGap))
        return null
    }
}
data class Trade(val side: Side, val entry: Double, val exit: Double, val net: Double, val fee: Double, val reason: String, val symbol: String = "BTCUSDT")
data class Averages(val fast: Double, val mid: Double, val slow: Double, val previousMid: Double)

class Series(private val interval: Long) {
    private val bars = mutableListOf<Candle>()
    val lastTime get() = bars.lastOrNull()?.time ?: 0L
    fun clear() = bars.clear()
    fun chartPoints(live: Candle? = null, limit: Int = 60): List<ChartPoint> {
        val all = bars.toMutableList()
        if (live != null && live.valid && all.isNotEmpty() && live.time == lastTime + interval) all.add(live)
        if (all.isEmpty()) return emptyList()
        var f = all.first().close; var m = f; var sl = f
        return all.map { c ->
            f += 2.0/10*(c.close-f); m += 2.0/22*(c.close-m); sl += 2.0/51*(c.close-sl)
            ChartPoint(c,f,m,sl)
        }.takeLast(limit.coerceAtLeast(1))
    }
    fun add(c: Candle): Boolean {
        if (!c.valid) return false
        if (bars.isNotEmpty() && c.time <= lastTime) return false
        if (bars.isNotEmpty() && c.time != lastTime + interval) bars.clear()
        bars.add(c)
        if (bars.size > 300) bars.removeAt(0)
        return true
    }
    private fun ema(period: Int, end: Int): Double {
        val a = 2.0 / (period + 1)
        var v = bars.first().close
        for (i in 1 until end) v += a * (bars[i].close - v)
        return v
    }
    fun averages(): Averages? = if (bars.size < 100) null else
        Averages(ema(9,bars.size),ema(21,bars.size),ema(50,bars.size),ema(21,bars.size-1))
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

// All engines and the shared account are confined to one event thread.
class VirtualAccount(initialBalance: Double = 100.0) {
    init { require(initialBalance.isFinite() && initialBalance >= 0) }
    var balance = initialBalance
        private set
    private val reservations = mutableMapOf<String,Double>()
    private val ledger = mutableListOf<Trade>()
    val history: List<Trade> get() = ledger
    val reserved: Double get() = reservations.values.sum()
    val available: Double get() = (balance-reserved).coerceAtLeast(0.0)
    fun reserve(symbol: String, margin: Double): Boolean {
        if (!margin.isFinite() || margin <= 0 || margin > available || symbol in reservations) return false
        reservations[symbol] = margin
        return true
    }
    fun settle(trade: Trade) {
        check(trade.symbol in reservations)
        reservations.remove(trade.symbol)
        ledger.add(trade)
        balance += trade.net
    }
}

class Engine(private val account: VirtualAccount = VirtualAccount()) {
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
    fun invalidate() { m1.clear(); m5.clear(); candidate = 0L }
    fun candle(interval: String, c: Candle, live: Boolean) {
        val series = if (interval == "1m") m1 else if (interval == "5m") m5 else return
        if (series.add(c) && live && interval == "1m") candidate = c.time
    }
    fun signal(): Side? {
        val d = m1.direction() ?: return null
        return d.takeIf { m5.direction() == d && m1.volumeOk() }
    }
    fun quote(q: Quote, now: Long) {
        if (!q.valid || now-q.time !in 0..3000) return
        val p = position
        if (p != null) {
            val exit = q.exit(p.side)
            val reason = p.update(exit)
            if (reason != null) {
                val net = p.net(exit)
                account.settle(Trade(p.side,p.entry,exit,net,p.settings.fee*(p.entry+exit)*p.quantity,reason,symbol))
                position = null
                usedBar = candidate
            }
            return
        }
        if (!enabled || candidate == 0L || candidate == usedBar || now-(candidate+60_000) !in 0..60_000) return
        if (now-(m5.lastTime+300_000) !in 0..360_000) return
        if ((q.ask-q.bid)/q.ask > settings.maxSpread || account.available < settings.margin) return
        val side = signal() ?: return
        val entry = q.entry(side)
        if (!account.reserve(symbol,settings.margin)) return
        position = Position(side,entry,settings.margin*settings.leverage/entry,settings,now)
        usedBar = candidate
    }
}
