package com.cryptoassistant.scalper

import android.app.Activity
import android.app.AlertDialog
import android.text.InputType
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.content.res.ColorStateList
import android.view.View
import android.view.Gravity
import android.view.WindowManager
import android.widget.*
import okhttp3.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private val runtime by lazy { TradingRuntime.get(applicationContext) }
    private val account get()=runtime.account
    private val assets get()=runtime.assets
    private val markets get()=runtime.markets
    private val engine get()=markets.getValue(symbol).engine
    private val selected get()=markets.getValue(symbol)
    private val storageReady get()=runtime.storageReady
    private val storageError get()=runtime.storageError
    private val latest get()=selected.latest
    private val marketAt get()=selected.marketAt
    private val status get()=selected.status
    private val liveCandle get()=selected.liveCandle
    private val handler=Handler(Looper.getMainLooper())
    private var visible=false
    private var summaryAccount:VirtualAccount?=null
    private var summarySize=-1
    private var summaryFlows=-1
    private var summaryWins=0
    private var summaryNet=0.0
    private var summaryFees=0.0
    private var summaryEquity:List<Double> = emptyList()
    private var summaryPlot:List<Double> = emptyList()
    private var fundingKey:Pair<VirtualAccount,Int>?=null
    private lateinit var runtimeDetails:TextView
    private lateinit var trackingLabel:TextView
    private lateinit var serviceButton: Button
    private var serviceError: String?=null
    private var symbol = "BTCUSDT"
    private lateinit var assetButton: Button
    private lateinit var configLabel: TextView
    private val prefs by lazy { getSharedPreferences("scalper-settings",MODE_PRIVATE) }
    private lateinit var root: LinearLayout
    private lateinit var headerStatus: TextView
    private var eventDialog: AlertDialog?=null
    private lateinit var pageTitle: TextView
    private lateinit var scroll: ScrollView
    private lateinit var panel: LinearLayout
    private val pages=mutableListOf<LinearLayout>()
    private val nav=mutableListOf<Triple<LinearLayout,NavIcon,TextView>>()
    private var tab=0
    private lateinit var dashboard: TextView
    private lateinit var qualityDetails: TextView
    private lateinit var auditDetails: TextView
    private var auditKey=""
    private lateinit var chart: MarketChart
    private lateinit var accountValue: TextView
    private lateinit var accountDelta: TextView
    private lateinit var depositButton: Button
    private lateinit var withdrawButton: Button
    private lateinit var fundingSummary: TextView
    private lateinit var fundingHistory: TextView
    private lateinit var overviewEquity: SparkChart
    private lateinit var historyEquity: SparkChart
    private lateinit var metrics: List<TextView>
    private lateinit var positionValue: TextView
    private lateinit var positionInfo: TextView
    private lateinit var progressText: TextView
    private lateinit var progress: ProgressBar
    private lateinit var stats: TextView
    private lateinit var recent: TextView
    private lateinit var historyStats: List<TextView>
    private lateinit var emptyPositions: TextView
    private lateinit var outcome: OutcomeChart
    private lateinit var outcomeLabels: TextView
    private lateinit var historyList: LinearLayout
    private lateinit var allHistoryButton: Button
    private lateinit var assetStats: LinearLayout
    private var historyLimit=30
    private var renderedHistorySize=-1
    private val radarRows=mutableMapOf<String,Triple<TextView,TextView,SparkChart>>()
    private val tradeRows=mutableMapOf<String,Pair<LinearLayout,TextView>>()
    private val green=0xff2ac99a.toInt()
    private val red=0xfff76777.toInt()
    private val blue=0xff60a5fa.toInt()
    private val muted=0xff94a3b8.toInt()
    private val bg=0xff0d1421.toInt()
    private val surface=0xff162232.toInt()
    private val border=0xff253548.toInt()
    private val white=0xffeaf0f9.toInt()
    private val tabs=listOf("Обзор","Рынок","Сделки","История","Настройки")
    private fun dp(v:Int)=(v*resources.displayMetrics.density+0.5f).toInt()
    private fun rounded(color:Int,radius:Int=16,stroke:Int=0)=GradientDrawable().apply {
        setColor(color); cornerRadius=dp(radius).toFloat()
        if(stroke!=0) setStroke(dp(1),stroke)
    }
    private fun column()=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
    private fun row()=LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL; gravity=Gravity.CENTER_VERTICAL }
    private fun card(parent:LinearLayout=panel):LinearLayout=column().apply {
        background=rounded(surface,16,border)
        setPadding(dp(14),dp(12),dp(14),dp(12))
        parent.addView(this,LinearLayout.LayoutParams(-1,-2).apply { bottomMargin=dp(10) })
    }
    private fun field(parent:LinearLayout,value:String,size:Int,color:Int=white,bold:Boolean=false):TextView =
        TextView(this).apply {
            text=value; textSize=size.toFloat(); setTextColor(color)
            if(bold) typeface=android.graphics.Typeface.create("sans-serif-medium",0)
            setPadding(0,dp(3),0,dp(3)); parent.addView(this)
        }
    private fun heading(parent:LinearLayout,value:String)=field(parent,value,11,muted,true).apply { letterSpacing=0.07f }
    private fun action(parent:LinearLayout,label:String,accent:Boolean=false,click:()->Unit):Button =
        Button(this).apply {
            text=label; isAllCaps=false; textSize=13f; setTextColor(white)
            background=rounded(if(accent) 0xff215da9.toInt() else 0xff233449.toInt(),12)
            minHeight=dp(44); minimumHeight=dp(44); setPadding(dp(8),0,dp(8),0)
            parent.addView(this,LinearLayout.LayoutParams(-1,dp(44)).apply { topMargin=dp(6) })
            setOnClickListener { click() }
        }
    private fun newPage():LinearLayout=column().apply { setPadding(dp(14),dp(8),dp(14),dp(14)); pages.add(this) }
    private fun metricRow(parent:LinearLayout,labels:List<String>):List<TextView> {
        val r=row(); parent.addView(r,LinearLayout.LayoutParams(-1,-2))
        return labels.map { label ->
            val cell=column()
            r.addView(cell,LinearLayout.LayoutParams(0,-2,1f))
            field(cell,label,11,muted)
            field(cell,"—",17,white,true)
        }
    }
    private fun line(parent:LinearLayout) {
        parent.addView(View(this).apply { setBackgroundColor(border) },LinearLayout.LayoutParams(-1,dp(1)).apply { topMargin=dp(6); bottomMargin=dp(6) })
    }
    private lateinit var toggle:Button
    private val ticker=object:Runnable {
        override fun run() { if(!visible) return; render(); handler.postDelayed(this,500) }
    }
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        symbol=prefs.getString("symbol","BTCUSDT").takeIf { it in assets } ?: "BTCUSDT"
        window.statusBarColor=bg; window.navigationBarColor=bg
        root=column().apply { setBackgroundColor(bg); fitsSystemWindows=true }
        if(android.os.Build.VERSION.SDK_INT>=35) {
            root.fitsSystemWindows=false
            root.setOnApplyWindowInsetsListener { v,insets ->
                val bars=insets.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
                v.setPadding(bars.left,bars.top,bars.right,bars.bottom)
                insets
            }
        }
        setContentView(root)
        val header=row().apply { setPadding(dp(16),dp(8),dp(16),dp(6)) }
        root.addView(header)
        val mark=NavIcon(this,3).apply { tint=blue }
        header.addView(mark,LinearLayout.LayoutParams(dp(30),dp(30)))
        val brand=column()
        header.addView(brand,LinearLayout.LayoutParams(0,-2,1f).apply { leftMargin=dp(9) })
        field(brand,"CRYPTO ASSISTANT",19,white,true)
        field(brand,"MA SCALPER  /  VIRTUAL",10,blue,true)
        headerStatus=field(header,"—",11,muted,true)
        val bell=android.widget.ImageButton(this).apply {
            setImageResource(R.drawable.ic_event_bell); setColorFilter(blue)
            background=rounded(0xff233449.toInt(),12); contentDescription="Центр уведомлений"
            setPadding(dp(10),dp(10),dp(10),dp(10))
            setOnClickListener { showEvents() }
        }
        header.addView(bell,LinearLayout.LayoutParams(dp(42),dp(42)).apply { leftMargin=dp(8) })
        pageTitle=field(root,"Обзор",21,white,true).apply { setPadding(dp(16),dp(8),dp(16),dp(4)) }
        scroll=ScrollView(this).apply { isFillViewport=true; isVerticalScrollBarEnabled=false }
        root.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        // Overview
        panel=newPage()
        val accountCard=card()
        heading(accountCard,"ВИРТУАЛЬНЫЙ БАЛАНС")
        accountValue=field(accountCard,"—",32,white,true)
        accountDelta=field(accountCard,"—",14,green,true)
        overviewEquity=SparkChart(this)
        accountCard.addView(overviewEquity,LinearLayout.LayoutParams(-1,dp(88)))
        field(accountCard,"Кривая торговли без пополнений и снятий",10,muted)
        metrics=metricRow(accountCard,listOf("Сделки","Успешные","Win rate"))
        line(accountCard)
        stats=field(accountCard,"",12,muted)
        val funds=row(); accountCard.addView(funds)
        depositButton=action(funds,"Пополнить",true) { editFunds(true) }
        withdrawButton=action(funds,"Снять") { editFunds(false) }
        depositButton.layoutParams=LinearLayout.LayoutParams(0,dp(44),1f).apply { rightMargin=dp(4); topMargin=dp(8) }
        withdrawButton.layoutParams=LinearLayout.LayoutParams(0,dp(44),1f).apply { leftMargin=dp(4); topMargin=dp(8) }
        val controls=card()
        heading(controls,"ТОРГОВОЕ ЯДРО")
        toggle=action(controls,"Включить виртуальные входы",true) { runtime.setEntries(!runtime.autoEntries); render() }
        serviceButton=action(controls,"Запустить мониторинг") {
            sendService(if(runtime.running) TradingService.ACTION_STOP else TradingService.ACTION_START)
        }
        val positionCard=card()
        heading(positionCard,"АКТИВНАЯ ПОЗИЦИЯ · ВЫБРАННЫЙ АКТИВ")
        positionValue=field(positionCard,"—",24,white,true)
        positionInfo=field(positionCard,"",13)
        progress=ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply {
            max=1000; progressTintList=ColorStateList.valueOf(green)
            progressBackgroundTintList=ColorStateList.valueOf(0xff324152.toInt())
        }
        positionCard.addView(progress,LinearLayout.LayoutParams(-1,dp(8)).apply { topMargin=dp(8) })
        progressText=field(positionCard,"",12,muted)
        action(positionCard,"Все позиции") { navigate(2) }
        val last=card()
        heading(last,"ПОСЛЕДНИЕ СДЕЛКИ")
        recent=field(last,"",12)
        action(last,"Открыть историю") { navigate(3) }
        // Market
        panel=newPage()
        val radar=card()
        heading(radar,"РАДАР · 5 АКТИВОВ")
        trackingLabel=field(radar,"",12,muted)
        action(radar,"Выбрать отслеживаемые пары") { chooseTrackedAssets() }
        assets.forEachIndexed { index,name ->
            if(index>0) line(radar)
            val r=row(); radar.addView(r,LinearLayout.LayoutParams(-1,dp(58)))
            val coin=field(r,name.take(1),17,blue,true).apply {
                gravity=Gravity.CENTER; background=rounded(0xff263c56.toInt(),20)
                layoutParams=LinearLayout.LayoutParams(dp(34),dp(34))
            }
            val labels=column()
            r.addView(labels,LinearLayout.LayoutParams(0,-2,1f).apply { leftMargin=dp(9) })
            field(labels,name,14,white,true)
            val signal=field(labels,"ОЖИДАНИЕ",10,muted,true)
            val spark=SparkChart(this); r.addView(spark,LinearLayout.LayoutParams(dp(62),dp(31)))
            val value=field(r,"—",12,muted,true).apply { gravity=Gravity.END; layoutParams=LinearLayout.LayoutParams(dp(78),-2) }
            radarRows[name]=Triple(signal,value,spark)
            r.setOnClickListener { showAsset(name) }
        }
        val market=card()
        assetButton=action(market,symbol+" · Binance USDⓈ-M") { selectAsset() }
        dashboard=field(market,"",12,muted)
        action(market,"Переподключить Binance") { runtime.reconnectNow(); render() }
        chart=MarketChart(this); market.addView(chart,LinearLayout.LayoutParams(-1,dp(300)))
        val quality=card(); heading(quality,"КАЧЕСТВО СИГНАЛА · EMA-Q1")
        qualityDetails=field(quality,"Ожидание данных",13,white)
        val audits=card(); heading(audits,"ПРОВЕРЕННЫЕ СИГНАЛЫ · ВЫБРАННЫЙ АКТИВ")
        auditDetails=field(audits,"Нет проверок",12,muted)
        field(audits,"Одна запись на актив и минуту при включённых входах. Причина обновляется, если условия изменились до входа.",10,muted)
        // Positions
        panel=newPage()
        val positionEmpty=card()
        emptyPositions=field(positionEmpty,"Нет открытых позиций",14,muted)
        assets.forEach { name ->
            val box=card()
            val title=field(box,name,17,white,true)
            val detail=field(box,"Нет позиции",13,muted)
            action(box,"График") { showAsset(name); navigate(1) }
            tradeRows[name]=box to detail
        }
        // History
        panel=newPage()
        val summary=card(); heading(summary,"РЕАЛИЗОВАННЫЙ КАПИТАЛ")
        historyStats=metricRow(summary,listOf("Чистый PnL","Profit Factor","Просадка"))
        historyEquity=SparkChart(this); summary.addView(historyEquity,LinearLayout.LayoutParams(-1,dp(118)))
        field(summary,"Торговый капитал без пополнений, снятий и открытого PnL",10,muted)
        val result=card(); heading(result,"РЕЗУЛЬТАТЫ СДЕЛОК")
        val resultRow=row(); result.addView(resultRow)
        outcome=OutcomeChart(this); resultRow.addView(outcome,LinearLayout.LayoutParams(dp(124),dp(124)))
        val legend=column(); resultRow.addView(legend,LinearLayout.LayoutParams(0,-2,1f))
        outcomeLabels=field(legend,"Нет данных",12,white)
        val perAsset=card(); heading(perAsset,"СТАТИСТИКА ПО АКТИВАМ")
        assetStats=column(); perAsset.addView(assetStats)
        val funding=card(); heading(funding,"ДВИЖЕНИЕ СРЕДСТВ")
        fundingSummary=field(funding,"",13,white,true)
        fundingHistory=field(funding,"",12,muted)
        val journal=card(); heading(journal,"ЖУРНАЛ СДЕЛОК")
        historyList=column(); journal.addView(historyList)
        allHistoryButton=action(journal,"Показать ещё") { historyLimit+=30; renderedHistorySize=-1; render() }
        // Settings
        panel=newPage()
        val tracking=card(); heading(tracking,"ОТСЛЕЖИВАЕМЫЕ ПАРЫ")
        field(tracking,"Для диагностики начните с одной пары. Открытые позиции всегда остаются под наблюдением.",12,muted)
        action(tracking,"Выбрать пары",true) { chooseTrackedAssets() }
        val config=card(); heading(config,"ПАРАМЕТРЫ НОВЫХ СДЕЛОК")
        configLabel=field(config,"",14)
        action(config,"Изменить параметры",true) { editSettings() }
        val alerts=card(); heading(alerts,"ТОРГОВЫЕ УВЕДОМЛЕНИЯ")
        field(alerts,"Журнал записывает события независимо от разрешения Android.",12,muted)
        EventKind.entries.forEach { kind ->
            alerts.addView(Switch(this).apply {
                text=kind.label; textSize=14f; setTextColor(white)
                isChecked=runtime.events.enabled(kind)
                setPadding(0,dp(5),0,dp(5))
                setOnCheckedChangeListener { _,checked -> runtime.events.setEnabled(kind,checked) }
            })
        }
        field(alerts,"Трейлинг: уведомление при пересечении очередного шага 0,05 п.п. чистой прибыли.",11,muted)
        action(alerts,"Центр уведомлений",true) { showEvents() }
        action(alerts,"Системные настройки уведомлений") {
            try {
                startActivity(android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE,packageName))
            } catch(e:Exception) { Toast.makeText(this,e.message ?: "Настройки недоступны",Toast.LENGTH_SHORT).show() }
        }
        val storage=card(); heading(storage,"ЛОКАЛЬНОЕ ХРАНИЛИЩЕ")
        field(storage,"SQLite · баланс, позиции, история и SL",14,white,true)
        field(storage,"Восстановление при запуске. Новые входы включаются вручную.",12,muted)
        action(storage,"Создать резервную копию",true) { chooseBackupDestination(false) }
        action(storage,"Восстановить из файла") { chooseRestoreFile() }
        action(storage,"Экспорт копии до восстановления") { chooseBackupDestination(true) }
        field(storage,"Импорт заменяет локальные записи только после подтверждения. Текущие позиции должны быть закрыты, мониторинг остановлен.",11,muted)
        val model=card(); heading(model,"МОДЕЛЬ ВИРТУАЛЬНОГО ИСПОЛНЕНИЯ")
        field(model,"Проскальзывание 0,01% на сторону · расчётная поддерживающая маржа 0,5% · funding по наблюдаемому переходу периода",12,muted)
        field(model,"Оценка, не точное исполнение Binance. Funding может быть неполным после отключения.",11,muted)
        val performance=card(); heading(performance,"ДИАГНОСТИКА АВТОНОМНОСТИ")
        runtimeDetails=field(performance,"",12,muted)
        field(performance,"Расход аккумулятора зависит от сети и Android. Котировки открытых позиций не прореживаются.",11,muted)
        val about=card(); heading(about,"О ПРОГРАММЕ")
        field(about,"Crypto Assistant · v1.0.0-rc4",16,white,true)
        field(about,"Binance USDⓈ-M · EMA 9 / 21 / 50 · M1 + M5\nТолько виртуальная торговля",13,muted)
        val bar=row().apply { setBackgroundColor(surface); setPadding(dp(3),dp(5),dp(3),dp(5)) }
        root.addView(bar,LinearLayout.LayoutParams(-1,dp(64)))
        tabs.forEachIndexed { i,name ->
            val item=column().apply { gravity=Gravity.CENTER }
            val icon=NavIcon(this,i); item.addView(icon,LinearLayout.LayoutParams(dp(25),dp(25)))
            val text=field(item,name,10,muted,true).apply { gravity=Gravity.CENTER }
            bar.addView(item,LinearLayout.LayoutParams(0,-1,1f))
            nav.add(Triple(item,icon,text))
            item.setOnClickListener { navigate(i) }
        }
        navigate(savedInstanceState?.getInt("tab",0)?.coerceIn(0,4) ?: 0)
        if(intent.action=="com.cryptoassistant.scalper.OPEN_EVENTS") showEvents()
    }
    override fun onNewIntent(intent:android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if(intent.action=="com.cryptoassistant.scalper.OPEN_EVENTS") showEvents()
    }
    private fun showEvents() {
        if(isFinishing || isDestroyed) return
        eventDialog?.dismiss()
        val container=column().apply { setBackgroundColor(bg); setPadding(dp(12),dp(8),dp(12),dp(12)) }
        val summary=field(container,"",12,muted)
        val filters=Spinner(this)
        val kinds=listOf("Все события")+EventKind.entries.map { it.label }
        filters.adapter=ArrayAdapter(this,android.R.layout.simple_spinner_dropdown_item,kinds)
        container.addView(filters)
        val eventList=column()
        container.addView(eventList)
        var limit=50
        fun fill() {
            eventList.removeAllViews()
            summary.text=(if(runtime.events.allowed()) "Уведомления Android разрешены" else "Системные уведомления отключены")+"\nЖурнал сохраняется локально."
            runtime.events.journalError?.let { summary.text=summary.text.toString()+"\n"+it }
            try {
                val records=runtime.events.recent(limit)
                val filter=EventKind.entries.getOrNull(filters.selectedItemPosition-1)
                val shown=records.filter { filter==null || it.event.kind==filter }
                if(shown.isEmpty()) field(eventList,"Нет событий",14,muted)
                shown.forEach { record ->
                    val e=record.event
                    val box=card(eventList)
                    val tint=when(e.kind) { EventKind.TP,EventKind.PROFIT_SL->green; EventKind.SL,EventKind.LIQUIDATION,EventKind.ERROR->red; else->blue }
                    field(box,e.title,15,tint,true)
                    field(box,e.body,13,white)
                    field(box,java.text.SimpleDateFormat("dd.MM.yyyy HH:mm:ss",Locale.getDefault()).format(java.util.Date(e.time)),11,muted)
                }
                if(records.size==limit && limit<10000) action(eventList,"Показать более ранние") { limit=(limit+50).coerceAtMost(10000); fill() }
            } catch(e:Exception) { field(eventList,e.message ?: "Ошибка чтения журнала",13,red) }
        }
        filters.onItemSelectedListener=object:android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent:android.widget.AdapterView<*>?,view:View?,position:Int,id:Long) { fill() }
            override fun onNothingSelected(parent:android.widget.AdapterView<*>?) {}
        }
        val view=ScrollView(this).apply { addView(container) }
        eventDialog=AlertDialog.Builder(this).setTitle("Центр уведомлений").setView(view)
            .setNeutralButton("Обновить",null).setPositiveButton("Закрыть",null).create()
        eventDialog?.setOnShowListener {
            eventDialog?.getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener { fill() }
            fill()
        }
        eventDialog?.show()
    }
    private fun navigate(index:Int) {
        tab=index; pageTitle.text=tabs[index]
        scroll.removeAllViews(); scroll.addView(pages[index]); scroll.scrollTo(0,0)
        nav.forEachIndexed { i,(item,icon,text) ->
            icon.tint=if(i==index) blue else muted; text.setTextColor(icon.tint)
            item.background=if(i==index) rounded(0xff20334a.toInt(),12) else null
        }
        render()
    }
    override fun onSaveInstanceState(outState:Bundle) { outState.putInt("tab",tab); super.onSaveInstanceState(outState) }
    override fun onBackPressed() { if(tab!=0) navigate(0) else super.onBackPressed() }
    private fun chooseBackupDestination(previous:Boolean) {
        if(previous && !runtime.hasPreviousBackup()) {
            Toast.makeText(this,"Предыдущей копии пока нет",Toast.LENGTH_SHORT).show(); return
        }
        try {
            val stamp=java.text.SimpleDateFormat("yyyyMMdd-HHmmss",Locale.US).format(java.util.Date())
            startActivityForResult(android.content.Intent(android.content.Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(android.content.Intent.CATEGORY_OPENABLE).setType("application/json")
                .putExtra(android.content.Intent.EXTRA_TITLE,if(previous) "crypto-assistant-before-restore-"+stamp+".json" else "crypto-assistant-"+stamp+".json"),
                if(previous) 212 else 210)
        } catch(e:Exception) { backupError(e) }
    }
    private fun chooseRestoreFile() {
        if(runtime.running || runtime.activeCount>0) {
            Toast.makeText(this,"Сначала завершите позиции и остановите мониторинг",Toast.LENGTH_LONG).show(); return
        }
        try {
            startActivityForResult(android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(android.content.Intent.CATEGORY_OPENABLE).setType("application/json"),211)
        } catch(e:Exception) { backupError(e) }
    }
    private fun backupError(e:Exception) {
        if(!isFinishing && !isDestroyed) AlertDialog.Builder(this).setTitle("Ошибка резервного копирования")
            .setMessage(e.message ?: e.javaClass.simpleName).setPositiveButton("OK",null).show()
    }
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:android.content.Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        if(resultCode!=RESULT_OK) return
        val uri=data?.data ?: return
        when(requestCode) {
            210,212 -> {
                try {
                    val bytes=if(requestCode==212) runtime.previousBackup() else runtime.exportBackup()
                    kotlin.concurrent.thread {
                        try {
                            contentResolver.openOutputStream(uri,"wt")!!.use { it.write(bytes) }
                            runOnUiThread { if(!isDestroyed) Toast.makeText(this,"Резервная копия сохранена",Toast.LENGTH_LONG).show() }
                        } catch(e:Exception) { runOnUiThread { backupError(e) } }
                    }
                } catch(e:Exception) { backupError(e) }
            }
            211 -> {
                val symbols=assets.toSet()
                kotlin.concurrent.thread {
                    try {
                        val bytes=contentResolver.openInputStream(uri)!!.use { BackupCodec.read(it) }
                        val backup=BackupCodec.decode(bytes,symbols)
                        runOnUiThread {
                            if(isFinishing || isDestroyed) return@runOnUiThread
                            val snap=backup.snapshot
                            val date=java.text.SimpleDateFormat("dd.MM.yyyy HH:mm",Locale.getDefault()).format(java.util.Date(backup.createdAt))
                            AlertDialog.Builder(this).setTitle("Восстановить резервную копию?")
                                .setMessage("Копия: "+date+"\nБаланс: "+money(snap.balance)+" USDT\nСделки: "+snap.trades.size+"\nОткрытые позиции: "+snap.positions.size+"\nОперации средств: "+snap.cashFlows.size+"\n\nТекущая база будет заменена. Перед импортом прежние данные сохранятся отдельно.")
                                .setNegativeButton("Отмена",null).setPositiveButton("Восстановить") { _,_ ->
                                    try {
                                        runtime.restoreBackup(backup)
                                        renderedHistorySize=-1
                                        render()
                                        if(runtime.activeCount>0) sendService(TradingService.ACTION_START)
                                        Toast.makeText(this,"Копия восстановлена. Новые входы отключены.",Toast.LENGTH_LONG).show()
                                    } catch(e:Exception) { backupError(e) }
                                }.show()
                        }
                    } catch(e:Exception) { runOnUiThread { backupError(e) } }
                }
            }
        }
    }
    private fun chooseTrackedAssets() {
        val checked=assets.map { it in runtime.selectedAssets }.toBooleanArray()
        val dialog=AlertDialog.Builder(this).setTitle("Отслеживаемые пары")
            .setMultiChoiceItems(assets.toTypedArray(),checked) { _,i,value -> checked[i]=value }
            .setNegativeButton("Отмена",null).setPositiveButton("Применить",null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val names=assets.filterIndexed { i,_->checked[i] }.toSet()
                if(names.isEmpty()) {
                    Toast.makeText(this,"Выберите хотя бы одну пару",Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                runtime.setTrackedAssets(names)
                if(symbol !in runtime.monitoredAssets) showAsset(names.first())
                render(); dialog.dismiss()
            }
        }
        dialog.show()
    }
    private fun showAsset(name: String) {
        symbol=name
        prefs.edit().putString("symbol",symbol).apply()
        assetButton.text=symbol+" · Binance USDⓈ-M"
        render()
    }
    private fun selectAsset() {
        AlertDialog.Builder(this).setTitle("График торговой пары")
            .setSingleChoiceItems(assets.toTypedArray(),assets.indexOf(symbol)) { dialog,index ->
                showAsset(assets[index]); dialog.dismiss()
            }.setNegativeButton("Отмена",null).show()
    }
    private fun editFunds(deposit:Boolean) {
        if(!storageReady || storageError!=null) return
        val form=column().apply { setPadding(dp(20),dp(12),dp(20),dp(8)) }
        field(form,if(deposit) "Виртуальное пополнение. История сделок не меняется." else "Свободная маржа: "+money(account.available)+" USDT",13,muted)
        val amount=EditText(this).apply {
            inputType=InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            hint="Сумма USDT"; form.addView(this)
        }
        val dialog=AlertDialog.Builder(this).setTitle(if(deposit) "Пополнить счёт" else "Снять средства")
            .setView(form).setNegativeButton("Отмена",null).setPositiveButton("Подтвердить",null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val value=amount.text.toString().replace(',','.').toDoubleOrNull()
                if(value==null || !value.isFinite() || value<0.01 || value>1_000_000_000) {
                    amount.error="Введите сумму от 0.01 до 1 млрд USDT"
                    return@setOnClickListener
                }
                try {
                    if(!account.adjustFunds(if(deposit) value else -value,System.currentTimeMillis())) {
                        amount.error="Недостаточно свободных средств"
                        return@setOnClickListener
                    }
                    render(); dialog.dismiss()
                } catch(e:Exception) {
                    runtime.setEntries(false)
                    serviceError="Ошибка сохранения операции: "+(e.message ?: e.javaClass.simpleName)
                    Toast.makeText(this,"Операция не подтверждена",Toast.LENGTH_LONG).show()
                    dialog.dismiss(); render()
                }
            }
        }
        dialog.show()
    }
    private fun editSettings() {
        val s = engine.settings
        val form = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32,16,32,16) }
        val names = listOf("Маржа (USDT)","Плечо (1–20)","Комиссия за сторону (%)",
            "Цель чистой прибыли (%)","Начальный чистый убыток (%)","Активация безубытка (%)",
            "Дистанция трейлинга (%)","Максимальный спред (%)")
        val values = listOf(s.margin,s.leverage.toDouble(),s.fee*100,s.target*100,s.initialLoss*100,
            s.activation*100,s.trailGap*100,s.maxSpread*100)
        val fields = names.mapIndexed { i, name ->
            form.addView(TextView(this).apply { text = name })
            EditText(this).apply {
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                setText(if(i==1) s.leverage.toString() else fmt(values[i]))
                form.addView(this)
            }
        }
        val dialog = AlertDialog.Builder(this).setTitle("Параметры новых сделок")
            .setView(ScrollView(this).apply { addView(form) })
            .setNegativeButton("Отмена",null).setPositiveButton("Сохранить",null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                try {
                    val v = fields.map { it.text.toString().replace(',','.').toDouble() }
                    require(v.all { it.isFinite() } && v[1] == v[1].toInt().toDouble())
                    require(v[0] <= engine.balance)
                    val next = Settings(v[0],v[1].toInt(),v[2]/100,v[3]/100,v[4]/100,v[5]/100,v[6]/100,v[7]/100)
                    runtime.updateSettings(next)
                    render()
                    dialog.dismiss()
                } catch (_: Exception) {
                    Toast.makeText(this,"Проверьте параметры: цель > активации ≥ дистанции > 0; SL должен превышать комиссии и допустимый спред",Toast.LENGTH_LONG).show()
                }
            }
        }
        dialog.show()
    }
    private fun fmt(v: Double) = String.format(Locale.US,"%.4f",v)
    private fun money(v:Double)=String.format(Locale.US,"%.2f",v)
    private fun signed(v:Double)=String.format(Locale.US,"%+.2f",v)
    private fun executionDetails(p:Position):String {
        if(p.maintenanceRate==0.0) return "\nМодель исполнения: прежняя"
        return "\nРасчётная ликвидация: "+(p.liquidationPrice()?.let { fmt(it) } ?: "—")+
            "\nFunding (оценка): "+fmt(p.funding)+" USDT"+
            (if(p.fundingIncomplete || (p.nextFunding>0 && p.nextFunding<=runtime.exchangeNow())) " · неполные данные" else "")+
            "\nПроскальзывание входа: "+fmt(p.entrySlippage)+" USDT"
    }
    private fun refreshSummary() {
        val a=account
        val trades=a.history
        if(summaryAccount===a && summarySize==trades.size && summaryFlows==a.cashFlows.size) return
        if(summaryAccount!==a) renderedHistorySize=-1
        summaryAccount=a; summarySize=trades.size; summaryFlows=a.cashFlows.size
        summaryWins=trades.count { it.net>0 }
        summaryNet=trades.sumOf { it.net }
        summaryFees=trades.sumOf { it.fee }
        val base=a.balance-summaryNet-a.netFunding
        summaryEquity=if(storageReady) trades.runningFold(base) { v,t -> v+t.net } else emptyList()
        summaryPlot=RuntimePolicy.chartSample(summaryEquity)
    }
    private fun render() {
        val now=runtime.exchangeNow()
        val q=latest; val p=engine.position
        val fresh=q!=null && now-q.time in 0..3000
        val ready=fresh && selected.historyReady && engine.m1.ready && engine.m5.ready && now-marketAt in 0..5000 && engine.mark?.let { now-it.time in 0..5000 }==true
        val closed=engine.history
        refreshSummary()
        val wins=summaryWins
        val total=summaryNet
        val count=runtime.activeCount
        (emptyPositions.parent as View).visibility=if(count==0) View.VISIBLE else View.GONE
        val dataReady=runtime.readyCount(now)
        val monitored=runtime.monitoredAssets
        trackingLabel.text="Наблюдение: "+monitored.size+" · "+runtime.selectedAssets.joinToString(", ")
            +(if(monitored.size>runtime.selectedAssets.size) " · + открытые позиции" else "")
        headerStatus.text=if(storageError!=null || serviceError!=null) "ОШИБКА" else if(runtime.running) "● "+dataReady+"/"+monitored.size else "● OFF"
        headerStatus.setTextColor(if(storageError!=null || serviceError!=null) red else if(runtime.running && dataReady==monitored.size) green else muted)
        accountValue.text=if(storageReady) money(account.balance)+" USDT" else "—"
        accountDelta.text=if(storageReady) "Торговый итог "+signed(total)+" USDT" else "—"
        accountDelta.setTextColor(if(total>=0) green else red)
        metrics[0].text=closed.size.toString()
        metrics[1].text=wins.toString(); metrics[1].setTextColor(green)
        metrics[2].text=if(closed.isEmpty()) "—" else String.format(Locale.US,"%.1f%%",wins*100.0/closed.size)
        val equity=summaryEquity
        depositButton.isEnabled=storageReady && storageError==null
        withdrawButton.isEnabled=storageReady && storageError==null && account.available>=0.01
        if(tab==3 && fundingKey!=(account to account.cashFlows.size)) {
            fundingKey=account to account.cashFlows.size
            val flows=account.cashFlows
            fundingSummary.text="Пополнено "+money(flows.filter { it.amount>0 }.sumOf { it.amount })+" USDT\nСнято "+money(-flows.filter { it.amount<0 }.sumOf { it.amount })+" USDT"
            fundingHistory.text=if(flows.isEmpty()) "Операций нет" else flows.takeLast(10).asReversed().joinToString("\n") {
                val date=java.text.SimpleDateFormat("dd.MM HH:mm",Locale.getDefault()).format(java.util.Date(it.time))
                date+"  ·  "+signed(it.amount)+" USDT"
            }
        }
        if(tab==0) overviewEquity.update(summaryPlot,if(total>=0) green else red)
        stats.text="Позиции "+count+"/"+assets.size+"   ·   Резерв "+money(account.reserved)+" USDT\nСвободно "+money(account.available)+" USDT   ·   Комиссии "+money(summaryFees)
        toggle.isEnabled=runtime.running && storageReady && storageError==null
        toggle.text=if(runtime.autoEntries) "Пауза новых входов" else "Включить виртуальные входы"
        serviceButton.text=if(runtime.running) "Остановить мониторинг" else "Запустить мониторинг"
        recent.text=if(closed.isEmpty()) "Нет завершённых сделок" else closed.takeLast(5).asReversed().joinToString("\n") { it.symbol+"  ·  "+it.side.name+"  ·  "+it.reason+"  ·  "+signed(it.net)+" USDT" }
        if(tab==1 || tab==2) markets.forEach { (name,m) ->
            val mq=m.latest; val mp=m.engine.position
            val valid=mq!=null && now-mq.time in 0..3000
            val marketReady=valid && m.historyReady && now-m.marketAt in 0..5000 && m.engine.m1.ready && m.engine.m5.ready
            val rate=if(mp!=null && mq!=null && valid) mp.netRate(mq.exit(mp.side)) else null
            val direction=if(name !in monitored) "ВЫКЛ" else if(mp!=null) mp.side.name else if(marketReady) m.engine.signal()?.name ?: "НЕТ СИГНАЛА" else "ОЖИДАНИЕ"
            val (signal,value,spark)=radarRows.getValue(name)
            signal.text=(if(name==symbol) "▸ " else "")+direction
            signal.setTextColor(when(direction) { "LONG"->green; "SHORT"->red; else->muted })
            value.text=if(rate!=null) String.format(Locale.US,"%+.2f%%",rate*100) else if(valid && mq!=null) fmt((mq.bid+mq.ask)/2) else "—"
            value.setTextColor(if(rate!=null) { if(rate>=0) green else red } else muted)
            if(tab==1) {
                val prices=m.engine.m1.chartPoints(if(marketReady) m.liveCandle else null,30).map { it.candle.close }
                spark.update(prices,if(!marketReady) muted else if(prices.size<2 || prices.last()>=prices.first()) green else red)
            }
            val (box,detail)=tradeRows.getValue(name)
            box.visibility=if(mp!=null) View.VISIBLE else View.GONE
            if(mp!=null) {
                detail.text=mp.side.name+"   ·   "+(if(rate==null) "Нет свежей цены" else String.format(Locale.US,"%+.3f%%",rate*100))+"\nВход "+fmt(mp.entry)+"   ·   ×"+mp.settings.leverage+"\nSL "+fmt(mp.stopPrice())+" ("+fmt(mp.stopNet*100)+"%)\nTP "+fmt(mp.targetPrice())+"   ·   Маржа "+money(mp.settings.margin)+" USDT\nЧистый PnL "+(if(rate==null) "—" else signed(rate*mp.nominal)+" USDT")+executionDetails(mp)
                detail.setTextColor(if(rate==null) muted else if(rate>=0) green else red)
            }
        }
        dashboard.text=buildString {
            storageError?.let { appendLine(it+" · новые входы заблокированы") }
            serviceError?.let { appendLine(it) }
            appendLine(if(ready) "● Данные актуальны" else "○ Ожидание данных")
            appendLine(runtime.connectionStatus(symbol))
            appendLine("Bid / Ask: "+(if(fresh && q!=null) fmt(q.bid)+" / "+fmt(q.ask) else "—"))
            val mark=engine.mark?.takeIf { now-it.time in 0..5000 }
            appendLine("Mark Price: "+(mark?.let { fmt(it.price) } ?: "—")+" · Funding "+(mark?.let { fmt(it.rate*100)+"%" } ?: "—"))
            append("Сигнал: "+(if(ready) engine.signal()?.name ?: "НЕТ" else "ОЖИДАНИЕ"))
        }
        if(tab==1) {
            chart.update(symbol,engine.m1.chartPoints(if(ready) liveCandle else null),q,p,fresh)
            val assessment=engine.assessment()
            val decision=engine.lastDecision?.takeIf { it.bar+60_000L==(now/60_000L)*60_000L }
            qualityDetails.text=buildString {
                appendLine(if(!ready) "Ожидание актуальных данных" else assessment.reason.label)
                if(ready) {
                    appendLine("Направление: "+(assessment.side?.name ?: "—"))
                    appendLine("Объём: "+fmt(assessment.volumeRatio)+"× среднего")
                    appendLine("Эффективность движения: "+money(assessment.efficiency*100)+"%")
                    appendLine("Диапазон 5 свечей: "+fmt(assessment.rangeRate*100)+"%")
                    appendLine("Расстояние до EMA 9: "+fmt(assessment.extension*100)+"%")
                }
                append(if(!runtime.autoEntries) "Входы отключены" else if(p!=null) "Сопровождение позиции" else decision?.reason?.label ?: "Ожидание проверки")
            }
            val audit=runtime.signalAudit
            val key=symbol+":"+audit.revision+":"+audit.error
            if(key!=auditKey) {
                auditKey=key
                auditDetails.text=try {
                    val counts=audit.counts(symbol)
                    val entered=counts[SignalReason.ENTERED] ?: 0
                    val total=counts.values.sum()
                    "Проверено: "+total+"  ·  Входов: "+entered+"  ·  Отклонено: "+(total-entered)+"\n"+
                        counts.filterKeys { it!=SignalReason.ENTERED }.entries.sortedByDescending { it.value }
                            .joinToString("\n") { it.key.label+": "+it.value }+
                        (audit.error?.let { "\nОшибка журнала: "+it } ?: "")
                } catch(e:Exception) { "Журнал недоступен: "+(e.message ?: e.javaClass.simpleName) }
            }
        }
        if(p==null) {
            positionValue.text="Нет позиции · "+symbol; positionValue.setTextColor(muted)
            positionInfo.text=if(runtime.autoEntries) "Поиск точки входа" else "Автоматические входы отключены"
            progress.visibility=View.GONE; progressText.text=""
        } else {
            val rate=if(q!=null && fresh) p.netRate(q.exit(p.side)) else null
            positionValue.text=p.side.name+"  "+symbol+"  "+(if(rate==null) "—" else String.format(Locale.US,"%+.2f%%",rate*100))
            positionValue.setTextColor(if(rate==null) muted else if(rate>=0) green else red)
            positionInfo.text="Чистая прибыль: "+(if(rate==null) "—" else signed(rate*p.nominal)+" USDT")+"\nВход "+fmt(p.entry)+"   ·   ×"+p.settings.leverage+"\nSL "+fmt(p.stopPrice())+"   ·   TP "+fmt(p.targetPrice())+executionDetails(p)
            progress.visibility=View.VISIBLE
            progress.progress=if(rate==null) 0 else ((rate/p.settings.target).coerceIn(0.0,1.0)*1000).toInt()
            progressText.text="SL "+fmt(p.stopNet*100)+"%    /    TP +"+fmt(p.settings.target*100)+"%"
        }
        if(tab==4) {
            runtimeDetails.text="Котировок получено: "+runtime.receivedQuotes()+"\nПереподключений: "+runtime.reconnectCount()+
                "\nАктивы с актуальными данными: "+dataReady+"/"+monitored.size+
                "\nWebSocket: 2 общих потока\nREST: до 3 одновременных загрузок\nИстория свечей: до 300 на интервал"
        }
        val s=engine.settings
        configLabel.text="EMA 9 / 21 / 50 · M1 + M5\nЦель +"+fmt(s.target*100)+"%   ·   SL −"+fmt(s.initialLoss*100)+"%\nБезубыток +"+fmt(s.activation*100)+"%\nДистанция трейлинга "+fmt(s.trailGap*100)+"%\nМаржа "+money(s.margin)+" USDT   ·   ×"+s.leverage+"\nКомиссия "+fmt(s.fee*100)+"%/сторона\nМакс. спред "+fmt(s.maxSpread*100)+"%"
        if(tab==3 && renderedHistorySize!=closed.size) {
            renderedHistorySize=closed.size
            historyEquity.update(summaryPlot,if(total>=0) green else red)
            val profit=closed.filter { it.net>0 }.sumOf { it.net }
            val loss=-closed.filter { it.net<0 }.sumOf { it.net }
            var peak=equity.firstOrNull() ?: 0.0; var dd=0.0
            equity.forEach { v -> peak=maxOf(peak,v); if(peak>0) dd=maxOf(dd,(peak-v)/peak) }
            historyStats[0].text=signed(total); historyStats[0].setTextColor(if(total>=0) green else red)
            historyStats[1].text=if(loss>0) money(profit/loss) else if(profit>0) "∞" else "—"
            historyStats[2].text=String.format(Locale.US,"%.2f%%",dd*100)
            val tp=closed.count { it.reason=="TP" }
            val trail=closed.count { it.reason=="SL" && it.net>0 }
            val be=closed.count { it.reason=="SL" && it.net==0.0 }
            val stop=closed.size-tp-trail-be
            outcome.update(listOf(tp,trail,be,stop))
            outcomeLabels.text="TP  "+tp+"\nПрибыльный SL  "+trail+"\nБезубыток  "+be+"\nУбыточный / прочие  "+stop
            assetStats.removeAllViews()
            assets.forEach { name ->
                val trades=closed.filter { it.symbol==name }
                val result=trades.sumOf { it.net }
                val r=row(); assetStats.addView(r)
                field(r,name,13,white,true).layoutParams=LinearLayout.LayoutParams(0,-2,1f)
                field(r,trades.size.toString()+" сдел.   "+signed(result)+" USDT",12,if(result>=0) green else red)
                line(assetStats)
            }
            historyList.removeAllViews()
            if(closed.isEmpty()) field(historyList,"Нет завершённых сделок",13,muted)
            closed.asReversed().take(historyLimit).forEach { t ->
                val r=row(); historyList.addView(r)
                field(r,t.symbol+" · "+t.side.name,13,white,true).layoutParams=LinearLayout.LayoutParams(0,-2,1f)
                field(r,signed(t.net)+" USDT",13,if(t.net>=0) green else red,true)
                val date=if(t.closedAt>0) java.text.SimpleDateFormat("dd.MM HH:mm",Locale.getDefault()).format(java.util.Date(t.closedAt)) else "—"
                field(historyList,t.reason+" · "+date+" · Комиссия "+fmt(t.fee),11,muted)
                field(historyList,"Funding "+fmt(t.funding)+" · Проскальзывание "+fmt(t.slippageCost)+" USDT"+(if(t.fundingIncomplete) " · funding неполный" else "")+(if(t.liquidationAdjustment!=0.0) " · корректировка изолированной маржи "+fmt(t.liquidationAdjustment) else ""),11,muted)
                line(historyList)
            }
            allHistoryButton.visibility=if(closed.size>historyLimit) View.VISIBLE else View.GONE
        }
    }
    private fun sendService(action:String) {
        try {
            if(action==TradingService.ACTION_STOP && runtime.activeCount>0) {
                runtime.setEntries(false)
                Toast.makeText(this,"Новые входы отключены. Сначала дождитесь закрытия позиций.",Toast.LENGTH_LONG).show()
                return
            }
            val intent=android.content.Intent(this,TradingService::class.java).setAction(action)
            if(action==TradingService.ACTION_START) startForegroundService(intent) else startService(intent)
            serviceError=null
        } catch(e:Exception) { serviceError="Сервис: "+(e.message ?: e.javaClass.simpleName) }
    }
    override fun onStart() {
        super.onStart()
        visible=true
        if(!runtime.running && prefs.getBoolean("monitoring",true) && storageReady) sendService(TradingService.ACTION_START)
        handler.post(ticker)
        if(android.os.Build.VERSION.SDK_INT>=33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED &&
            !prefs.getBoolean("notificationAsked",false)) {
            prefs.edit().putBoolean("notificationAsked",true).apply()
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS),101)
        }
    }
    override fun onStop() {
        visible=false
        handler.removeCallbacksAndMessages(null)
        super.onStop()
    }
}
