package com.digiclips.pro

import com.digiclips.pro.ai.AiResponseParser
import com.digiclips.pro.ai.HookOptionSelector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiStoryboardParserTest {
    @Test
    fun parsesQwen3ThinkAndFencedStoryboardArray() {
        val reply = """
            <think>Let me analyze C1 and C2 carefully.</think>
            ```json
            [
              {
                "candidate_id": "C1",
                "score": 91,
                "hook_start_sec": 42.5,
                "hook_line": "WAIT—HE ACTUALLY SAID THAT?!",
                "hook_content": "Host asks the impossible question in 0-3s.",
                "main_content": "Guest reveals the secret behind the viral stunt.",
                "payoff": "Whole room bursts out laughing at the twist.",
                "summary": "Unexpected confession turns into a viral punchline.",
                "reason": "Strong curiosity gap in first 2s plus clean payoff."
              }
            ]
            ```
        """.trimIndent()

        val parsed = AiResponseParser.parseRankingAndStoryboard(reply)
        assertEquals(1, parsed.size)
        val c1 = parsed.first()
        assertEquals("C1", c1.candidateId)
        assertEquals(91, c1.score)
        assertEquals("WAIT—HE ACTUALLY SAID THAT?!", c1.hookLine)
        assertEquals("Host asks the impossible question in 0-3s.", c1.hookContent)
        assertEquals("Guest reveals the secret behind the viral stunt.", c1.mainContent)
        assertEquals("Whole room bursts out laughing at the twist.", c1.payoff)
    }

    @Test
    fun recoversCompleteObjectsFromTruncatedArray() {
        val truncated = """
            [{"candidate_id":"C1","score":86,"hook_line":"BRO DID NOT EXPECT THIS","hook_content":"0-3s shock reaction","main_content":"Main comedy skit","payoff":"Twist ending","summary":"Comedy twist","reason":"High retention"},
            {"candidate_id":"C2","score":72,"hook_line":"TRUNCATED
        """.trimIndent()

        val parsed = AiResponseParser.parseRankingAndStoryboard(truncated)
        assertEquals(1, parsed.size)
        assertEquals("C1", parsed.first().candidateId)
        assertEquals(86, parsed.first().score)
    }

    @Test
    fun parsesSingleObjectFallbackReply() {
        val single = """{"candidate_id":"C2","score":83,"hook_line":"SECRET TRICK REVEALED","hook_content":"Opens with bold claim","main_content":"Step-by-step demo","payoff":"Before/after reveal","summary":"Fast tutorial","reason":"Clear value"}"""
        val parsed = AiResponseParser.parseRankingAndStoryboard(single)
        assertEquals(1, parsed.size)
        assertEquals("C2", parsed.first().candidateId)
        assertEquals("Opens with bold claim", parsed.first().hookContent)
    }

    @Test
    fun hookSelectorRejectsGenericClickbaitAndKeepsRealHooks() {
        val selected = HookOptionSelector.select(
            listOf("WAIT FOR THE END", "MACHAN SECRET REVEALED!"),
            "dei machan intha secret theriyuma"
        )
        assertEquals("MACHAN SECRET REVEALED!", selected)

        val rejectedOnly = HookOptionSelector.select(
            listOf("WAIT FOR THE END", "YOU WON'T BELIEVE"),
            "dei machan intha secret theriyuma"
        )
        assertNull(rejectedOnly)

        val deterministic = AiResponseParser.buildDeterministicStoryboard("Dei machan what happened next was crazy! Everyone laughed at the end.")
        assertTrue(deterministic.hookContent.isNotBlank())
        assertNotNull(deterministic.mainContent)
    }
}
