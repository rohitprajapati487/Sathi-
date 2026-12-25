package com.example.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CoreLogicTest {

    @Before
    fun setUp() {
        IncomingMessageStore.clearAll()
    }

    private fun message(id: String, text: String, timestamp: Long) = IncomingMessage(
        id = id,
        notificationKey = "key_$id",
        packageName = "com.whatsapp",
        appLabel = "WhatsApp",
        sender = "Amit",
        text = text,
        timestampMillis = timestamp
    )

    @Test
    fun duplicateWithinWindowIsRejected() {
        assertTrue(IncomingMessageStore.onMessageReceived(message("1", "Hello", 10_000L)))
        assertFalse(IncomingMessageStore.onMessageReceived(message("2", "Hello", 15_000L)))
        assertEquals(1, IncomingMessageStore.messages.value.size)
    }

    @Test
    fun olderTimestampOutsideWindowIsNotTreatedAsDuplicate() {
        assertTrue(IncomingMessageStore.onMessageReceived(message("1", "Hello", 100_000L)))
        assertTrue(IncomingMessageStore.onMessageReceived(message("2", "Hello", 10_000L)))
        assertEquals(2, IncomingMessageStore.messages.value.size)
    }

    @Test
    fun mobileActionSurvivesJsonRoundTrip() {
        val original = MobileAction(
            type = DeviceActionType.SET_ALARM,
            title = "Alarm 07:00",
            summary = "Set morning alarm",
            hour = 7,
            minute = 0,
            message = "Wake up"
        )
        val restored = MobileAction.fromJsonString(original.toJsonString())
        assertEquals(original, restored)
    }

    @Test
    fun invalidActionTypeMapsToNone() {
        assertEquals(DeviceActionType.NONE, DeviceActionType.fromWireName("UNKNOWN_ACTION"))
        assertEquals(DeviceActionType.SET_TIMER, DeviceActionType.fromWireName("set_timer"))
        assertNull(MobileAction.fromJsonString("{\"type\":\"NONE\"}"))
    }
}
