package com.cryptoassistant.scalper

import android.database.sqlite.SQLiteDatabase
import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LedgerIntegrationTest {
    private val context get()=InstrumentationRegistry.getInstrumentation().targetContext
    private fun withDatabase(block:(String)->Unit) {
        val name="qa-"+java.util.UUID.randomUUID()+".db"
        try { block(name) } finally { context.deleteDatabase(name) }
    }
    @Test fun migrateOriginalLedgerWithoutLosingHistory()=withDatabase { name ->
        context.openOrCreateDatabase(name,Context.MODE_PRIVATE,null).use { db ->
            db.execSQL("CREATE TABLE account (id INTEGER PRIMARY KEY CHECK(id=1), balance REAL NOT NULL)")
            db.execSQL("INSERT INTO account VALUES(1,102)")
            db.execSQL("CREATE TABLE positions (symbol TEXT PRIMARY KEY, payload TEXT NOT NULL, used_bar INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE used_bars (symbol TEXT PRIMARY KEY, bar INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE trades (id INTEGER PRIMARY KEY AUTOINCREMENT, symbol TEXT NOT NULL, side TEXT NOT NULL, entry REAL NOT NULL, exit REAL NOT NULL, net REAL NOT NULL, fee REAL NOT NULL, reason TEXT NOT NULL, opened_at INTEGER NOT NULL, closed_at INTEGER NOT NULL)")
            db.execSQL("INSERT INTO trades(symbol,side,entry,exit,net,fee,reason,opened_at,closed_at) VALUES('BTCUSDT','LONG',100,101,2,0.1,'TP',1000,2000)")
            db.version=1
        }
        SqlLedger(context,name).use { db ->
            val snapshot=db.load()
            assertEquals(102.0,snapshot.balance,1e-10)
            assertEquals(1,snapshot.trades.size)
            assertEquals(0.0,snapshot.trades.single().funding,0.0)
            assertEquals(4,db.readableDatabase.version)
            assertTrue(snapshot.cashFlows.isEmpty())
            assertNull(db.loadSettings())
        }
    }
    @Test fun persistRestoreAndAtomicReplacement()=withDatabase { name ->
        val settings=Settings(margin=10.0,leverage=5)
        val p=Position(Side.LONG,100.0,0.5,settings,1000L,0.001,0.002,
            slippage=0.0001,maintenanceRate=0.005,entrySlippage=0.005,funding=-0.01,nextFunding=10000L)
        val saved=SavedPosition("BTCUSDT",p,60000L)
        SqlLedger(context,name).use { db ->
            db.saveSettings(settings)
            db.cashFlow(CashFlow(25.0,900L),125.0)
            db.open(saved)
            db.trail(saved.copy(position=p.copy(stopNet=0.0015,peakNet=0.0025)))
        }
        SqlLedger(context,name).use { db ->
            val snap=db.load()
            assertEquals(125.0,snap.balance,0.0)
            assertEquals(0.0015,snap.positions.single().position.stopNet,0.0)
            assertEquals(-0.01,snap.positions.single().position.funding,0.0)
            assertEquals(settings,db.loadSettings())
            val invalid=snap.copy(positions=snap.positions+snap.positions)
            try { db.replaceFromBackup(invalid,settings); fail("Expected duplicate key") } catch(_:android.database.sqlite.SQLiteConstraintException) {}
            assertEquals(snap,db.load())
            val t=Trade(Side.LONG,100.0,101.0,0.4,0.05,"TP","BTCUSDT",1000,2000,
                funding=-0.01,slippageCost=0.01)
            db.close(t,125.4,120000L)
            assertEquals(t,db.load().trades.single())
            assertTrue(db.load().positions.isEmpty())
            db.replaceFromBackup(snap,settings)
            assertEquals(snap,db.load())
        }
    }
}
