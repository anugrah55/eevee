package io.github.anugrah55.agent

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

class ProviderTest {
    private val server = MockWebServer()
    private var clock = 1_000_000_000L
    private var saved = ""
    private val quota by lazy { Quota({ saved }, { saved = it }, { clock }) }

    @Before fun up() = server.start()
    @After fun down() = server.close()

    private fun provider(id: String, vararg models: Model, limits: Limits = Limits()) =
        Provider(id, id, server.url("/$id").toString(), models.toList(), key = "k", limits = limits)

    private fun router(vararg p: Provider) = Router({ p.toList() }, quota, ChatClient())

    private fun say(vararg pieces: String) = MockResponse.Builder().addHeader("content-type", "text/event-stream").body(
        pieces.joinToString("") { "data: " + JSONObject("""{"choices":[{"delta":{}}]}""").apply { getJSONArray("choices").getJSONObject(0).getJSONObject("delta").put("content", it) } + "\n\n" } +
            "data: {\"choices\":[],\"usage\":{\"total_tokens\":321}}\n\ndata: [DONE]\n\n",
    )

    private val ask = Ask("sys", "user")

    @Test fun `streams text and reports tokens`() = runBlocking {
        server.enqueue(say("{\"a\":", "\"back\"}").build())
        val got = ArrayList<String>()
        val reply = router(provider("one", Model("m", effort = "low"))).ask(ask, Need()) { got += it }
        assertEquals(listOf("{\"a\":", "\"back\"}"), got)
        assertEquals(321, reply.tokens)
        val sent = JSONObject(server.takeRequest().body!!.utf8())
        assertEquals("low", sent.getString("reasoning_effort"))
        assertTrue(sent.getBoolean("stream"))
    }

    @Test fun `moves to the next provider at once after a 429 and then avoids the first`() = runBlocking {
        server.enqueue(MockResponse.Builder().code(429).addHeader("retry-after", "20").build())
        server.enqueue(say("a").build()); server.enqueue(say("b").build()); server.enqueue(say("c").build())
        val r = router(provider("one", Model("m1")), provider("two", Model("m2")))
        assertEquals("two", r.ask(ask, Need()) {}.provider)
        assertEquals("two", r.ask(ask, Need()) {}.provider)
        clock += 21_000
        assertEquals("one", r.ask(ask, Need()) {}.provider)
    }

    @Test fun `switches before the minute limit, not after`() = runBlocking {
        repeat(3) { server.enqueue(say("x").build()) }
        val r = router(provider("one", Model("m1", limits = Limits(perMinute = 2))), provider("two", Model("m2")))
        assertEquals(listOf("one", "one", "two"), List(3) { r.ask(ask, Need()) {}.provider })
    }

    @Test fun `never retries elsewhere once actions may have started`() = runBlocking {
        server.enqueue(MockResponse.Builder().body("data: {\"choices\":[{\"delta\":{\"content\":\"{}\"}}]}\n\ndata: {\"error\":{\"code\":500,\"message\":\"boom\"}}\n\n").build())
        val r = router(provider("one", Model("m1")), provider("two", Model("m2")))
        try { r.ask(ask, Need()) {}; fail() } catch (e: ChatError) { assertEquals("boom", e.message) }
        assertEquals(1, server.requestCount)
    }

    @Test fun `cancelling cuts the request within a moment`() = runBlocking {
        server.enqueue(MockResponse.Builder().headersDelay(10, TimeUnit.SECONDS).build())
        val job = launch { router(provider("one", Model("m1"))).ask(ask, Need()) {} }
        while (server.requestCount == 0) kotlinx.coroutines.delay(5)
        val t = System.nanoTime()
        job.cancelAndJoin()
        assertTrue((System.nanoTime() - t) / 1_000_000 < 500)
    }

    /** Uses the real clock, because it has to see the wait end. */
    private fun live(p: Provider) = Router({ listOf(p) }, Quota({ "" }, { }), ChatClient())

