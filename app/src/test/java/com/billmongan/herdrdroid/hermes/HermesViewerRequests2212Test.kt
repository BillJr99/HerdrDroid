package com.billmongan.herdrdroid.hermes

import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HermesViewerRequests2212Test {
    @Test fun passiveViewerOmitsCapabilityAndFiltersInboundRequests() {
        val viewer = HermesViewerRequests(false)
        assertNull(viewer.capabilities())
        val request = JSONObject().put("id", 71).put("method", "approval")
        assertFalse(viewer.allowsFrame(request, request.getString("method")))
        assertTrue(viewer.allowsFrame(JSONObject().put("method", "event"), "event"))
        assertTrue(viewer.allowsFrame(JSONObject().put("id", 72).put("result", JSONObject()), ""))
    }

    @Test fun interactiveViewerRetainsCapabilityAndRequestFrames() {
        val viewer = HermesViewerRequests(true)
        assertTrue(requireNotNull(viewer.capabilities()).getBoolean("server_requests"))
        val request = JSONObject().put("id", 71).put("method", "clarify")
        assertTrue(viewer.allowsFrame(request, request.getString("method")))
    }
}
