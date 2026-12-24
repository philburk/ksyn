/*
 * Copyright 2010 Phil Burk, Mobileer Inc
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.softsynth.ksyn.ports

import com.softsynth.ksyn.data.FloatSample
import com.softsynth.ksyn.data.SequentialData
import com.softsynth.ksyn.shared.time.TimeStamp
import com.softsynth.ksyn.AudioSample
import com.softsynth.ksyn.unitgen.UnitGenerator
import kotlin.math.max

/**
 * Queue for SequentialData, samples or envelopes
 *
 * @author Phil Burk (C) 2009 Mobileer Inc
 */
class UnitDataQueuePort(name: String, var numChannels: Int = 1) : UnitPort(name) {
    private val blocks = mutableListOf<QueueDataEvent>()
    private var currentBlock: QueueDataCommand? = null
    var frameIndex = 0
        private set
    var normalizedRate = 0.0
        private set
    var frameCount: Long = 0
        private set
    private var autoStopPending = false
    var isTargetValid = false
        private set
    private var finishingBlock: QueueDataCommand? = null
    private var loopingBlock: QueueDataCommand? = null

    private var autoDisableTarget: UnitGenerator? = null
    var isAutoDisableEnabled: Boolean = false
        private set

    companion object {
        const val LOOP_IF_LAST = -1
    }

    private inner class QueuedBlock(queueableData: SequentialData, startFrame: Int, numFrames: Int) :
        QueueDataCommand(this@UnitDataQueuePort, queueableData, startFrame, numFrames) {

        override fun run() {
            // Remove last block if it can be skipped.
            if (blocks.isNotEmpty()) {
                val lastBlock = blocks.last()
                if (lastBlock.isSkipIfOthers) {
                    blocks.removeLast()
                }
            }

            // If we are crossfading then figure out where to crossfade from.
            if (crossFadeIn > 0) {
                if (isImmediate) {
                    // Queue will be cleared so fade in from current.
                    currentBlock?.let { setupCrossFade(it, frameIndex, this) }
                } else {
                    val endBlock = getEndBlock()
                    if (endBlock != null) {
                        setupCrossFade(endBlock, endBlock.startFrame + endBlock.numFrames, this)
                    }
                }
            }

            if (isImmediate) {
                clearQueue()
            }

            blocks.add(this)

            if (isAutoDisableEnabled) {
                getTargetUnit()?.isEnabled = true
            }
        }
    }

    private fun getUnderlyingDataAndFrame(data: SequentialData, startFrame: Int): Pair<SequentialData, Int> {
        var d = data
        var f = startFrame
        while (d is SequentialDataCrossfade) {
            val tgt = d.target ?: break
            f += d.targetStartIndex / tgt.channelsPerFrame
            d = tgt
        }
        return Pair(d, f)
    }

    protected fun setupCrossFade(sourceCommand: QueueDataCommand, sourceStartFrame: Int, targetCommand: QueueDataCommand) {
        var crossFrames = targetCommand.crossFadeIn
        val (sourceData, realSourceStartFrame) = getUnderlyingDataAndFrame(sourceCommand.currentData, sourceStartFrame)
        val (targetData, realTargetStartFrame) = getUnderlyingDataAndFrame(targetCommand.currentData, targetCommand.startFrame)

        var effectiveSourceStartFrame = realSourceStartFrame
        val remainingSource = max(sourceData.numFrames - max(effectiveSourceStartFrame, 0), 0)

        // If remainingSource is less than crossFrames (e.g. loop reached the end of the sample),
        // adjust effectiveSourceStartFrame backwards so we can crossfade from the tail of the sample.
        if (remainingSource < crossFrames && sourceData.numFrames >= crossFrames) {
            effectiveSourceStartFrame = max(sourceData.numFrames - crossFrames, 0)
        } else if (crossFrames > remainingSource) {
            crossFrames = remainingSource
        }

        if (crossFrames > 0) {
            // The SequentialDataCrossfade should continue to the end of the target
            // so that we can crossfade from it to the target.
            val remainingTarget = max(targetData.numFrames - max(realTargetStartFrame, 0), 0)
            targetCommand.crossfadeData.setup(
                sourceData,
                effectiveSourceStartFrame,
                crossFrames,
                targetData,
                realTargetStartFrame,
                remainingTarget)
            targetCommand.currentData = targetCommand.crossfadeData
            targetCommand.startFrame = 0
        }
    }

