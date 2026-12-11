// Sending one request for Approov Shapes App Demo (using Retrofit)
//
// MIT License
//
// Copyright (c) 2016-present, Approov Ltd.
//
// Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated documentation files
// (the "Software"), to deal in the Software without restriction, including without limitation the rights to use, copy, modify, merge,
// publish, distribute, sublicense, and/or sell copies of the Software, and to permit persons to whom the Software is furnished to do so,
// subject to the following conditions:
//
// The above copyright notice and this permission notice shall be included in all copies or substantial portions of the Software.
//
// THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF
// MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR
// ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH
// THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.

package io.approov.shapes.kotlin_retrofit

import android.os.Handler
import android.os.Looper
import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.ResponseBody
import retrofit2.Call
import retrofit2.Callback
import retrofit2.Response
import retrofit2.Retrofit
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * The one request in flight. It lives outside the activity, so a dark mode switch or a rotation
 * neither loses the result nor lets a second request start. Use it on the main thread only.
 *
 * [post] runs the result on the main thread. [log] writes the log line.
 */
class ShapesRequest(private val post: (Runnable) -> Unit, private val log: (String) -> Unit) {
    /** The activity showing the requests. */
    interface Receiver {
        fun showLoading(hello: Boolean, path: String)
        fun showResult(path: String, outcome: Outcome)
    }

    private class Loading(val hello: Boolean, val path: String)

    private var loading: Loading? = null
    private var receiver: Receiver? = null

    // a result that came back while no activity was attached
    private var unread: Pair<String, Outcome>? = null

    /** True while a request is in flight. */
    val busy: Boolean get() = loading != null

    /** Shows the request in flight, or a result that came back while the activity was being recreated. */
    fun attach(r: Receiver) {
        receiver = r
        loading?.let { r.showLoading(it.hello, it.path) }
        unread?.let { (path, outcome) ->
            unread = null
            r.showResult(path, outcome)
        }
    }

    fun detach(r: Receiver) {
        if (receiver === r) receiver = null
    }

    /**
     * Sends [call], unless a request is already in flight. It never retries. Make the call from a Retrofit
     * instance passed through [withTimeout], so it gives up after 15 seconds.
     */
    fun start(call: Call<ResponseBody>, hello: Boolean) {
        if (busy) return
        val path = Outcome.pathOf(call.request().url.toString())
        loading = Loading(hello, path)
        receiver?.showLoading(hello, path)
        call.enqueue(object : Callback<ResponseBody> {
            override fun onResponse(call: Call<ResponseBody>, response: Response<ResponseBody>) {
                // Retrofit keeps the body of a 2xx response in body() and of any other status in errorBody()
                val outcome = try {
                    val body = (response.body() ?: response.errorBody())?.use { it.string() }
                    Outcome.fromResponse(hello, response.code(), body, response.headers()["X-Request-ID"])
                } catch (e: IOException) {
                    Outcome.fromFailure(e)
                }
                finish(path, outcome)
            }

            override fun onFailure(call: Call<ResponseBody>, t: Throwable) {
                finish(path, Outcome.fromFailure(t))
            }
        })
    }

    private fun finish(path: String, outcome: Outcome) {
        log(outcome.logLine(path))
        post(Runnable {
            loading = null
            val r = receiver
            if (r != null) r.showResult(path, outcome) else unread = path to outcome
        })
    }

    companion object {
        /** The app's only instance, created on first use. */
        val shared: ShapesRequest by lazy {
            val main = Handler(Looper.getMainLooper())
            ShapesRequest(post = { main.post(it) }, log = { Log.i("Shapes", it) })
        }
    }
}

/**
 * Returns [retrofit] with an OkHttp client that allows [seconds] for connecting, reading, writing and the whole
 * call. OkHttp's own connect, read and write timeouts are 10 seconds, so without this a stalled server would time
 * out after 10 seconds, not 15. The client is a copy of the one [retrofit] uses, so the client from ApproovService
 * still adds the Approov token and pins the connection.
 */
fun withTimeout(retrofit: Retrofit, seconds: Long = Outcome.TIMEOUT_SECONDS): Retrofit {
    val client = retrofit.callFactory() as? OkHttpClient ?: OkHttpClient()
    return retrofit.newBuilder().client(withTimeout(client, seconds)).build()
}

/** Returns [client] with [seconds] for connecting, reading, writing and the whole call. */
fun withTimeout(client: OkHttpClient, seconds: Long = Outcome.TIMEOUT_SECONDS): OkHttpClient =
    client.newBuilder()
        .connectTimeout(seconds, TimeUnit.SECONDS)
        .readTimeout(seconds, TimeUnit.SECONDS)
        .writeTimeout(seconds, TimeUnit.SECONDS)
        .callTimeout(seconds, TimeUnit.SECONDS)
        .build()
