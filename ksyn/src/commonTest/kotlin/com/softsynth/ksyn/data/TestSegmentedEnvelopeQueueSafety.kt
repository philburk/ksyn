package com.softsynth.ksyn.data

import com.softsynth.ksyn.KSyn
import com.softsynth.ksyn.unitgen.VariableRateMonoReader
import kotlin.test.Test
import kotlin.test.assertEquals

class TestSegmentedEnvelopeQueueSafety {

    @Test
    fun testReplaceDataKeepsNumFramesConsistentAcrossResize() {
        val env = SegmentedEnvelope(floatArrayOf(0.01f, 1.0f, 0.02f, 0.5f, 0.05f, 0.0f))
        assertEquals(3, env.numFrames)

        // Same-size update
        env.replaceData(floatArrayOf(0.001f, 0.8f, 0.002f, 0.4f, 0.01f, 0.0f), 3)
        assertEquals(3, env.numFrames)
        assertEquals(0.8, env.readDouble(0), 1e-5)

        // Grow update
        env.replaceData(
            floatArrayOf(
                0.001f, 1.0f,
                0.002f, 0.7f,
                0.003f, 0.5f,
                0.004f, 0.2f,
                0.005f, 0.0f,
            ),
            5,
        )
        assertEquals(5, env.numFrames)
        assertEquals(0.2, env.readDouble(3), 1e-5)

        // Shrink update
        env.replaceData(floatArrayOf(0.01f, 0.9f, 0.02f, 0.0f), 2)
        assertEquals(2, env.numFrames)
        assertEquals(0.9, env.readDouble(0), 1e-5)
    }

    @Test
    fun testQueueOperationsHandleEmptyAndOutOfRangeLoopBounds() {
        val synth = KSyn.createSynthesizer()
        val reader = VariableRateMonoReader()
        synth.add(reader)
        val ts = synth.createTimeStamp()

        // Empty envelope must be a safe no-op
        val empty = SegmentedEnvelope(0)
        reader.dataQueue.queueOn(empty, ts)
        reader.dataQueue.queueOff(empty, false, ts)
        reader.dataQueue.queueLoop(empty)

        // Out-of-range sustain loop bounds must clamp safely
        val env = SegmentedEnvelope(floatArrayOf(0.002f, 1.0f, 0.002f, 0.0f))
        env.sustainBegin = 5
        env.sustainEnd = 9
        reader.dataQueue.queueOn(env, ts)
        reader.dataQueue.queueOff(env, false, ts)

        // Out-of-range release loop bounds must clamp safely
        val relEnv = SegmentedEnvelope(floatArrayOf(0.002f, 1.0f, 0.002f, 0.0f))
        relEnv.sustainBegin = -1
        relEnv.releaseBegin = 4
        relEnv.releaseEnd = 8
        reader.dataQueue.queueOn(relEnv, ts)
        reader.dataQueue.queueOff(relEnv, false, ts)

        // Valid sustain + out-of-range release loop
        val bothEnv = SegmentedEnvelope(floatArrayOf(0.001f, 1.0f, 0.001f, 0.5f, 0.002f, 0.0f))
        bothEnv.sustainBegin = 1
        bothEnv.sustainEnd = 2
        bothEnv.releaseBegin = 2
        bothEnv.releaseEnd = 9
        reader.dataQueue.queueOn(bothEnv, ts)
        reader.dataQueue.queueOff(bothEnv, false, ts)
    }
}
