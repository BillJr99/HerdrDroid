package com.billmongan.herdrdroid.board

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BoardSetupLocation2212Test {
    @Test fun verificationRequiresTheExactPluginRootAndAnAbsoluteStore() = runBlocking {
        val installed = "/srv/fake-herdr/plugins/board"
        var responseRoot = "/srv/fake-herdr/plugins/other"
        var responseStore = "/srv/fake-herdr/state/board"
        val seen = mutableListOf<BoardCommand>()
        val endpoint = BoardEndpoint { operation, _ ->
            seen += operation
            JSONObject().put("ok", true).put("plugin_root", responseRoot).put("store", responseStore)
        }

        assertTrue(runCatching { endpoint.locate(installed) }.isFailure)
        responseRoot = installed
        responseStore = "invalid"
        assertTrue(runCatching { endpoint.locate(installed) }.isFailure)
        responseStore = "/srv/fake-herdr/state/board"
        endpoint.locate(installed)
        assertEquals(List(3) { BoardCommand.Locate }, seen)
    }
}
