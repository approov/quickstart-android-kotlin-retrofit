package io.approov.shapes.kotlin_retrofit

import okhttp3.Interceptor
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.io.IOException
import java.io.InterruptedIOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

private fun retrofit(port: Int, client: OkHttpClient = OkHttpClient()): Retrofit = Retrofit.Builder()
    .baseUrl("http://127.0.0.1:$port/")
    .addConverterFactory(GsonConverterFactory.create())
    .client(client)
    .build()

private val apiKey = mapOf("Api-Key" to "key")

class ShapesRequestTest {
    @Test
    fun everyTimeoutIs15Seconds() {
        val client = withTimeout(retrofit(1)).callFactory() as OkHttpClient
        assertEquals(15_000, client.connectTimeoutMillis)
        assertEquals(15_000, client.readTimeoutMillis)
        assertEquals(15_000, client.writeTimeoutMillis)
        assertEquals(15_000, client.callTimeoutMillis)
    }

    // The client from ApproovService adds the token in an interceptor: the copy with the timeouts keeps it
    @Test
    fun keepsInterceptorsAndConverters() {
        val interceptor = Interceptor { it.proceed(it.request()) }
        val original = retrofit(1, OkHttpClient.Builder().addInterceptor(interceptor).build())
        val timed = withTimeout(original)
        assertSame(interceptor, (timed.callFactory() as OkHttpClient).interceptors.single())
        assertEquals(original.baseUrl(), timed.baseUrl())
        val gson = original.converterFactories().single { it is GsonConverterFactory }
        assertTrue(gson in timed.converterFactories())
    }

    // A server that accepts the connection and never answers: the read timeout fires, and the app shows "No response".
    @Test
    fun stalledServerIsNoResponse() {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            val accepter = Thread { runCatching { server.accept() } }.apply { isDaemon = true; start() }
            val service = withTimeout(retrofit(server.localPort), seconds = 1).create(ShapesService::class.java)
            val started = System.nanoTime()
            try {
                service.getShape(apiKey).execute()
                fail("expected a timeout")
            } catch (e: IOException) {
                val waited = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
                assertTrue(e is InterruptedIOException)
                assertTrue("waited $waited ms", waited in 900..5_000)
                val o = Outcome.fromFailure(e)
                assertEquals("No response", o.pill)
                assertEquals("The request timed out after 15 seconds.", o.body)
            }
            accepter.join(1_000)
        }
    }
}

class ShapesRequestHolderTest {
    // runs on the test thread what the app runs on the main thread
    private val mainThread = LinkedBlockingQueue<Runnable>()
    private val logs = mutableListOf<String>()
    private val requests = ShapesRequest(post = { mainThread.put(it) }, log = { synchronized(logs) { logs.add(it) } })

    private class Screen : ShapesRequest.Receiver {
        val shown = mutableListOf<String>()
        override fun showLoading(hello: Boolean, path: String) { shown.add("loading $path") }
        override fun showResult(path: String, outcome: Outcome) {
            shown.add(listOfNotNull(outcome.pill, outcome.code, outcome.title, outcome.requestId).joinToString(" "))
        }
    }

    // answers every connection with [status] and [body], and counts the requests and their headers
    private class Server(val status: String = "200 OK", val body: String = """{"shape":"Circle","status":"Circle (api key protected)"}""",
                         val extraHeaders: String = "") : AutoCloseable {
        val socket = ServerSocket(0, 5, InetAddress.getLoopbackAddress())
        val count = AtomicInteger()
        val requestLines = mutableListOf<String>()
        private val thread = Thread {
            while (true) {
                val s = runCatching { socket.accept() }.getOrNull() ?: break
                count.incrementAndGet()
                s.use {
                    val reader = it.getInputStream().bufferedReader()
                    while (true) {
                        val line = reader.readLine()
                        if (line.isNullOrEmpty()) break
                        synchronized(requestLines) { requestLines.add(line) }
                    }
                    it.getOutputStream().write(("HTTP/1.1 $status\r\nContent-Type: application/json\r\n$extraHeaders" +
                        "Content-Length: ${body.length}\r\nConnection: close\r\n\r\n$body").toByteArray())
                }
            }
        }.apply { isDaemon = true; start() }
        val service: ShapesService get() = withTimeout(retrofit(socket.localPort)).create(ShapesService::class.java)
        override fun close() = socket.close()
    }

    private fun runResult() = mainThread.poll(5, TimeUnit.SECONDS)!!.run()

    @Test
    fun oneRequestAtATime() = Server().use { server ->
        val screen = Screen()
        requests.attach(screen)
        requests.start(server.service.getShape(apiKey), hello = false)
        requests.start(server.service.getShape(apiKey), hello = false)
        requests.start(server.service.hello(apiKey), hello = true)
        assertTrue(requests.busy)
        runResult()
        assertFalse(requests.busy)
        assertEquals(listOf("loading /v1/shapes", "200 Circle"), screen.shown)
        assertEquals(1, server.count.get())
        assertEquals(listOf("Shapes GET /v1/shapes 200 - -"), logs)
        assertTrue(server.requestLines.contains("Api-Key: key"))
    }

    // Retrofit keeps the body of a rejection in errorBody(): the app still reads the error object
    @Test
    fun rejectionBodyIsRead() = Server(
        status = "400 Bad Request",
        body = """{"status":"missing approov token","error":{"code":"token_missing","reason":"no token","request_id":"abc"}}""",
    ).use { server ->
        val screen = Screen()
        requests.attach(screen)
        requests.start(server.service.getShape(apiKey), hello = false)
        runResult()
        assertEquals(listOf("loading /v1/shapes", "400 token_missing No token abc"), screen.shown)
        assertEquals(listOf("Shapes GET /v1/shapes 400 token_missing abc"), logs)
    }

    // A body without a request ID: the X-Request-ID header gives it
    @Test
    fun requestIdFromHeader() = Server(status = "404 Not Found", body = "Not Found", extraHeaders = "X-Request-ID: xyz\r\n")
        .use { server ->
            val screen = Screen()
            requests.attach(screen)
            requests.start(server.service.getShape(apiKey), hello = false)
            runResult()
            assertEquals(listOf("Shapes GET /v1/shapes 404 - xyz"), logs)
        }

    @Test
    fun helloIsConnected() = Server(body = "Hello, World!").use { server ->
        val screen = Screen()
        requests.attach(screen)
        requests.start(server.service.hello(apiKey), hello = true)
        runResult()
        assertEquals(listOf("loading /hello", "200 Connected"), screen.shown)
    }

    // A dark mode switch while the request is in flight: the new activity shows the loading state, then the result.
    @Test
    fun resultReachesTheNewActivity() = Server().use { server ->
        val old = Screen()
        requests.attach(old)
        requests.start(server.service.getShape(apiKey), hello = false)
        requests.detach(old)
        val new = Screen()
        requests.attach(new)
        assertTrue(requests.busy)
        runResult()
        assertEquals(listOf("loading /v1/shapes"), old.shown)
        assertEquals(listOf("loading /v1/shapes", "200 Circle"), new.shown)
    }

    // The result comes back between onDestroy of the old activity and onCreate of the new one.
    @Test
    fun resultWaitsForTheNewActivity() = Server().use { server ->
        val old = Screen()
        requests.attach(old)
        requests.start(server.service.getShape(apiKey), hello = false)
        requests.detach(old)
        runResult()
        assertFalse(requests.busy)
        val new = Screen()
        requests.attach(new)
        assertEquals(listOf("200 Circle"), new.shown)
        val later = Screen()
        requests.attach(later)
        assertEquals(emptyList<String>(), later.shown)
    }
}
