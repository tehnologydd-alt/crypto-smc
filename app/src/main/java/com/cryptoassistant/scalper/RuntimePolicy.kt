package com.cryptoassistant.scalper

object RuntimePolicy {
    fun reconnectDelay(failures:Int,active:Boolean):Long {
        val cap=if(active) 8_000L else 60_000L
        return (2_000L shl failures.coerceIn(0,5)).coerceAtMost(cap)
    }
    // Keep extrema of each time bucket so downsampling does not hide drawdown spikes.
    fun chartSample(values:List<Double>,limit:Int=600):List<Double> {
        require(limit>=4)
        if(values.size<=limit) return values
        val buckets=(limit-2)/2
        val out=ArrayList<Double>(limit)
        out.add(values.first())
        val inner=values.size-2
        for(b in 0 until buckets) {
            val start=1+(inner.toLong()*b/buckets).toInt()
            val end=1+(inner.toLong()*(b+1)/buckets).toInt()
            if(start>=end) continue
            var lo=start; var hi=start
            for(i in start until end) {
                if(values[i]<values[lo]) lo=i
                if(values[i]>values[hi]) hi=i
            }
            out.add(values[minOf(lo,hi)])
            if(lo!=hi) out.add(values[maxOf(lo,hi)])
        }
        out.add(values.last())
        return out
    }
}
