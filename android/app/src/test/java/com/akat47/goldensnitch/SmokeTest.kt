package com.akat47.goldensnitch

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class SmokeTest {
    @Test
    fun orgJsonWorksInUnitTests() {
        assertEquals(42, JSONObject("{\"a\":42}").getInt("a"))
    }
}