    @Test fun `a model that is full for a moment is asked again`() = runBlocking {
        server.enqueue(MockResponse.Builder().code(429).addHeader("retry-after", "0.4").build())
        server.enqueue(say("hi").build())
        val waits = ArrayList<Int>()
        val heard = StringBuilder()
        live(provider("p", Model("only", limits = Limits(perMinute = 10)))).ask(ask, Need(), { waits += it }) { heard.append(it) }
        assertEquals("hi", heard.toString())
        assertTrue("the owner sees that it waits", waits.isNotEmpty())
        assertEquals(2, server.requestCount)
    }

    @Test fun `a broken model is not asked twice`() = runBlocking {
        server.enqueue(MockResponse.Builder().code(500).body("oops").build())
        val error = runCatching { live(provider("p", Model("only"))).ask(ask, Need()) { } }.exceptionOrNull() as ChatError
        assertEquals(500, error.status)
        assertEquals(1, server.requestCount)
    }

    @Test fun `images only go to models that accept them`() {
        val r = router(provider("one", Model("text"), Model("eyes", vision = true)))
        assertEquals(listOf("eyes"), r.routes(Need(vision = true), 10).map { it.model.id })
    }

    @Test fun `a stuck run prefers the careful model`() {
        val r = router(provider("one", Model("fast"), Model("deep", careful = true)))
        assertEquals("deep", r.routes(Need(careful = true), 10).first().model.id)
        assertEquals("fast", r.routes(Need(), 10).first().model.id)
    }

    @Test fun `reported tokens refill with time`() {
        val m = Model("m", limits = Limits(perDay = 100, tokensPerMinute = 6000))
        val p = provider("one", m)
        quota.answered(p, m, null) { mapOf("x-ratelimit-remaining-tokens" to "1000", "x-ratelimit-remaining-requests" to "50")[it] }
        assertFalse(quota.canSend(p, m, 3000))
        clock += 25_000
        assertTrue(quota.canSend(p, m, 3000))
        assertEquals(50, quota.left(p, m))
    }

    @Test fun `counts survive a restart and age out after a day`() {
        val m = Model("m", limits = Limits(perDay = 2))
        val p = provider("one", m)
        repeat(2) { quota.sent(p, m, 10) }
        val again = Quota({ saved }, {}, { clock })
        assertEquals(2, again.usedToday(p))
        assertFalse(again.canSend(p, m, 10))
        clock += 86_400_001
        assertTrue(again.canSend(p, m, 10))
    }

    @Test fun `account limits cover all models together`() {
        val a = Model("a"); val b = Model("b")
        val p = provider("one", a, b, limits = Limits(perDay = 2))
        quota.sent(p, a, 1); quota.sent(p, b, 1)
        assertFalse(quota.canSend(p, a, 1))
    }

    @Test fun `saved keys are laid over the built-in list`() {
        val saved = Catalog.save(Catalog.builtIn.map { if (it.id == "groq") it.copy(key = "abc") else it } + Provider("c1", "Mine", "https://x.test/v1", listOf(Model("z", vision = true)), "k"))
        val back = Catalog.merge(saved)
        assertEquals("abc", back.first { it.id == "groq" }.key)
        assertFalse(back.first { it.id == "gemini" }.enabled)
        assertEquals("z", back.last().models.single().id)
        assertEquals(Catalog.builtIn, Catalog.merge("nonsense"))
    }
}

class ActStreamTest {
    @Test fun `gives each action as soon as it is complete`() {
        val s = ActStream()
        assertEquals(emptyList<Act>(), s.add("{\"a\":\"ta"))
        assertEquals(listOf(Act.Tap(4)), s.add("p\",\"id\":4}\n{\"a\":\"ba"))
        assertEquals(listOf(Act.Back), s.add("ck\"}"))
    }

    @Test fun `copes with fences, wrappers and braces in text`() {
        assertEquals(listOf(Act.Tap(1), Act.Back), ActStream().add("```json\n{\"steps\":[{\"a\":\"tap\",\"id\":1},{\"a\":\"back\"}]}\n```"))
        assertEquals(listOf(Act.TypeText(2, "a } \"b\" {")), ActStream().add("Sure: {\"a\":\"type\",\"id\":2,\"text\":\"a } \\\"b\\\" {\"}"))
    }

    @Test fun `counts unknown actions`() {
        val s = ActStream()
        assertEquals(listOf(Act.Home), s.add("{\"a\":\"fly\"}{\"a\":\"home\"}"))
        assertEquals(1, s.rejected)
    }
}
