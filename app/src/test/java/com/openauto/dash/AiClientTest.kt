package com.openauto.dash

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** Claude and OpenAI-compatible answers: the schema they are sent and the text read back. */
class AiClientTest {

    @Test
    fun geminiSchemaBecomesClosedLowerCaseJsonSchema() {
        val gemini = JSONObject(
            """{"type":"OBJECT","properties":{
                 "codes":{"type":"ARRAY","minItems":2,"maxItems":2,"items":{"type":"OBJECT","properties":{"code":{"type":"STRING","enum":["P0300"]}},"required":["code"]}},
                 "km":{"type":"NUMBER","nullable":true}},
               "required":["codes"]}"""
        )
        val out = AiClient.jsonSchema(gemini)
        assertEquals("object", out.getString("type"))
        assertFalse(out.getBoolean("additionalProperties"))
        val codes = out.getJSONObject("properties").getJSONObject("codes")
        assertEquals("array", codes.getString("type"))
        assertFalse(codes.has("minItems") || codes.has("maxItems"))
        val item = codes.getJSONObject("items")
        assertFalse(item.getBoolean("additionalProperties"))
        assertEquals("P0300", item.getJSONObject("properties").getJSONObject("code").getJSONArray("enum").getString(0))
        val km = out.getJSONObject("properties").getJSONObject("km").getJSONArray("anyOf")
        assertEquals("number", km.getJSONObject(0).getString("type"))
        assertEquals("null", km.getJSONObject(1).getString("type"))
    }

    @Test
    fun claudeTextSkipsThinkingAndRefusals() {
        val ok = """{"model":"claude-opus-5-5","stop_reason":"end_turn","content":[{"type":"thinking","thinking":""},{"type":"text","text":"O"},{"type":"text","text":"K"}]}"""
        assertEquals("OK", AiClient.claudeText(ok))
        assertNull(AiClient.claudeText("""{"stop_reason":"refusal","content":[{"type":"text","text":"x"}]}"""))
    }

    @Test
    fun openAiTextReadsFirstChoice() {
        assertEquals("OK", AiClient.openAiText("""{"choices":[{"message":{"role":"assistant","content":"OK"}}]}"""))
        assertNull(AiClient.openAiText("""{"choices":[]}"""))
    }
}
