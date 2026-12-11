package com.cryptoassistant.scalper

import org.junit.Assert.*
import org.junit.Test

class EngineTest {
    @Test fun feesAndPricesForBothSides() {
        for (side in Side.entries) {
            val p = Position(side,100.0,0.5,Settings(),0)
            assertEquals(-0.001,p.netRate(100.0),1e-10)
            assertEquals(p.stopNet,p.netRate(p.stopPrice()),1e-10)
            assertEquals(p.settings.target,p.netRate(p.targetPrice()),1e-10)
        }
    }
    @Test fun stopNeverMovesBackward() {
        val p = Position(Side.LONG,100.0,1.0,Settings(),0)
        fun price(rate: Double) = p.entry*(1+p.settings.fee+rate)/(1-p.settings.fee)
        assertNull(p.update(price(0.0011)))
        val first = p.stopNet
        assertTrue(first >= 0)
        assertNull(p.update(price(0.0025)))
        val second = p.stopNet
        assertTrue(second > first)
        assertNull(p.update(price(0.002)))
        assertEquals(second,p.stopNet,1e-10)
        assertEquals("SL",p.update(price(0.001)))
    }
    @Test fun shortTakeProfit() {
        val p=Position(Side.SHORT,100.0,1.0,Settings(),0)
        assertEquals("TP",p.update(99.5))
    }
    @Test fun missingCandleInvalidatesWarmup() {
        val s=Series(60_000)
        for(i in 1..120) s.add(Candle(i*60_000L,100.0+i,1.0))
        assertNotNull(s.averages())
        assertFalse(s.add(Candle(120*60_000L,200.0,1.0)))
        s.add(Candle(122*60_000L,220.0,1.0))
        assertNull(s.averages())
    }
    @Test fun liveChartDoesNotChangeClosedSignal() {
        val s=Series(60_000)
        for(i in 1..120) s.add(Candle(i*60_000L,100.0+i,1.0))
        val before=s.averages()
        val chart=s.chartPoints(Candle(121*60_000L,225.0,2.0,220.0,226.0,219.0))
        assertEquals(60,chart.size)
        assertEquals(225.0,chart.last().candle.close,1e-10)
        assertEquals(before,s.averages())
        assertEquals(120*60_000L,s.lastTime)
        assertEquals(before!!.fast,s.chartPoints().last().fast,1e-10)
    }
    @Test fun malformedOhlcIsRejected() {
        val s=Series(60_000)
        assertFalse(s.add(Candle(60_000,100.0,1.0,99.0,98.0,97.0)))
        assertTrue(s.chartPoints().isEmpty())
    }
    @Test fun sharedMarginCannotBeReservedTwice() {
        val a=VirtualAccount(100.0)
        assertTrue(a.reserve("BTCUSDT",60.0))
        assertFalse(a.reserve("BTCUSDT",10.0))
        assertFalse(a.reserve("ETHUSDT",50.0))
        assertTrue(a.reserve("ETHUSDT",40.0))
        assertEquals(0.0,a.available,1e-10)
        a.settle(Trade(Side.LONG,100.0,101.0,2.0,0.1,"TP","BTCUSDT"))
        assertEquals(102.0,a.balance,1e-10)
        assertEquals(40.0,a.reserved,1e-10)
        assertEquals(62.0,a.available,1e-10)
        assertEquals("BTCUSDT",a.history.single().symbol)
    }
    @Test fun simultaneousEnginesUseOneAccount() {
        val a=VirtualAccount(15.0)
        val btc=Engine(a)
        val eth=Engine(a).apply { selectSymbol("ETHUSDT") }
        val now=36_000_000L
        for(e in listOf(btc,eth)) {
            e.enabled=true
            for(i in 1..120) e.candle("1m",Candle(now-(121-i)*60_000L,100.0+i,1.0),i==120)
            for(i in 1..120) e.candle("5m",Candle(now-(121-i)*300_000L,100.0+i,1.0),false)
        }
        btc.quote(Quote(220.0,220.01,now),now)
        eth.quote(Quote(220.0,220.01,now),now)
        assertNotNull(btc.position)
        assertNull(eth.position)
        assertEquals(10.0,a.reserved,1e-10)
        btc.enabled=false
        btc.quote(Quote(222.0,222.01,now+1),now+1)
        assertNull(btc.position)
        assertEquals(0.0,a.reserved,1e-10)
        assertEquals(1,eth.history.size)
        eth.quote(Quote(220.0,220.01,now+2),now+2)
        assertNotNull(eth.position)
    }
    private class MemoryLedger(var snapshot: LedgerSnapshot): LedgerStore {
        var failClose=false
        override fun load()=snapshot
        override fun open(saved: SavedPosition) {
            snapshot=snapshot.copy(positions=snapshot.positions+saved,usedBars=snapshot.usedBars+(saved.symbol to saved.usedBar))
        }
        override fun trail(saved: SavedPosition) {
            snapshot=snapshot.copy(positions=snapshot.positions.map { if(it.symbol==saved.symbol) saved else it })
        }
        override fun close(trade: Trade,balance: Double,usedBar: Long) {
            check(!failClose)
            snapshot=snapshot.copy(balance=balance,trades=snapshot.trades+trade,
                positions=snapshot.positions.filterNot { it.symbol==trade.symbol },
                usedBars=snapshot.usedBars+(trade.symbol to usedBar))
        }
    }
    @Test fun restoreStopAndSettleExactlyOnce() {
        val p=Position(Side.LONG,100.0,0.5,Settings(),60_000L,0.001,0.002)
        val store=MemoryLedger(LedgerSnapshot(100.0,emptyList(),listOf(SavedPosition("BTCUSDT",p,60_000)),mapOf("BTCUSDT" to 60_000L)))
        fun restoredPair(): Pair<VirtualAccount,Engine> {
            val a=VirtualAccount().apply { attach(store,setOf("BTCUSDT")) }
            return a to Engine(a).also { it.restore() }
        }
        val (a,e)=restoredPair()
        assertEquals(10.0,a.reserved,1e-10)
        assertEquals(0.001,e.position!!.stopNet,1e-10)
        val now=180_000L
        e.quote(Quote(100.4,100.41,now),now)
        assertTrue(e.position!!.stopNet>0.001)
        val (a2,e2)=restoredPair()
        assertEquals(e.position!!.stopNet,e2.position!!.stopNet,1e-10)
        store.failClose=true
        try { e2.quote(Quote(100.1,100.11,now+1),now+1); fail("Expected storage failure") } catch (_: IllegalStateException) {}
        assertNotNull(e2.position)
        assertEquals(100.0,a2.balance,1e-10)
        store.failClose=false
        e2.quote(Quote(100.1,100.11,now+2),now+2)
        assertNull(e2.position)
        val (a3,e3)=restoredPair()
        assertNull(e3.position)
        assertEquals(0.0,a3.reserved,1e-10)
        assertEquals(1,a3.history.size)
        assertEquals(a2.balance,a3.balance,1e-10)
        e3.quote(Quote(100.1,100.11,now+3),now+3)
        assertEquals(1,a3.history.size)
    }
    @Test fun staleQuoteCannotOpen() {
        val e=Engine()
        e.enabled=true
        e.quote(Quote(99.0,100.0,0),10_000)
        assertNull(e.position)
    }
}
