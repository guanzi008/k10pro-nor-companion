// SPDX-License-Identifier: MIT
// Adapter for the shared K10 BLE Plus decoder, built with Kotlin/JS.
@file:OptIn(ExperimentalJsExport::class)
import io.github.f0c.k10bleplus.audio.*

@JsExport
class PhoneDecoder(val report: dynamic, satellite: Boolean) {
    private val decoder = SstvDecoder(8000.0, if (satellite) SstvMode.satellite else SstvMode.all)
    private var last = -16
    init {
        decoder.onUpdate = { image ->
            if (image.lines - last >= 8 || image.lines < last) deliver(image, false)
        }
        decoder.onFinish = { image -> deliver(image, true) }
    }
    private fun deliver(image: SstvImage, done: Boolean) {
        val m = image.mode
        last = if (done) -16 else image.lines
        report(m.name,m.width,m.height,image.lines,image.received,image.rgba,done)
    }
    fun feed(samples: ShortArray) = decoder.feed(samples)
    fun finish() = decoder.finish()
}