    fun createQueueDataCommand(queueableData: SequentialData): QueueDataCommand {
        return createQueueDataCommand(queueableData, 0, queueableData.numFrames)
    }

    fun createQueueDataCommand(queueableData: SequentialData, startFrame: Int, numFrames: Int): QueueDataCommand {
        val data = if (queueableData.channelsPerFrame != this.numChannels && this.numChannels == 1 && queueableData is FloatSample) {
            queueableData.toMono()
        } else {
            queueableData
        }
        if (data.channelsPerFrame != this.numChannels) {
            throw RuntimeException("Tried to queue " + data.channelsPerFrame + " channel data to a " + numChannels + " channel port.")
        }
        return QueuedBlock(data, startFrame, numFrames)
    }

    fun getEndBlock(): QueueDataCommand? {
        if (blocks.isNotEmpty()) {
            return blocks.last() as QueueDataCommand
        } else if (currentBlock != null) {
            return currentBlock
        } else {
            return null
        }
    }

    fun setCurrentBlock(currentBlock: QueueDataCommand?) {
        this.currentBlock = currentBlock
    }

    fun firePendingCallbacks() {
        if (loopingBlock != null) {
            loopingBlock?.callback?.looped(currentBlock!!)
            loopingBlock = null
        }
        if (finishingBlock != null) {
            val finished = finishingBlock!!
            finishingBlock = null
            finished.callback?.finished(
                currentBlock ?: finished
            ) // FIXME - Should this pass finishingBlock?!
            if (finished.isEndBlock) {
                checkAutoDisable()
            }
        }
    }

    fun hasMore(): Boolean {
        return (currentBlock != null) || blocks.isNotEmpty()
    }

    private fun checkBlock() {
        if (currentBlock == null && blocks.isNotEmpty()) {
            val block = blocks.removeAt(0) as QueueDataCommand
            setCurrentBlock(block)
            frameIndex = block.startFrame
            block.loopsLeft = block.numLoops
            block.callback?.started(block)
        }
    }

    private fun advanceFrameIndex() {
        frameIndex += 1
        frameCount += 1
        val cBlock = currentBlock ?: return
        
        // Are we done with this block?
        if (frameIndex >= (cBlock.startFrame + cBlock.numFrames)) {
            // Should we loop on this block based on a counter?
            if (cBlock.loopsLeft > 0) {
                cBlock.loopsLeft -= 1
                loopToStart()
            }
            // Should we loop forever on this block?
            else if (blocks.isEmpty() && cBlock.loopsLeft < 0) {
                loopToStart()
            }
            // We are done.
            else {
                if (cBlock.isAutoStop) {
                    autoStopPending = true
                }
                finishingBlock = cBlock
                setCurrentBlock(null)
            }
        }
    }

    private fun loopToStart() {
        val cBlock = currentBlock!!
        if (cBlock.crossFadeIn > 0) {
            setupCrossFade(cBlock, frameIndex, cBlock)
        }
        frameIndex = cBlock.startFrame
        loopingBlock = cBlock
    }

    fun readCurrentChannelDouble(channelIndex: Int): AudioSample {
        return currentBlock!!.currentData.readSample((frameIndex * numChannels) + channelIndex)
    }

    fun writeCurrentChannelDouble(channelIndex: Int, value: AudioSample) {
        currentBlock!!.currentData.writeSample((frameIndex * numChannels) + channelIndex, value)
    }

    fun beginFrame(synthesisPeriod: Double) {
        checkBlock()
        currentBlock?.let {
            normalizedRate = it.currentData.getRateScaler(frameIndex, synthesisPeriod)
        }
    }

    fun endFrame() {
        advanceFrameIndex()
        isTargetValid = true
    }

