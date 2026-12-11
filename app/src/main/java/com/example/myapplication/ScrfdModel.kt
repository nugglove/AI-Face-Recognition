
package com.example.myapplication

import android.content.Context
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession

class ScrfdModel(context: Context) {

    private val ortEnvironment = OrtEnvironment.getEnvironment()

    private val session: OrtSession

    init {
        val modelBytes = context.assets
            .open("models/scrfd_500m_bnkps_shape640x640.onnx")
            .use { it.readBytes() }

        session = ortEnvironment.createSession(modelBytes)
    }

    fun getInputNames(): Set<String> {
        return session.inputNames
    }

    fun getOutputNames(): Set<String> {
        return session.outputNames
    }

    fun close() {
        session.close()
    }
}
