package com.cryptoassistant.scalper

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.Build

data class EventRecord(val id:Long,val event:TradeEvent)
class EventCenter(private val context:Context):SQLiteOpenHelper(context.applicationContext,"scalper-events.db",null,1) {
    private val prefs=context.getSharedPreferences("scalper-events",Context.MODE_PRIVATE)
    private val manager=context.getSystemService(NotificationManager::class.java)
    var revision=0L
        private set
    var journalError:String?=null
        private set
    override fun onCreate(db:SQLiteDatabase) {
        db.execSQL("CREATE TABLE events (id INTEGER PRIMARY KEY AUTOINCREMENT, kind TEXT NOT NULL, symbol TEXT NOT NULL, time INTEGER NOT NULL, title TEXT NOT NULL, body TEXT NOT NULL)")
    }
    override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int) { error("Unsupported event migration") }
    fun enabled(kind:EventKind)=prefs.getBoolean(kind.name,kind.defaultEnabled)
    fun setEnabled(kind:EventKind,value:Boolean) { prefs.edit().putBoolean(kind.name,value).apply() }
    fun allowed():Boolean=manager.areNotificationsEnabled() && (Build.VERSION.SDK_INT<33 ||
        context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)==android.content.pm.PackageManager.PERMISSION_GRANTED)
    fun publish(event:TradeEvent) {
        var id:Long?=null
        try {
            id=writableDatabase.insertOrThrow("events",null,ContentValues().apply {
                put("kind",event.kind.name); put("symbol",event.symbol); put("time",event.time); put("title",event.title); put("body",event.body)
            })
            revision++
            journalError=null
        } catch(e:Exception) {
            journalError="Журнал уведомлений: "+(e.message ?: e.javaClass.simpleName)
            android.util.Log.e("CryptoAssistant","Event journal write failed",e)
        }
        if(!enabled(event.kind) || !allowed()) return
        try {
            val channel="scalper-event-"+event.kind.name.lowercase(java.util.Locale.ROOT)
            manager.createNotificationChannel(NotificationChannel(channel,event.kind.label,NotificationManager.IMPORTANCE_DEFAULT))
            val notificationId=2000+((id ?: System.nanoTime()) and 0x3fffffffL).toInt()
            val open=PendingIntent.getActivity(context,notificationId,Intent(context,MainActivity::class.java)
                .setAction("com.cryptoassistant.scalper.OPEN_EVENTS")
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            manager.notify(notificationId,Notification.Builder(context,channel)
                .setSmallIcon(R.drawable.ic_scalper_notification).setContentTitle(event.title)
                .setContentText(event.body).setStyle(Notification.BigTextStyle().bigText(event.body))
                .setContentIntent(open).setAutoCancel(true).setWhen(event.time).setShowWhen(true).build())
        } catch(e:Exception) { android.util.Log.e("CryptoAssistant","Notification delivery failed",e) }
    }
    fun recent(limit:Int):List<EventRecord> = readableDatabase.rawQuery(
        "SELECT id,kind,symbol,time,title,body FROM events ORDER BY id DESC LIMIT ?",arrayOf(limit.coerceIn(1,10000).toString())
    ).use { c -> buildList {
        while(c.moveToNext()) add(EventRecord(c.getLong(0),TradeEvent(EventKind.valueOf(c.getString(1)),c.getString(2),c.getLong(3),c.getString(4),c.getString(5))))
    } }
}
