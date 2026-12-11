package com.cryptoassistant.scalper

import org.junit.Test
import org.junit.Assume.assumeTrue
import org.junit.Assert.assertTrue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class LiveFeedSmokeTest {
    @Test fun receiveAllTwentyTopicsFromBinance() {
        assumeTrue("Opt-in external network test",System.getenv("RUN_BINANCE_LIVE_TEST")=="1")
        val symbols=listOf("BTCUSDT","ETHUSDT","SOLUSDT","BNBUSDT","XRPUSDT")
        val expected=FeedGroup.entries.flatMap { BinanceStreams.topics(symbols,it) }.toSet()
        val seen=ConcurrentHashMap.newKeySet<String>()
        val errors=ConcurrentLinkedQueue<String>()
        val complete=CountDownLatch(1)
        val sockets=FeedGroup.entries.map { kind ->
            BinanceSocket(BinanceStreams.url(symbols,kind),{}, { raw ->
                try {
                    val root=org.json.JSONObject(raw)
                    val data=BinanceStreams.payload(raw)
                    val topic=root.optString("stream")
                    if(data!=null && topic in expected) {
                        val valid=when {
                            topic.endsWith("@bookTicker") -> data.getDouble("b")>0 && data.getDouble("a")>=data.getDouble("b") && data.getLong("E")>0
                            topic.contains("@kline_") -> data.getJSONObject("k").getDouble("c")>0
                            topic.contains("@markPrice") -> data.getDouble("p")>0 && data.getLong("T")>0
                            else -> false
                        }
                        if(valid) seen.add(topic)
                        if(seen.containsAll(expected)) complete.countDown()
                    }
                } catch(e:Exception) { errors.add(e.toString()) }
            },{ errors.add(kind.name+": "+it) })
        }
        try {
            sockets.forEach { it.start() }
            val ok=complete.await(45,TimeUnit.SECONDS)
            assertTrue("Received "+seen.size+"/20; missing="+(expected-seen)+"; errors="+errors,ok)
        } finally { sockets.forEach { it.stop() } }
    }
}
