package com.cryptoassistant.scalper

import android.content.Context
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NavigationIntegrationTest {
    private fun find(root:View,label:String):TextView? {
        if(root is TextView && root.text.toString()==label) return root
        if(root is ViewGroup) for(i in 0 until root.childCount) {
            find(root.getChildAt(i),label)?.let { return it }
        }
        return null
    }
    @Test fun allFiveTabsCanOpenWithoutNetwork() {
        val inst=InstrumentationRegistry.getInstrumentation()
        val context=inst.targetContext
        val prefs=context.getSharedPreferences("scalper-settings",Context.MODE_PRIVATE)
        val previous=prefs.getBoolean("monitoring",true)
        val asked=prefs.getBoolean("notificationAsked",false)
        prefs.edit().putBoolean("monitoring",false).putBoolean("notificationAsked",true).commit()
        val activity=inst.startActivitySync(Intent(context,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        try {
            inst.waitForIdleSync()
            inst.runOnMainSync {
                val root=activity.window.decorView
                for((tab,marker) in listOf(
                    "Рынок" to "РАДАР · 5 АКТИВОВ",
                    "Сделки" to "Нет открытых позиций",
                    "История" to "РЕАЛИЗОВАННЫЙ КАПИТАЛ",
                    "Настройки" to "ЛОКАЛЬНОЕ ХРАНИЛИЩЕ",
                    "Обзор" to "ВИРТУАЛЬНЫЙ БАЛАНС"
                )) {
                    val label=find(root,tab)
                    assertNotNull(tab,label)
                    assertTrue((label!!.parent as View).performClick())
                    assertNotNull("Missing content for "+tab,find(root,marker))
                }
            }
        } finally {
            inst.runOnMainSync { activity.finish() }
            inst.waitForIdleSync()
            prefs.edit().putBoolean("monitoring",previous).putBoolean("notificationAsked",asked).commit()
        }
    }
}
