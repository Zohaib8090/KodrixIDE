package com.kodrix.zohaib.agent

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ChatCodecTest {
    private fun delta(d: String, finish: String = "null") = "data: {\"choices\":[{\"index\":0,\"delta\":$d,\"finish_reason\":$finish}]}"

    @Test
    fun textKeepsItsLineBreaksAndQuotes() {
        val seen = StringBuilder()
        val r = ChatCodec.StreamReader { seen.append(it) }
        r.line(delta("""{"role":"assistant","content":null}"""))
        r.line(delta("""{"content":"say \"hi\"\n"}""")); r.line(""); r.line(": ping"); r.line(delta("""{"content":"\u00e9"}""", "\"stop\"")); r.line("data: [DONE]")
        assertEquals("say \"hi\"\né", r.result().content)
        assertEquals("say \"hi\"\né", seen.toString())
        assertTrue(r.done)
    }

    @Test
    fun toolArgumentsArriveAsValidJson() {
        val r = ChatCodec.StreamReader()
        r.line(delta("""{"tool_calls":[{"index":0,"id":"a","type":"function","function":{"name":"write_file","arguments":""}}]}"""))
        r.line(delta("""{"tool_calls":[{"index":0,"id":null,"function":{"name":null,"arguments":"{\"path\":\"a.txt\","}}]}"""))
        r.line(delta("""{"tool_calls":[{"index":1,"id":"b","function":{"name":"list_files","arguments":"{}"}}]}"""))
        r.line(delta("""{"tool_calls":[{"index":0,"function":{"arguments":"\"content\":\"x\\ny\"}"}}]}""", "\"tool_calls\""))
        val (a, b) = r.result().toolCalls
        assertEquals("x\ny", (agentJson.parseToJsonElement(a.arguments) as kotlinx.serialization.json.JsonObject).requireString("content"))
        assertEquals("write_file" to "a", a.name to a.id); assertEquals("list_files", b.name)
    }

    @Test
    fun callsWithoutAnIndexStaySeparate() {
        val r = ChatCodec.StreamReader()
        r.line(delta("""{"tool_calls":[{"id":"a","function":{"name":"x","arguments":"{}"}}]}"""))
        r.line(delta("""{"tool_calls":[{"id":"b","function":{"name":"y","arguments":"{}"}}]}"""))
        assertEquals(listOf("x", "y"), r.result().toolCalls.map { it.name })
    }

    @Test
    fun errorsCarryTheProvidersStatus() {
        assertEquals(429, assertFailsWith<ModelException> { ChatCodec.StreamReader().line("""data: {"error":"slow down","status":429}""") }.status)
        val e = ChatCodec.errorFrom(502, """{"error":"Your key is wrong","status":401}""")
        assertEquals(401, e.status); assertEquals("Your key is wrong", e.message)
    }
}
