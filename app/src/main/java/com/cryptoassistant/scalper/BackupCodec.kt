package com.cryptoassistant.scalper

import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import kotlin.math.abs
import kotlin.math.max

data class PortableBackup(val snapshot:LedgerSnapshot,val settings:Settings,val createdAt:Long)

object BackupCodec {
    const val MAX_BYTES=32*1024*1024
    fun settingsJson(s:Settings)=JSONObject().put("margin",s.margin).put("leverage",s.leverage)
        .put("fee",s.fee).put("target",s.target).put("initialLoss",s.initialLoss)
        .put("activation",s.activation).put("trailGap",s.trailGap).put("maxSpread",s.maxSpread)
    fun settings(o:JSONObject)=Settings(o.getDouble("margin"),o.getInt("leverage"),o.getDouble("fee"),
        o.getDouble("target"),o.getDouble("initialLoss"),o.getDouble("activation"),o.getDouble("trailGap"),o.getDouble("maxSpread"))
    fun executionJson(t:Trade)=JSONObject().put("funding",t.funding).put("slippageCost",t.slippageCost)
        .put("liquidationAdjustment",t.liquidationAdjustment).put("fundingIncomplete",t.fundingIncomplete)
    fun withExecution(t:Trade,o:JSONObject)=t.copy(funding=o.optDouble("funding",0.0),slippageCost=o.optDouble("slippageCost",0.0),
        liquidationAdjustment=o.optDouble("liquidationAdjustment",0.0),fundingIncomplete=o.optBoolean("fundingIncomplete",false))
    fun encode(b:PortableBackup):ByteArray {
        val s=b.snapshot
        val trades=JSONArray()
        s.trades.forEach { t -> trades.put(JSONObject().put("symbol",t.symbol).put("side",t.side.name)
            .put("entry",t.entry).put("exit",t.exit).put("net",t.net).put("fee",t.fee).put("reason",t.reason)
            .put("openedAt",t.openedAt).put("closedAt",t.closedAt).put("execution",executionJson(t))) }
        val positions=JSONArray()
        s.positions.forEach { saved ->
            val p=saved.position
            positions.put(JSONObject().put("symbol",saved.symbol).put("bar",saved.usedBar)
                .put("side",p.side.name).put("entry",p.entry).put("quantity",p.quantity).put("openedAt",p.openedAt)
                .put("stopNet",p.stopNet).put("peakNet",if(p.peakNet.isFinite()) p.peakNet else JSONObject.NULL)
                .put("settings",settingsJson(p.settings)).put("slippage",p.slippage).put("maintenanceRate",p.maintenanceRate)
                .put("entrySlippage",p.entrySlippage).put("funding",p.funding).put("nextFunding",p.nextFunding).put("fundingIncomplete",p.fundingIncomplete))
        }
        val flows=JSONArray()
        s.cashFlows.forEach { flows.put(JSONObject().put("amount",it.amount).put("time",it.time)) }
        val bars=JSONObject()
        s.usedBars.forEach { (symbol,bar) -> bars.put(symbol,bar) }
        return JSONObject().put("format","crypto-assistant-backup").put("version",1).put("createdAt",b.createdAt)
            .put("balance",s.balance).put("settings",settingsJson(b.settings)).put("trades",trades)
            .put("positions",positions).put("cashFlows",flows).put("usedBars",bars).toString().toByteArray(Charsets.UTF_8)
            .also { require(it.size<=MAX_BYTES) { "Размер копии превышает 32 МБ" } }
    }
    fun read(input:InputStream):ByteArray {
        val out=java.io.ByteArrayOutputStream()
        val buf=ByteArray(8192)
        while(true) {
            val n=input.read(buf)
            if(n<0) break
            require(out.size()+n<=MAX_BYTES) { "Размер копии превышает 32 МБ" }
            out.write(buf,0,n)
        }
        return out.toByteArray()
    }
    fun decode(bytes:ByteArray,symbols:Set<String>):PortableBackup {
        require(bytes.size in 1..MAX_BYTES)
        val o=JSONObject(bytes.toString(Charsets.UTF_8))
        require(o.getString("format")=="crypto-assistant-backup" && o.getInt("version")==1) { "Неподдерживаемый формат копии" }
        val created=o.getLong("createdAt")
        val t=o.getJSONArray("trades")
        val trades=(0 until t.length()).map { i -> t.getJSONObject(i).let { x ->
            Trade(Side.valueOf(x.getString("side")),x.getDouble("entry"),x.getDouble("exit"),x.getDouble("net"),
                x.getDouble("fee"),x.getString("reason"),x.getString("symbol"),x.getLong("openedAt"),x.getLong("closedAt")).let { withExecution(it,x.optJSONObject("execution") ?: JSONObject()) }
        } }
        val p=o.getJSONArray("positions")
        require(p.length()<=symbols.size)
        val positions=(0 until p.length()).map { i -> p.getJSONObject(i).let { x ->
            SavedPosition(x.getString("symbol"),Position(Side.valueOf(x.getString("side")),x.getDouble("entry"),
                x.getDouble("quantity"),settings(x.getJSONObject("settings")),x.getLong("openedAt"),x.getDouble("stopNet"),
                if(x.isNull("peakNet")) Double.NEGATIVE_INFINITY else x.getDouble("peakNet"),x.optDouble("slippage",0.0),x.optDouble("maintenanceRate",0.0),
                x.optDouble("entrySlippage",0.0),x.optDouble("funding",0.0),x.optLong("nextFunding",0L),x.optBoolean("fundingIncomplete",false)),x.getLong("bar"))
        } }
        val f=o.getJSONArray("cashFlows")
        val flows=(0 until f.length()).map { i -> f.getJSONObject(i).let { CashFlow(it.getDouble("amount"),it.getLong("time")) } }
        val k=o.getJSONObject("usedBars")
        val bars=k.keys().asSequence().associateWith { k.getLong(it) }
        val snapshot=LedgerSnapshot(o.getDouble("balance"),trades,positions,bars,flows)
        validate(snapshot,symbols)
        require(created>0)
        return PortableBackup(snapshot,settings(o.getJSONObject("settings")),created)
    }
    fun validate(s:LedgerSnapshot,symbols:Set<String>) {
        require(s.balance.isFinite())
        require(s.trades.all { it.symbol in symbols && it.entry.isFinite() && it.entry>0 && it.exit.isFinite() && it.exit>0 &&
            it.net.isFinite() && it.fee.isFinite() && it.fee>=0 && it.reason in setOf("SL","TP","LIQUIDATION") && it.funding.isFinite() && it.slippageCost.isFinite() && it.slippageCost>=0 && it.liquidationAdjustment.isFinite() &&
            it.openedAt>=0 && it.closedAt>=it.openedAt })
        require(s.cashFlows.all { it.amount.isFinite() && it.amount!=0.0 && it.time>0 })
        require(s.usedBars.all { (symbol,bar) -> symbol in symbols && bar>=0 })
        require(s.positions.map { it.symbol }.distinct().size==s.positions.size)
        require(s.positions.all { saved ->
            val p=saved.position
            saved.symbol in symbols && saved.usedBar>=0 && p.openedAt>0 && p.entry.isFinite() && p.entry>0 &&
                p.quantity.isFinite() && p.quantity>0 && p.nominal.isFinite() &&
                abs(p.nominal-p.settings.margin*p.settings.leverage)<=max(1e-7,p.nominal*1e-8) &&
                p.slippage in 0.0..0.01 && p.maintenanceRate in 0.0..0.1 && p.entrySlippage.isFinite() && p.entrySlippage>=0 && p.funding.isFinite() && p.nextFunding>=0 &&
                p.stopNet.isFinite() && p.stopNet>=-p.settings.initialLoss && p.stopNet<p.settings.target &&
                (p.peakNet.isFinite() || p.peakNet==Double.NEGATIVE_INFINITY)
        })
        val expected=100.0+s.trades.sumOf { it.net }+s.cashFlows.sumOf { it.amount }
        require(expected.isFinite() && abs(expected-s.balance)<=max(1e-6,abs(expected)*1e-9)) { "Баланс не совпадает с журналом" }
    }
}