    fun readNextMonoDouble(synthesisPeriod: Double): AudioSample {
        beginFrame(synthesisPeriod)
        val value = currentBlock?.currentData?.readSample(frameIndex * numChannels) ?: 0.0f
        endFrame()
        return value
    }

    /** Clear the queue. Internal use only. */
    protected fun clearQueue() {
        blocks.clear()
        setCurrentBlock(null)
        isTargetValid = false
        autoStopPending = false
        frameIndex = 0
    }

    /** Queue the data to the port at a future time. */
    fun queue(queueableData: SequentialData, startFrame: Int, numFrames: Int, timeStamp: TimeStamp) {
        val command = createQueueDataCommand(queueableData, startFrame, numFrames)
        scheduleCommand(timeStamp.time) { command.run() }
    }

    /**
     * Queue the data to the port at a future time. Command will clear the queue before executing.
     */
    fun queueImmediate(queueableData: SequentialData, startFrame: Int, numFrames: Int, timeStamp: TimeStamp, crossFadeIn: Int = 0) {
        val command = createQueueDataCommand(queueableData, startFrame, numFrames)
        command.isImmediate = true
        command.crossFadeIn = crossFadeIn
        scheduleCommand(timeStamp.time) { command.run() }
    }

    /** Queue the data to the port at a future time. */
    fun queue(
        queueableData: SequentialData,
        startFrame: Int,
        numFrames: Int,
        timeStamp: TimeStamp,
        crossFadeIn: Int = 0,
        skipIfOthers: Boolean = false
    ) {
        val command = createQueueDataCommand(queueableData, startFrame, numFrames)
        command.crossFadeIn = crossFadeIn
        command.isSkipIfOthers = skipIfOthers
        scheduleCommand(timeStamp.time) { command.run() }
    }

    /** Queue the data to the port at a future time. */
    fun queueLoop(
        queueableData: SequentialData,
        startFrame: Int,
        numFrames: Int,
        timeStamp: TimeStamp,
        crossFadeIn: Int = 0,
        skipIfOthers: Boolean = false
    ) {
        queueLoop(queueableData, startFrame, numFrames, LOOP_IF_LAST, timeStamp, crossFadeIn, skipIfOthers)
    }

    /**
     * Queue the data to the port at a future time with a specified number of loops.
     */
    fun queueLoop(
        queueableData: SequentialData,
        startFrame: Int,
        numFrames: Int,
        numLoops: Int,
        timeStamp: TimeStamp,
        crossFadeIn: Int = 0,
        skipIfOthers: Boolean = false
    ) {
        val command = createQueueDataCommand(queueableData, startFrame, numFrames)
        command.numLoops = numLoops
        command.crossFadeIn = crossFadeIn
        command.isSkipIfOthers = skipIfOthers
        scheduleCommand(timeStamp.time) { command.run() }
    }

    /**
     * Queue the data to the port for looping at a future time. Command will clear the queue before executing.
     */
    fun queueLoopImmediate(queueableData: SequentialData, startFrame: Int, numFrames: Int, timeStamp: TimeStamp, crossFadeIn: Int = 0) {
        queueLoopImmediate(queueableData, startFrame, numFrames, LOOP_IF_LAST, timeStamp, crossFadeIn)
    }

    /**
     * Queue the data to the port for looping at a future time with a specified number of loops. Command will clear the queue before executing.
     */
    fun queueLoopImmediate(queueableData: SequentialData, startFrame: Int, numFrames: Int, numLoops: Int, timeStamp: TimeStamp, crossFadeIn: Int = 0) {
        val command = createQueueDataCommand(queueableData, startFrame, numFrames)
        command.isImmediate = true
        command.numLoops = numLoops
        command.crossFadeIn = crossFadeIn
        scheduleCommand(timeStamp.time) { command.run() }
    }

    /** Queue the entire data object for looping. */
    fun queueLoop(queueableData: SequentialData) {
        val totalFrames = queueableData.numFrames
        if (totalFrames <= 0) return
        queueLoop(queueableData, 0, totalFrames)
    }

