package com.cryptoassistant.scalper

import kotlin.math.*

enum class SignalReason(val label:String) {
    WARMUP("Недостаточно свечей"),
    M1_TREND("Нет тренда M1"),
    M5_ALIGNMENT("M5 не подтверждает"),
    SLOPE("Недостаточный наклон EMA"),
    VOLUME("Недостаточный объём"),
    MOMENTUM("Нет направленного импульса"),
    CHOP("Рваное движение"),
    RANGE("Диапазон меньше издержек/цели"),
    EXTENSION("Цена далеко от EMA 9"),
    STALE("Свечи не актуальны"),
    SPREAD("Спред выше лимита"),
    QUOTE_DRIFT("Цена ушла от сигнальной свечи"),
    MARK("Нет актуальной Mark Price / funding"),
    COST("Издержки исчерпали допустимый SL"),
    MARGIN("Недостаточно свободной маржи"),
    READY("Условия выполнены"),
    ENTERED("Вход выполнен")
}
data class SignalAssessment(val side:Side?,val reason:SignalReason,val volumeRatio:Double=0.0,
    val efficiency:Double=0.0,val rangeRate:Double=0.0,val extension:Double=0.0)
data class EntryDecision(val bar:Long,val reason:SignalReason,val side:Side?)

object SignalQuality {
    const val VERSION="EMA-Q1"
    fun assess(m1:Series,m5:Series,settings:Settings):SignalAssessment {
        val a=m1.averages() ?: return SignalAssessment(null,SignalReason.WARMUP)
        val b=m5.averages() ?: return SignalAssessment(null,SignalReason.WARMUP)
        val side=m1.direction() ?: return SignalAssessment(null,SignalReason.M1_TREND)
        if(m5.direction()!=side) return SignalAssessment(side,SignalReason.M5_ALIGNMENT)
        val bars=m1.recent(21)
        val last=bars.last()
        val avgVol=bars.dropLast(1).map { it.volume }.average()
        val volume=if(avgVol>0) last.volume/avgVol else 0.0
        val recent=bars.takeLast(11)
        val path=recent.zipWithNext().sumOf { (x,y)->abs(y.close-x.close) }
        val efficiency=if(path>0) abs(recent.last().close-recent.first().close)/path else 0.0
        val five=bars.takeLast(5)
        val range=(five.maxOf { it.high }-five.minOf { it.low })/last.close
        val extension=abs(last.close-a.fast)/last.close
        fun result(r:SignalReason)=SignalAssessment(side,r,volume,efficiency,range,extension)
        if(side.sign*(a.mid-a.previousMid)/a.mid<0.00005 ||
            side.sign*(b.mid-b.previousMid)/b.mid<0.00005) return result(SignalReason.SLOPE)
        if(volume<1.0) return result(SignalReason.VOLUME)
        val span=last.high-last.low
        val body=side.sign*(last.close-last.open)
        if(span<=0 || body<=0 || body/span<0.35 || side.sign*(last.close-a.fast)<0)
            return result(SignalReason.MOMENTUM)
        if(efficiency<0.40 || side.sign*(recent.last().close-recent.first().close)<=0)
            return result(SignalReason.CHOP)
        val costs=2*settings.fee+settings.maxSpread+2*ExecutionModel.SLIPPAGE
        if(range<max(costs*1.5,(settings.target+costs)*0.5)) return result(SignalReason.RANGE)
        val meanRange=bars.takeLast(11).zipWithNext().map { (prev,c) ->
            max(c.high-c.low,max(abs(c.high-prev.close),abs(c.low-prev.close)))/c.close
        }.average()
        val maxExtension=(meanRange*2).coerceIn(0.0015,0.004)
        if(extension>maxExtension) return result(SignalReason.EXTENSION)
        return result(SignalReason.READY)
    }
}
