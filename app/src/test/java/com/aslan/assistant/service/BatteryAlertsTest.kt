package com.aslan.assistant.service

import com.aslan.assistant.agent.CommandIntent
import com.aslan.assistant.trigger.BatteryAlert
import com.aslan.assistant.trigger.TriggerSettings
import org.junit.Assert.*
import org.junit.Test

class BatteryAlertsTest {
    @Test fun naturalTurkish() {
        listOf("Şarjım yüzde 80’e geldiğinde Hazır de", "Pilim %80 olunca Hazır söyle",
            "Şarjım yüzde seksene geldiğinde Hazır diye söyle","Telefonumun şarjı %80'e ulaşınca Hazır seslendir").forEach {
            assertEquals(it, BatteryAlerts.Request(false,80,"Hazır"),BatteryAlerts.parse(it))
            assertTrue(CommandIntent.isAction(it))
        }
        assertEquals(BatteryAlerts.Request(true,20,null),BatteryAlerts.parse("Pilim %20’ye düşünce beni uyar"))
        assertEquals(BatteryAlerts.Request(true,55,"Şarj et"),BatteryAlerts.parse("Pil yüzde 55'e düşünce Şarj et de"))
        assertNull(BatteryAlerts.parse("Şarjım %105 olunca çal de"))
        assertNull(BatteryAlerts.parse("Şarjım yüzde kaç?"))
    }

    @Test fun crossedEvenIfAndroidSkipsAPercent() {
        val high = BatteryAlert(80,"A",true)
        val low = BatteryAlert(20,"B",true)
        assertTrue(BatteryAlerts.crossed(79,81,high,false))
        assertTrue(BatteryAlerts.crossed(21,20,low,true))
        assertFalse(BatteryAlerts.crossed(80,81,high,false))
        assertFalse(BatteryAlerts.crossed(21,19,low.copy(enabled=false),true))
        assertFalse(BatteryAlerts.crossed(null,20,low,true))
        assertFalse(BatteryAlerts.crossed(19,21,low,true))
        assertFalse(BatteryAlerts.crossed(80,80,high,false))
        assertTrue(TriggerSettings(highAlert=high).watchPower)
        assertFalse(TriggerSettings().watchPower)
    }
}