    /**
     * Queue the data to the port for immediate use with a specified number of loops.
     */
    fun queueLoop(queueableData: SequentialData, startFrame: Int, numFrames: Int, numLoops: Int = LOOP_IF_LAST) {
        val command = createQueueDataCommand(queueableData, startFrame, numFrames)
        command.numLoops = numLoops
        queueCommand { command.run() }
    }

    /** Queue the data to the port for immediate looping. */
    fun queueLoopImmediate(queueableData: SequentialData, startFrame: Int, numFrames: Int) {
        queueLoopImmediate(queueableData, startFrame, numFrames, LOOP_IF_LAST)
    }

    /**
     * Queue the data to the port for immediate looping with a specified number of loops.
     */
    fun queueLoopImmediate(queueableData: SequentialData, startFrame: Int, numFrames: Int, numLoops: Int) {
        val command = createQueueDataCommand(queueableData, startFrame, numFrames)
        command.isImmediate = true
        command.numLoops = numLoops
        queueCommand { command.run() }
    }

    /**
     * Queue the data to the port at a future time. Request that the unit stop when this block is
     * finished.
     */
    fun queueStop(queueableData: SequentialData, startFrame: Int, numFrames: Int, timeStamp: TimeStamp) {
        val command = createQueueDataCommand(queueableData, startFrame, numFrames)
        command.isAutoStop = true
        scheduleCommand(timeStamp.time) { command.run() }
    }

    /** Queue the data to the port through the command queue ASAP. */
    fun queue(queueableData: SequentialData, startFrame: Int, numFrames: Int) {
        val command = createQueueDataCommand(queueableData, startFrame, numFrames)
        queueCommand { command.run() }
    }

    /**
     * Queue entire amount of data with no options.
     *
     * @param queueableData
     */
    fun queue(queueableData: SequentialData) {
        queue(queueableData, 0, queueableData.numFrames)
    }

    /** Schedule queueOn now! */
    fun queueOn(queueableData: SequentialData) {
        getSynthesisEngine()?.let {
            queueOn(queueableData, it.createTimeStamp())
        }
    }

    /** Schedule queueOff now! */
    fun queueOff(queueableData: SequentialData, ifStop: Boolean = false) {
        getSynthesisEngine()?.let {
            queueOff(queueableData, ifStop, it.createTimeStamp())
        }
    }

    /**
     * Convenience method that will queue the attack portion of a channelData and the sustain loop
     * if it exists. This could be used to implement a NoteOn method.
     */
    fun queueOn(queueableData: SequentialData, timeStamp: TimeStamp) {
        val totalFrames = queueableData.numFrames
        if (totalFrames <= 0) return
        val rawSusBegin = queueableData.sustainBegin
        val rawSusEnd = queueableData.sustainEnd
        val rawRelBegin = queueableData.releaseBegin
        val rawRelEnd = queueableData.releaseEnd
        if (rawSusBegin < 0) {
            // no sustain loop, handle release
            if (rawRelBegin < 0) {
                // No loops
                queueImmediate(queueableData, 0, totalFrames, timeStamp)
            } else {
                val relBegin = rawRelBegin.coerceIn(0, totalFrames)
                val relEnd = rawRelEnd.coerceIn(relBegin, totalFrames)
                if (relEnd > 0) {
                    queueImmediate(queueableData, 0, relEnd, timeStamp)
                }
                val size = relEnd - relBegin
                if (size > 0) {
                    queueLoop(queueableData, relBegin, size, timeStamp)
                }
            }
        } else {
            // yes sustain loop
            val susBegin = rawSusBegin.coerceIn(0, totalFrames)
            val susEnd = rawSusEnd.coerceIn(susBegin, totalFrames)
            if (susEnd > 0) {
                // Is there an initial portion before the sustain loop?
                if (susBegin > 0) {
                    val command = createQueueDataCommand(queueableData, 0, susBegin)
                    command.isImmediate = true
                    // If the sustain loop is empty then hold here until queueOff().
                    command.isSustainNext = true
                    scheduleCommand(timeStamp.time) { command.run() }
                }
                val loopSize = susEnd - susBegin
                if (loopSize > 0) {
                    queueLoop(queueableData, susBegin, loopSize, timeStamp)
                }
            }
        }
    }

