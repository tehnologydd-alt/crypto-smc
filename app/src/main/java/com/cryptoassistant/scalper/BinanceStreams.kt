package com.cryptoassistant.scalper

import com.neovisionaries.ws.client.WebSocket
import com.neovisionaries.ws.client.WebSocketAdapter
import com.neovisionaries.ws.client.WebSocketException
import com.neovisionaries.ws.client.WebSocketFactory
import com.neovisionaries.ws.client.WebSocketFrame
import org.json.JSONObject
import java.util.Locale

enum class FeedGroup { BOOK, MARKET }
object BinanceStreams {
    fun topics(symbols:List<String>,group:FeedGroup):List<String> = symbols.flatMap { symbol ->
        val s=symbol.lowercase(Locale.ROOT)
        if(group==FeedGroup.BOOK) listOf(s+"@bookTicker")
        else listOf(s+"@kline_1m",s+"@kline_5m",s+"@markPrice@1s")
    }
    fun url(symbols:List<String>,group:FeedGroup):String =
        "wss://fstream.binance.com/"+(if(group==FeedGroup.BOOK) "public" else "market")+
            "/stream?streams="+topics(symbols,group).joinToString("/")
    fun payload(text:String):JSONObject? {
        val root=JSONObject(text)
        val data=root.optJSONObject("data") ?: root
        if(data.optString("s").isBlank()) return null
        // Binance now includes st (1=USD-M, 2=COIN-M) on some feeds.
        if(data.has("st") && data.optInt("st",-1)!=1) return null
        return data
    }
}
class BinanceSocket(private val url:String,private val opened:()->Unit,
    private val message:(String)->Unit,private val failed:(String)->Unit) {
    @Volatile private var stopped=false
    private var ws:WebSocket?=null
    fun start() {
        try {
            val socket=WebSocketFactory().setConnectionTimeout(10_000).createSocket(url)
                .setPingInterval(30_000).setMissingCloseFrameAllowed(true)
                .addListener(object:WebSocketAdapter() {
                    override fun onConnected(websocket:WebSocket,headers:MutableMap<String,MutableList<String>>) {
                        if(stopped) websocket.disconnect() else opened()
                    }
                    override fun onTextMessage(websocket:WebSocket,text:String) { if(!stopped) message(text) }
                    override fun onConnectError(websocket:WebSocket,exception:WebSocketException) {
                        if(!stopped) failed(exception.error.toString()+": "+exception.message)
                    }
                    override fun onError(websocket:WebSocket,cause:WebSocketException) {
                        if(!stopped) failed(cause.error.toString()+": "+cause.message)
                    }
                    override fun onDisconnected(websocket:WebSocket,serverCloseFrame:WebSocketFrame?,clientCloseFrame:WebSocketFrame?,closedByServer:Boolean) {
                        if(!stopped) failed("WS закрыт "+(serverCloseFrame?.closeCode ?: clientCloseFrame?.closeCode ?: 0))
                    }
                })
            ws=socket
            socket.connectAsynchronously()
        } catch(e:Exception) { if(!stopped) failed(e.javaClass.simpleName+": "+e.message) }
    }
    fun stop() { stopped=true; ws?.disconnect(); ws=null }
}
