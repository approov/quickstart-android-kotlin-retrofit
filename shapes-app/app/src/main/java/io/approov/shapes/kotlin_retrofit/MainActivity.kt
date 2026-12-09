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

import android.app.Activity
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import io.approov.shapes.kotlin_retrofit.ShapesClientInstance.retrofitInstance

class MainActivity : Activity(), ShapesRequest.Receiver {
    private lateinit var statusView: View
    private lateinit var statusImageView: ImageView
    private lateinit var statusTextView: TextView
    private lateinit var helloCheckButton: Button
    private lateinit var shapesCheckButton: Button

    // the one request in flight, kept outside the activity; while it runs, taps on both buttons are ignored
    private val requests = ShapesRequest.shared

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        // find controls
        statusView = findViewById(R.id.viewStatus)
        statusImageView = findViewById(R.id.imgStatus)
        statusTextView = findViewById(R.id.txtStatus)
        helloCheckButton = findViewById(R.id.btnConnectionCheck)
        shapesCheckButton = findViewById(R.id.btnShapesCheck)
        helloCheckButton.setOnClickListener { sayHello() }
        shapesCheckButton.setOnClickListener { getShape() }
        requests.attach(this)
    }

    // handle the hello connection check
    private fun sayHello() {
        if (requests.busy) return
        requests.start(shapesService().hello(headers()), hello = true)
    }

    // handle getting shapes
    private fun getShape() {
        if (requests.busy) return
        requests.start(shapesService().getShape(headers()), hello = false)
    }

    // The Retrofit service, with a 15 second timeout on every request
    private fun shapesService(): ShapesService = withTimeout(retrofitInstance!!).create(ShapesService::class.java)

    // The API key and the quickstart header, sent with both requests
    private fun headers(): Map<String, String> = mapOf(
        "Api-Key" to resources.getString(R.string.shapes_api_key),
        QUICKSTART_HEADER to QUICKSTART_ID,
    )

    override fun showLoading(hello: Boolean, path: String) {
        statusView.visibility = View.INVISIBLE
    }

    override fun showResult(path: String, outcome: Outcome) {
        statusImageView.setImageResource(when (outcome.graphic) {
            Graphic.HELLO -> R.drawable.hello
            Graphic.CIRCLE -> R.drawable.circle
            Graphic.SQUARE -> R.drawable.square
            Graphic.TRIANGLE -> R.drawable.triangle
            Graphic.RECTANGLE -> R.drawable.rectangle
            else -> R.drawable.confused
        })
        statusTextView.text = listOfNotNull(outcome.pill, outcome.title, outcome.body, outcome.hint).joinToString("\n")
        statusView.visibility = View.VISIBLE
    }

    override fun onDestroy() {
        requests.detach(this)
        super.onDestroy()
    }

    companion object {
        // Tells the Shapes API which quickstart sent the request
        private const val QUICKSTART_HEADER = "X-Approov-Quickstart"
        private const val QUICKSTART_ID = "quickstart-android-kotlin-retrofit"
    }
}
