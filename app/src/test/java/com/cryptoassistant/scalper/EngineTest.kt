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
            for(i in 1..120) e.candle("1m",qualityBar(now-(121-i)*60_000L,i,Side.LONG),i==120)
            for(i in 1..120) e.candle("5m",qualityBar(now-(121-i)*300_000L,i,Side.LONG),false)
        }
        btc.quote(Quote(104.8,104.81,now),now)
        eth.quote(Quote(104.8,104.81,now),now)
        assertNotNull(btc.position)
        assertNull(eth.position)
        assertEquals(10.0,a.reserved,1e-10)
        btc.enabled=false
        btc.quote(Quote(106.0,106.01,now+1),now+1)
        assertNull(btc.position)
        assertEquals(0.0,a.reserved,1e-10)
        assertEquals(1,eth.history.size)
        eth.quote(Quote(104.8,104.81,now+2),now+2)
        assertNotNull(eth.position)
    }
    private class MemoryLedger(var snapshot: LedgerSnapshot): LedgerStore {
        var failClose=false
        override fun load()=snapshot
        override fun cashFlow(flow: CashFlow,balance: Double) {
            snapshot=snapshot.copy(balance=balance,cashFlows=snapshot.cashFlows+flow)
        }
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
    @Test fun fundingDoesNotAlterTradeHistoryAndProtectsMargin() {
        val p=Position(Side.LONG,100.0,0.5,Settings(),60_000L)
        val trade=Trade(Side.SHORT,100.0,99.0,2.0,0.1,"TP","ETHUSDT")
        val store=MemoryLedger(LedgerSnapshot(102.0,listOf(trade),
            listOf(SavedPosition("BTCUSDT",p,60_000)),mapOf("BTCUSDT" to 60_000L)))
        val a=VirtualAccount().apply { attach(store,setOf("BTCUSDT","ETHUSDT")) }
        assertTrue(a.adjustFunds(50.0,1000L))
        assertEquals(152.0,a.balance,1e-10)
        assertFalse(a.adjustFunds(-143.0,2000L))
        assertTrue(a.adjustFunds(-142.0,2000L))
        assertFalse(a.adjustFunds(-0.01,3000L))
        assertFalse(a.adjustFunds(Double.NaN,3000L))
        assertEquals(10.0,a.balance,1e-10)
        assertEquals(10.0,a.reserved,1e-10)
        assertEquals(0.0,a.available,1e-10)
        assertEquals(listOf(trade),a.history)
        val restored=VirtualAccount().apply { attach(store,setOf("BTCUSDT","ETHUSDT")) }
        assertEquals(a.balance,restored.balance,1e-10)
        assertEquals(-92.0,restored.netFunding,1e-10)
        assertEquals(2,restored.cashFlows.size)
        assertEquals(100.0,restored.balance-restored.history.sumOf { it.net }-restored.netFunding,1e-10)
    }
    @Test fun failedFundingDoesNotChangeBalance() {
        val original=LedgerSnapshot(100.0,emptyList(),emptyList(),emptyMap())
        val store=object:LedgerStore {
            override fun load()=original
            override fun open(saved:SavedPosition)=Unit
            override fun trail(saved:SavedPosition)=Unit
            override fun close(trade:Trade,balance:Double,usedBar:Long)=Unit
            override fun cashFlow(flow:CashFlow,balance:Double) { error("write failed") }
        }
        val a=VirtualAccount().apply { attach(store,emptySet()) }
        try { a.adjustFunds(20.0,1000L); fail("Expected failure") } catch(_:IllegalStateException) {}
        assertEquals(100.0,a.balance,1e-10)
        assertTrue(a.cashFlows.isEmpty())
    }
    @Test fun backupRoundTripKeepsSettingsAndTrailingState() {
        val settings=Settings(margin=12.0,leverage=3)
        val position=Position(Side.SHORT,100.0,0.36,settings,60_000L,0.001,0.002)
        val trade=Trade(Side.LONG,100.0,101.0,2.0,0.1,"TP","ETHUSDT",1000,2000)
        val snapshot=LedgerSnapshot(152.0,listOf(trade),listOf(SavedPosition("BTCUSDT",position,60_000L)),
            mapOf("BTCUSDT" to 60_000L),listOf(CashFlow(50.0,3000)))
        val original=PortableBackup(snapshot,settings,200_000)
        val restored=BackupCodec.decode(BackupCodec.encode(original),setOf("BTCUSDT","ETHUSDT"))
        assertEquals(original,restored)
    }
    @Test fun backupRejectsInvalidBalanceAndDuplicatePositions() {
        val symbols=setOf("BTCUSDT")
        val invalid=LedgerSnapshot(101.0,emptyList(),emptyList(),emptyMap())
        try { BackupCodec.validate(invalid,symbols); fail("Expected balance mismatch") } catch(_:IllegalArgumentException) {}
        val p=SavedPosition("BTCUSDT",Position(Side.LONG,100.0,0.5,Settings(),1000L),0L)
        try { BackupCodec.validate(invalid.copy(balance=100.0,positions=listOf(p,p)),symbols); fail("Expected duplicate rejection") } catch(_:IllegalArgumentException) {}
    }
    @Test fun trailingNotificationsOnlyCrossMeaningfulLevels() {
        assertNull(EventRules.trail(-0.0025,-0.001))
        assertEquals(EventKind.BREAK_EVEN,EventRules.trail(-0.0025,0.0))
        assertNull(EventRules.trail(0.0,0.00049))
        assertEquals(EventKind.TRAIL,EventRules.trail(0.00049,0.0005))
        assertNull(EventRules.trail(0.0005,0.0006))
        assertNull(EventRules.trail(0.001,0.0005))
        assertEquals(EventKind.TRAIL,EventRules.trail(0.001,0.0015))
        assertEquals(EventKind.PROFIT_SL,EventRules.close("SL",0.01))
        assertEquals(EventKind.SL,EventRules.close("SL",0.0))
        assertEquals(EventKind.SL,EventRules.close("SL",-0.01))
        assertEquals(EventKind.TP,EventRules.close("TP",0.1))
    }
    private fun qualityBar(time:Long,i:Int,side:Side,volume:Double=1.0):Candle {
        val close=100.0+side.sign*i*0.04
        val open=close-side.sign*0.04
        val wick=if(i==120) 0.025 else 0.04
        return Candle(time,close,volume,open,maxOf(close,open)+wick,minOf(close,open)-wick)
    }
    private fun qualityEngine(side:Side,other:Side=side,lastVolume:Double=1.0):Engine {
        val now=36_000_000L
        return Engine().apply {
            enabled=true
            for(i in 1..120) candle("1m",qualityBar(now-(121-i)*60_000L,i,side,if(i==120) lastVolume else 1.0),i==120)
            for(i in 1..120) candle("5m",qualityBar(now-(121-i)*300_000L,i,other),false)
        }
    }
    @Test fun qualityAcceptsAlignedDirectionalCandlesForBothSides() {
        for(side in Side.entries) {
            val e=qualityEngine(side)
            assertEquals(SignalReason.READY,e.assessment().reason)
            assertEquals(side,e.signal())
            val now=36_000_000L
            val close=100.0+side.sign*120*0.04
            e.quote(Quote(close-0.005,close+0.005,now),now)
            assertEquals(side,e.position?.side)
            assertEquals(SignalReason.ENTERED,e.lastDecision?.reason)
        }
    }
    @Test fun qualityRejectsOpposingM5AndLowVolume() {
        assertEquals(SignalReason.M5_ALIGNMENT,qualityEngine(Side.LONG,Side.SHORT).assessment().reason)
        assertEquals(SignalReason.VOLUME,qualityEngine(Side.LONG,lastVolume=0.1).assessment().reason)
        assertEquals(SignalReason.WARMUP,Engine().assessment().reason)
    }
    @Test fun qualityRejectsDriftAndWideSpreadWithoutConsumingBar() {
        val e=qualityEngine(Side.LONG)
        val now=36_000_000L
        e.quote(Quote(104.8,105.0,now),now)
        assertEquals(SignalReason.SPREAD,e.lastDecision?.reason)
        e.quote(Quote(105.1,105.11,now+1),now+1)
        assertEquals(SignalReason.QUOTE_DRIFT,e.lastDecision?.reason)
        assertNull(e.position)
        e.quote(Quote(104.8,104.81,now+2),now+2)
        assertNotNull(e.position)
        assertEquals(SignalReason.ENTERED,e.lastDecision?.reason)
    }
    @Test fun executionPricesIncludeSlippageAndFunding() {
        for(side in Side.entries) {
            val p=Position(side,100.0,0.5,Settings(),1000L,slippage=0.0001,maintenanceRate=0.005,funding=-0.02)
            assertEquals(p.stopNet,p.netRate(p.stopPrice()),1e-10)
            assertEquals(p.settings.target,p.netRate(p.targetPrice()),1e-10)
            assertTrue(p.net(100.0)<-0.02)
            val liq=p.liquidationPrice()!!
            assertTrue(p.liquidated(liq*(1-side.sign*0.0001)))
            assertFalse(p.liquidated(liq*(1+side.sign*0.0001)))
        }
        assertEquals(-0.05,ExecutionModel.funding(Side.LONG,0.5,100.0,0.001),1e-10)
        assertEquals(0.05,ExecutionModel.funding(Side.SHORT,0.5,100.0,0.001),1e-10)
    }
    @Test fun fundingIsAppliedOnceAndMissingBoundaryIsFlagged() {
        val p=Position(Side.LONG,100.0,0.5,Settings(),1000L,slippage=0.0001,maintenanceRate=0.005,nextFunding=20000L)
        val store=MemoryLedger(LedgerSnapshot(100.0,emptyList(),listOf(SavedPosition("BTCUSDT",p,0L)),emptyMap()))
        val account=VirtualAccount().apply { attach(store,setOf("BTCUSDT")) }
        val e=Engine(account,true).also { it.restore() }
        e.markTick(MarkTick(100.0,0.001,20000L,19000L),19000L)
        e.markTick(MarkTick(100.0,0.002,40000L,20001L),20001L)
        e.markTick(MarkTick(100.0,0.002,40000L,21000L),21000L)
        assertEquals(-0.05,e.position!!.funding,1e-10)
        e.invalidate()
        e.markTick(MarkTick(100.0,0.002,60000L,41000L),41000L)
        assertTrue(e.position!!.fundingIncomplete)
        assertEquals(-0.05,e.position!!.funding,1e-10)
        assertEquals(e.position,store.snapshot.positions.single().position)
        e.markTick(MarkTick(79.0,0.002,60000L,42000L),42000L)
        e.quote(Quote(79.0,79.01,42000L),42000L)
        assertEquals("LIQUIDATION",account.history.single().reason)
        assertEquals(90.0,account.balance,1e-10)
    }
    @Test fun cachedEmaRemainsEquivalentAcrossRolloverAndGap() {
        val series=Series(60_000L)
        val all=mutableListOf<Candle>()
        fun reference(period:Int):Double {
            val bars=all.takeLast(300)
            var v=bars.first().close
            bars.drop(1).forEach { v+=2.0/(period+1)*(it.close-v) }
            return v
        }
        for(i in 1..350) {
            val c=Candle(i*60_000L,100.0+i*0.03+(i%7)*0.01,1.0)
            all.add(c); series.add(c)
            if(i>=100) {
                val a=series.averages()!!
                assertSame(a,series.averages())
                assertEquals(reference(9),a.fast,1e-10)
                assertEquals(reference(21),a.mid,1e-10)
                assertEquals(reference(50),a.slow,1e-10)
            }
        }
        series.add(Candle(352*60_000L,120.0,1.0))
        assertFalse(series.ready)
        assertNull(series.averages())
        assertEquals(1,series.chartPoints().size)
    }
    @Test fun recoveryBackoffAndChartSamplingAreBounded() {
        assertEquals(2000L,RuntimePolicy.reconnectDelay(0,false))
        assertEquals(8000L,RuntimePolicy.reconnectDelay(10,true))
        assertEquals(60000L,RuntimePolicy.reconnectDelay(10,false))
        val values=(0..5000).map { if(it==1234) -1000.0 else if(it==3201) 9999.0 else it.toDouble() }
        val sample=RuntimePolicy.chartSample(values)
        assertTrue(sample.size<=600)
        assertEquals(values.first(),sample.first(),0.0)
        assertEquals(values.last(),sample.last(),0.0)
        assertEquals(-1000.0,sample.minOrNull()!!,0.0)
        assertEquals(9999.0,sample.maxOrNull()!!,0.0)
    }
    @Test fun isolatedGapCannotConsumeOtherPositionsMargin() {
        val p=Position(Side.LONG,100.0,0.5,Settings(),1000L,slippage=0.0001,maintenanceRate=0.005)
        val store=MemoryLedger(LedgerSnapshot(100.0,emptyList(),listOf(SavedPosition("BTCUSDT",p,0L)),emptyMap()))
        val a=VirtualAccount().apply { attach(store,setOf("BTCUSDT")) }
        val e=Engine(a,true).also { it.restore() }
        e.quote(Quote(10.0,10.01,2000L),2000L)
        val t=a.history.single()
        assertEquals("SL",t.reason)
        assertEquals(-10.0,t.net,1e-10)
        assertEquals(90.0,a.balance,1e-10)
        assertTrue(t.liquidationAdjustment>0)
    }
    @Test fun multiplexRoutesAndPayloadsAreSeparated() {
        val symbols=listOf("BTCUSDT","ETHUSDT","SOLUSDT","BNBUSDT","XRPUSDT")
        val book=BinanceStreams.url(symbols,FeedGroup.BOOK)
        val market=BinanceStreams.url(symbols,FeedGroup.MARKET)
        assertTrue(book.startsWith("wss://fstream.binance.com/public/stream?streams="))
        assertTrue(market.startsWith("wss://fstream.binance.com/market/stream?streams="))
        assertEquals(5,BinanceStreams.topics(symbols,FeedGroup.BOOK).size)
        assertEquals(15,BinanceStreams.topics(symbols,FeedGroup.MARKET).size)
        assertFalse(book.contains("markPrice"))
        assertFalse(market.contains("bookTicker"))
        assertEquals("BTCUSDT",BinanceStreams.payload("""{"stream":"btcusdt@bookTicker","data":{"s":"BTCUSDT","st":1,"b":"100","a":"101"}}""")!!.getString("s"))
        assertNull(BinanceStreams.payload("""{"result":null,"id":1}"""))
        assertNull(BinanceStreams.payload("""{"s":"BTCUSDT","st":2}"""))
    }
    @Test fun candleReloadDoesNotEraseFundingMark() {
        val e=Engine()
        e.markTick(MarkTick(100.0,0.001,20000L,10000L),10000L)
        e.reloadCandles()
        assertNotNull(e.mark)
        e.invalidate()
        assertNull(e.mark)
    }
    @Test fun staleQuoteCannotOpen() {
        val e=Engine()
        e.enabled=true
        e.quote(Quote(99.0,100.0,0),10_000)
        assertNull(e.position)
    }
}
