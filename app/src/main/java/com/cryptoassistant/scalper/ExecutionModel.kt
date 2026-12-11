package com.cryptoassistant.scalper

import kotlin.math.abs

data class MarkTick(val price:Double,val rate:Double,val nextFunding:Long,val time:Long) {
    val valid get()=price.isFinite() && price>0 && rate.isFinite() && abs(rate)<=0.1 && nextFunding>0 && time>0
}
object ExecutionModel {
    const val SLIPPAGE=0.0001 // 0.01% adverse per fill; simulation assumption
    const val MAINTENANCE=0.005 // approximate isolated maintenance margin rate
    fun entry(side:Side,quote:Double,slippage:Double)=quote*(1+side.sign*slippage)
    fun exit(side:Side,quote:Double,slippage:Double)=quote*(1-side.sign*slippage)
    fun funding(side:Side,quantity:Double,mark:Double,rate:Double)=-side.sign*quantity*mark*rate
}
