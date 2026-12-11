package com.cryptoassistant.scalper

enum class EventKind(val label:String,val defaultEnabled:Boolean) {
    ENTRY("Открытие позиции",true),
    TP("Достижение TP",true),
    SL("Закрытие по SL",true),
    BREAK_EVEN("Переход в безубыток",true),
    TRAIL("Перемещение трейлинга",false),
    PROFIT_SL("Прибыльный SL",true),
    LIQUIDATION("Ликвидация (симуляция)",true),
    ERROR("Ошибка торгового ядра",true)
}
data class TradeEvent(val kind:EventKind,val symbol:String,val time:Long,val title:String,val body:String)

object EventRules {
    // Notify at each additional 0.05 percentage points of protected net return.
    const val STEP=0.0005
    fun trail(before:Double,after:Double):EventKind? {
        if(after<=before) return null
        if(before<0 && after>=0) return EventKind.BREAK_EVEN
        if(before>=0 && kotlin.math.floor((after+1e-12)/STEP)>kotlin.math.floor((before+1e-12)/STEP)) return EventKind.TRAIL
        return null
    }
    fun close(reason:String,net:Double):EventKind =
        if(reason=="LIQUIDATION") EventKind.LIQUIDATION else if(reason=="TP") EventKind.TP else if(net>0) EventKind.PROFIT_SL else EventKind.SL
}