    /**
     * Convenience method that will queue the decay portion of a SequentialData object, or the gap
     * and release loop portions if they exist. This could be used to implement a NoteOff method.
     *
     * @param ifStop Will setAutostop(true) if release portion queued without a release loop. This will
     *         stop execution of the unit.
     */
    fun queueOff(queueableData: SequentialData, ifStop: Boolean, timeStamp: TimeStamp) {
        val totalFrames = queueableData.numFrames
        if (totalFrames <= 0) return
        val rawSusBegin = queueableData.sustainBegin
        if (rawSusBegin >= 0) { /* Sustain loop? */
            val rawSusEnd = queueableData.sustainEnd.coerceIn(0, totalFrames)
            val rawRelBegin = queueableData.releaseBegin
            val rawRelEnd = queueableData.releaseEnd
            if (rawRelBegin < 0) { /* Sustain loop, no release loop. */
                var susEnd = rawSusEnd
                var size = totalFrames - susEnd
                if (size <= 0) {
                    size = 1
                    susEnd = totalFrames - 1
                }
                if (ifStop) {
                    queueStop(queueableData, susEnd, size, timeStamp)
                } else {
                    queue(queueableData, susEnd, size, timeStamp)
                }
            } else {
                val relBegin = rawRelBegin.coerceIn(0, totalFrames)
                val relEnd = rawRelEnd.coerceIn(relBegin, totalFrames)
                val relSize = relEnd - relBegin
                if (relBegin > rawSusEnd) {
                    // Queue gap between sustain and release loop.
                    queue(queueableData, rawSusEnd, relEnd - rawSusEnd, timeStamp)
                    if (relSize > 0) queueLoop(queueableData, relBegin, relSize, timeStamp)
                } else if (relSize > 0) {
                    // No gap between sustain and release.
                    queueLoop(queueableData, relBegin, relSize, timeStamp)
                }
            }
        }
    }

    private fun getTargetUnit(): UnitGenerator? {
        return autoDisableTarget ?: unitGenerator
    }

    /**
     * Specify a unit to be disabled when the data queue finishes.
     * The target unit is initially disabled until data is queued.
     *
     * @param unit the UnitGenerator (such as a Circuit or Voice) to disable when queue finishes.
     */
    fun setupAutoDisable(unit: UnitGenerator) {
        autoDisableTarget = unit
        setAutoDisableEnabled(true)
        // Start off disabled if queue is empty so we don't immediately swamp the CPU.
        if (!hasMore()) {
            getTargetUnit()?.isEnabled = false
        }
    }

    /**
     * Setup auto-disable targeting the UnitGenerator containing this port.
     */
    fun setupAutoDisable() {
        val target = unitGenerator ?: throw IllegalStateException("Port not added to a UnitGenerator")
        setupAutoDisable(target)
    }

    /**
     * Request the target UnitGenerator be disabled when data finishes.
     * The target is remembered, so auto disable can be turned off and on again.
     * When turned off, the target is enabled because nothing would enable it again.
     */
    fun setAutoDisableEnabled(enabled: Boolean) {
        val wasEnabled = isAutoDisableEnabled
        isAutoDisableEnabled = enabled
        if (wasEnabled && !enabled) {
            getTargetUnit()?.isEnabled = true
        }
    }

    /**
     * Called when the data queue reaches the end of data or is cleared.
     */
    fun checkAutoDisable() {
        if (isAutoDisableEnabled && !hasMore()) {
            getTargetUnit()?.disableAtEndOfBlock()
        }
    }

    fun clear(timeStamp: TimeStamp) {
        scheduleCommand(timeStamp.time) {
            clearQueue()
            checkAutoDisable()
        }
    }

    fun clear() {
        queueCommand {
            clearQueue()
            checkAutoDisable()
        }
    }

    fun writeNextSample(value: AudioSample) {
        checkBlock()
        currentBlock?.currentData?.writeSample(frameIndex, value)
        advanceFrameIndex()
    }

    fun testAndClearAutoStop(): Boolean {
        val temp = autoStopPending
        autoStopPending = false
        return temp
    }
}
