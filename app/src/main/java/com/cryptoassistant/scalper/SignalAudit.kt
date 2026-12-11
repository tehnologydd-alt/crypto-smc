package com.cryptoassistant.scalper

import android.content.Context
import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

class SignalAudit(context:Context):SQLiteOpenHelper(context.applicationContext,"scalper-signals.db",null,1) {
    var revision=0L
        private set
    var error:String?=null
        private set
    override fun onCreate(db:SQLiteDatabase) {
        db.execSQL("CREATE TABLE decisions (symbol TEXT NOT NULL, bar INTEGER NOT NULL, version TEXT NOT NULL, reason TEXT NOT NULL, side TEXT, PRIMARY KEY(symbol,bar,version))")
    }
    override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int) { error("Unsupported signal audit migration") }
    fun record(symbol:String,d:EntryDecision):Boolean {
        if(d.bar<=0) return false
        try {
            val db=writableDatabase
            val v=ContentValues().apply {
                put("symbol",symbol); put("bar",d.bar); put("version",SignalQuality.VERSION)
                put("reason",d.reason.name); put("side",d.side?.name)
            }
            db.beginTransaction()
            try {
                val inserted=db.insertWithOnConflict("decisions",null,v,SQLiteDatabase.CONFLICT_IGNORE)
                if(inserted==-1L) db.update("decisions",v,
                    "symbol=? AND bar=? AND version=? AND reason<>?",
                    arrayOf(symbol,d.bar.toString(),SignalQuality.VERSION,SignalReason.ENTERED.name))
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
            revision++; error=null
            return true
        } catch(e:Exception) { error=e.message ?: e.javaClass.simpleName; return false }
    }
    fun counts(symbol:String):Map<SignalReason,Int> =
        readableDatabase.rawQuery("SELECT reason,COUNT(*) FROM decisions WHERE symbol=? AND version=? GROUP BY reason",
            arrayOf(symbol,SignalQuality.VERSION)).use { c ->
            buildMap { while(c.moveToNext()) put(SignalReason.valueOf(c.getString(0)),c.getInt(1)) }
        }
}
