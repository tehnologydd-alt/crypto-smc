package com.cryptoassistant.scalper

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONObject

class SqlLedger(context: Context, databaseName:String="scalper-ledger.db"): SQLiteOpenHelper(context.applicationContext,databaseName,null,4), LedgerStore {
    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.execSQL("PRAGMA synchronous=FULL")
    }
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE account (id INTEGER PRIMARY KEY CHECK(id=1), balance REAL NOT NULL)")
        db.execSQL("INSERT INTO account(id,balance) VALUES(1,100.0)")
        db.execSQL("CREATE TABLE positions (symbol TEXT PRIMARY KEY, payload TEXT NOT NULL, used_bar INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE used_bars (symbol TEXT PRIMARY KEY, bar INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE trades (id INTEGER PRIMARY KEY AUTOINCREMENT, symbol TEXT NOT NULL, side TEXT NOT NULL, entry REAL NOT NULL, exit REAL NOT NULL, net REAL NOT NULL, fee REAL NOT NULL, reason TEXT NOT NULL, opened_at INTEGER NOT NULL, closed_at INTEGER NOT NULL, execution TEXT NOT NULL DEFAULT '{}')")
        createCashFlows(db)
        createMetadata(db)
    }
    override fun onUpgrade(db: SQLiteDatabase,oldVersion: Int,newVersion: Int) {
        require(oldVersion in 1..3 && newVersion==4)
        if(oldVersion==1) createCashFlows(db)
        if(oldVersion<3) createMetadata(db)
        db.execSQL("ALTER TABLE trades ADD COLUMN execution TEXT NOT NULL DEFAULT '{}'")
    }
    private fun createCashFlows(db:SQLiteDatabase) {
        db.execSQL("CREATE TABLE cash_flows (id INTEGER PRIMARY KEY AUTOINCREMENT, amount REAL NOT NULL, time INTEGER NOT NULL)")
    }
    private fun createMetadata(db:SQLiteDatabase) {
        db.execSQL("CREATE TABLE metadata (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
    }
    fun loadSettings(): Settings? = readableDatabase.rawQuery("SELECT value FROM metadata WHERE key='settings'",null).use {
        if(it.moveToFirst()) BackupCodec.settings(JSONObject(it.getString(0))) else null
    }
    private fun putSettings(db:SQLiteDatabase,s:Settings) {
        check(db.insertWithOnConflict("metadata",null,ContentValues().apply {
            put("key","settings"); put("value",BackupCodec.settingsJson(s).toString())
        },SQLiteDatabase.CONFLICT_REPLACE)!=-1L)
    }
    fun saveSettings(s:Settings)=transaction { putSettings(it,s) }
    fun replaceFromBackup(snapshot:LedgerSnapshot,settings:Settings)=transaction { db ->
        db.delete("positions",null,null)
        db.delete("used_bars",null,null)
        db.delete("trades",null,null)
        db.delete("cash_flows",null,null)
        check(db.update("account",ContentValues().apply { put("balance",snapshot.balance) },"id=1",null)==1)
        snapshot.positions.forEach { saved ->
            db.insertOrThrow("positions",null,ContentValues().apply {
                put("symbol",saved.symbol); put("payload",encode(saved.position)); put("used_bar",saved.usedBar)
            })
        }
        snapshot.usedBars.forEach { (symbol,bar) -> writeBar(db,symbol,bar) }
        snapshot.trades.forEach { trade -> insertTrade(db,trade) }
        snapshot.cashFlows.forEach { flow ->
            db.insertOrThrow("cash_flows",null,ContentValues().apply { put("amount",flow.amount); put("time",flow.time) })
        }
        putSettings(db,settings)
    }
    private fun encode(p: Position): String {
        val s=p.settings
        return JSONObject().put("side",p.side.name).put("entry",p.entry).put("quantity",p.quantity)
            .put("openedAt",p.openedAt).put("stopNet",p.stopNet)
            .put("peakNet",if(p.peakNet.isFinite()) p.peakNet else JSONObject.NULL)
            .put("margin",s.margin).put("leverage",s.leverage).put("fee",s.fee).put("target",s.target)
            .put("initialLoss",s.initialLoss).put("activation",s.activation).put("trailGap",s.trailGap)
            .put("maxSpread",s.maxSpread).put("slippage",p.slippage).put("maintenanceRate",p.maintenanceRate)
            .put("entrySlippage",p.entrySlippage).put("funding",p.funding).put("nextFunding",p.nextFunding)
            .put("fundingIncomplete",p.fundingIncomplete).toString()
    }
    private fun decode(raw: String): Position {
        val o=JSONObject(raw)
        val s=Settings(o.getDouble("margin"),o.getInt("leverage"),o.getDouble("fee"),o.getDouble("target"),
            o.getDouble("initialLoss"),o.getDouble("activation"),o.getDouble("trailGap"),o.getDouble("maxSpread"))
        return Position(Side.valueOf(o.getString("side")),o.getDouble("entry"),o.getDouble("quantity"),s,
            o.getLong("openedAt"),o.getDouble("stopNet"),if(o.isNull("peakNet")) Double.NEGATIVE_INFINITY else o.getDouble("peakNet"),o.optDouble("slippage",0.0),o.optDouble("maintenanceRate",0.0),
            o.optDouble("entrySlippage",0.0),o.optDouble("funding",0.0),o.optLong("nextFunding",0L),o.optBoolean("fundingIncomplete",false))
    }
    private fun transaction(action: (SQLiteDatabase)->Unit) {
        val db=writableDatabase
        db.beginTransaction()
        try { action(db); db.setTransactionSuccessful() } finally { db.endTransaction() }
    }
    private fun writeBar(db: SQLiteDatabase,symbol: String,bar: Long) {
        val v=ContentValues().apply { put("symbol",symbol); put("bar",bar) }
        check(db.insertWithOnConflict("used_bars",null,v,SQLiteDatabase.CONFLICT_REPLACE)!=-1L)
    }
    override fun load(): LedgerSnapshot {
        val db=readableDatabase
        val balance=db.rawQuery("SELECT balance FROM account WHERE id=1",null).use { c ->
            check(c.moveToFirst()); c.getDouble(0)
        }
        val positions=db.rawQuery("SELECT symbol,payload,used_bar FROM positions",null).use { c ->
            buildList { while(c.moveToNext()) add(SavedPosition(c.getString(0),decode(c.getString(1)),c.getLong(2))) }
        }
        val trades=db.rawQuery("SELECT side,entry,exit,net,fee,reason,symbol,opened_at,closed_at,execution FROM trades ORDER BY id",null).use { c ->
            buildList { while(c.moveToNext()) add(Trade(Side.valueOf(c.getString(0)),c.getDouble(1),c.getDouble(2),
                c.getDouble(3),c.getDouble(4),c.getString(5),c.getString(6),c.getLong(7),c.getLong(8)).let { t -> BackupCodec.withExecution(t,JSONObject(c.getString(9))) }) }
        }
        val bars=db.rawQuery("SELECT symbol,bar FROM used_bars",null).use { c ->
            buildMap { while(c.moveToNext()) put(c.getString(0),c.getLong(1)) }
        }
        val flows=db.rawQuery("SELECT amount,time FROM cash_flows ORDER BY id",null).use { c ->
            buildList { while(c.moveToNext()) add(CashFlow(c.getDouble(0),c.getLong(1))) }
        }
        return LedgerSnapshot(balance,trades,positions,bars,flows)
    }
    override fun cashFlow(flow: CashFlow,balance: Double)=transaction { db ->
        db.insertOrThrow("cash_flows",null,ContentValues().apply { put("amount",flow.amount); put("time",flow.time) })
        check(db.update("account",ContentValues().apply { put("balance",balance) },"id=1",null)==1)
    }
    override fun open(saved: SavedPosition) = transaction { db ->
        val v=ContentValues().apply { put("symbol",saved.symbol); put("payload",encode(saved.position)); put("used_bar",saved.usedBar) }
        db.insertOrThrow("positions",null,v)
        writeBar(db,saved.symbol,saved.usedBar)
    }
    override fun trail(saved: SavedPosition) = transaction { db ->
        val v=ContentValues().apply { put("payload",encode(saved.position)) }
        check(db.update("positions",v,"symbol=?",arrayOf(saved.symbol))==1)
    }
    private fun insertTrade(db:SQLiteDatabase,trade:Trade) {
        val t=ContentValues().apply {
            put("symbol",trade.symbol); put("side",trade.side.name); put("entry",trade.entry); put("exit",trade.exit)
            put("net",trade.net); put("fee",trade.fee); put("reason",trade.reason)
            put("opened_at",trade.openedAt); put("closed_at",trade.closedAt)
            put("execution",BackupCodec.executionJson(trade).toString())
        }
        db.insertOrThrow("trades",null,t)
    }
    override fun close(trade: Trade,balance: Double,usedBar: Long) = transaction { db ->
        check(db.delete("positions","symbol=?",arrayOf(trade.symbol))==1)
        insertTrade(db,trade)
        check(db.update("account",ContentValues().apply { put("balance",balance) },"id=1",null)==1)
        writeBar(db,trade.symbol,usedBar)
    }
}
