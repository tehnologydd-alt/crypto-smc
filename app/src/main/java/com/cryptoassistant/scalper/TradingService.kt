package com.cryptoassistant.scalper

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.*

class TradingService: Service() {
    companion object {
        const val ACTION_START="com.cryptoassistant.scalper.START"
        const val ACTION_PAUSE="com.cryptoassistant.scalper.PAUSE"
        const val ACTION_STOP="com.cryptoassistant.scalper.STOP"
        private const val CHANNEL="scalper-monitoring"
        private const val ID=1001
    }
    private val runtime by lazy { TradingRuntime.get(applicationContext) }
    private val handler=Handler(Looper.getMainLooper())
    private val manager by lazy { getSystemService(NotificationManager::class.java) }
    private val prefs by lazy { getSharedPreferences("scalper-settings",MODE_PRIVATE) }
    private var lock: PowerManager.WakeLock?=null
    private var started=false
    private var lastBody:String?=null
    private fun action(code:Int,value:String)=PendingIntent.getService(this,code,
        Intent(this,TradingService::class.java).setAction(value),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    private fun notification(body:String): Notification {
        val open=PendingIntent.getActivity(this,10,Intent(this,MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this,CHANNEL).setSmallIcon(R.drawable.ic_scalper_notification)
            .setContentTitle("Crypto Assistant · VIRTUAL").setContentText(body)
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .addAction(Notification.Action.Builder(null,"Пауза входов",action(11,ACTION_PAUSE)).build())
            .addAction(Notification.Action.Builder(null,"Стоп",action(12,ACTION_STOP)).build())
            .build()
    }
    override fun onCreate() {
        super.onCreate()
        manager.createNotificationChannel(NotificationChannel(CHANNEL,"Фоновый мониторинг",NotificationManager.IMPORTANCE_LOW))
    }
    private val update=object:Runnable {
        override fun run() {
            if(!started) return
            val body=runtime.storageError ?: "Активы: "+runtime.readyCount()+"/"+runtime.monitoredAssets.size+
                " · Позиции: "+runtime.activeCount+" · Входы: "+(if(runtime.autoEntries) "ВКЛ" else "ПАУЗА")
            if(body!=lastBody) { manager.notify(ID,notification(body)); lastBody=body }
            handler.postDelayed(this,5000)
        }
    }
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
        if(!started) {
            val n=notification("Восстановление торгового ядра")
            if(Build.VERSION.SDK_INT>=34) startForeground(ID,n,ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(ID,n)
            started=true
            lastBody=null
        }
        when(intent?.action) {
            ACTION_PAUSE -> runtime.setEntries(false)
            ACTION_STOP -> {
                runtime.setEntries(false)
                if(runtime.activeCount==0) {
                    prefs.edit().putBoolean("monitoring",false).apply()
                    stopSelf()
                    return START_NOT_STICKY
                }
            }
            ACTION_START -> prefs.edit().putBoolean("monitoring",true).apply()
        }
        if(!prefs.getBoolean("monitoring",true) || !runtime.storageReady) {
            stopSelf()
            return START_NOT_STICKY
        }
        if(lock==null) {
            lock=getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"CryptoAssistant:MarketMonitor")
                .apply { setReferenceCounted(false); acquire() }
        }
        runtime.start()
        handler.removeCallbacks(update)
        handler.post(update)
        return START_STICKY
    }
    override fun onBind(intent:Intent?):IBinder?=null
    override fun onDestroy() {
        started=false
        handler.removeCallbacksAndMessages(null)
        runtime.stop()
        lock?.let { if(it.isHeld) it.release() }
        lock=null
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}
