package com.beesonic.tv.viz.engine

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** A packed model (tools/model_pack.py): per vertex position, normal and texture coordinate, and its triangles. */
class Model(val vertices: ByteBuffer, val indices: ByteBuffer, val vertexCount: Int, val indexCount: Int) {
    companion object {
        /** Bytes a vertex: 3 + 3 + 2 floats. */
        const val STRIDE = 32

        fun read(bytes: ByteArray): Model {
            val all = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            require(bytes.size >= 12 && String(bytes, 0, 4, Charsets.US_ASCII) == "BSM1") { "not a model" }
            val vertexCount = all.getInt(4)
            val indexCount = all.getInt(8)
            require(vertexCount in 1..65536 && indexCount > 0 && bytes.size == 12 + vertexCount * STRIDE + indexCount * 2) { "a broken model" }
            fun part(from: Int, size: Int) = ByteBuffer.allocateDirect(size).order(ByteOrder.LITTLE_ENDIAN).apply {
                put(bytes, from, size)
                rewind()
            }
            return Model(part(12, vertexCount * STRIDE), part(12 + vertexCount * STRIDE, indexCount * 2), vertexCount, indexCount)
        }
    }
}
