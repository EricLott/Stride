package run.companion

import android.media.AudioTrack
import android.os.Build
import android.os.SystemClock
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal data class ReplyAudio(val id:String, val runner:String, val speechEndMs:Long?)
internal data class PlaybackReading(val reply:ReplyAudio, val playedFrames:Long, val queuedFrames:Long,
    val firstProgress:Boolean, val interrupted:Boolean, val observedAtMs:Long) {
    val playedMs get()=playedFrames/24
    val queuedMs get()=queuedFrames/24
}

/** 24 kHz, mono, 16-bit PCM. Only the player writes to AudioTrack. */
internal class ResearchSpeaker(
    private val headFrames:()->Long,
    private val write:(ByteArray,Int,Int)->Int,
    private val flush:()->Unit,
    private val clockMs:()->Long={System.nanoTime()/1_000_000L},
    private val maxBufferFrames:Long=MAX_BUFFER_FRAMES
) {
    constructor(track:AudioTrack, maxBufferFrames:Long=MAX_BUFFER_FRAMES):this(
        {track.playbackHeadPosition.toLong() and 0xffffffffL},
        {bytes,offset,size -> track.write(bytes,offset,size,AudioTrack.WRITE_NON_BLOCKING)},
        {track.pause(); track.flush(); track.play()},
        SystemClock::elapsedRealtime,
        maxBufferFrames
    ) {
        // Keep the route's buffer capacity for jitter, but allow streaming to start with 60 ms.
        if(Build.VERSION.SDK_INT>=31)track.setStartThresholdInFrames(minOf(track.startThresholdInFrames,1440))
    }

    private data class Chunk(val generation:Long,val audio:ByteArray)
    private data class Segment(val reply:ReplyAudio,val start:Long,var end:Long,var started:Boolean=false)
    private val segments=ArrayDeque<Segment>()
    // Bound the buffered duration independently of how the provider splits deltas.
    private val queue=Channel<Chunk>(Channel.UNLIMITED)
    private val checkHead=Channel<Unit>(Channel.CONFLATED)
    private var generation=0L
    private var enqueuedFrames=0L
    private var closed=false

    @Synchronized fun offer(reply:ReplyAudio,audio:ByteArray):Boolean {
        if(closed || audio.isEmpty() || audio.size%2!=0)return false
        val frames=audio.size/2
        if(enqueuedFrames-headFrames()+frames>maxBufferFrames)return false
        if(!queue.trySend(Chunk(generation,audio)).isSuccess)return false
        val last=segments.lastOrNull()
        if(last?.reply?.id==reply.id)last.end+=frames
        else {
            segments.addLast(Segment(reply,enqueuedFrames,enqueuedFrames+frames))
            checkHead.trySend(Unit)
        }
        enqueuedFrames+=frames
        return true
    }

    @Synchronized fun hasAudio()=!closed && enqueuedFrames>headFrames()

    @Synchronized private fun readings(cut:Boolean):List<PlaybackReading> {
        val head=headFrames()
        val observedAt=clockMs()
        val result=mutableListOf<PlaybackReading>()
        for(segment in segments){
            val queued=segment.end-segment.start
            val played=(head-segment.start).coerceIn(0L,queued)
            val first=!segment.started && played>0
            val interrupted=cut && played<queued
            if(first || interrupted)result+=PlaybackReading(segment.reply,played,queued,first,interrupted,observedAt)
            if(first)segment.started=true
        }
        while(segments.size>1 && segments.first().end<=head)segments.removeFirst()
        return result
    }

    @Synchronized fun interrupt():List<PlaybackReading> {
        if(closed || enqueuedFrames==0L)return emptyList()
        val progress=readings(cut=true)
        generation++
        while(queue.tryReceive().isSuccess) { /* discard the interrupted generation */ }
        flush()
        segments.clear()
        enqueuedFrames=0
        return progress
    }

    suspend fun play(report:(PlaybackReading)->Unit)=coroutineScope {
        launch {
            for(signal in checkHead) {
                do {
                    readings(cut=false).forEach(report)
                    val waiting=synchronized(this@ResearchSpeaker){segments.any{!it.started}}
                    if(waiting)delay(15)
                }while(waiting)
            }
        }
        for(chunk in queue) {
            var offset=0
            while(offset<chunk.audio.size) {
                val written=synchronized(this@ResearchSpeaker) {
                    if(closed || chunk.generation!=generation)return@synchronized -1
                    write(chunk.audio,offset,chunk.audio.size-offset).also{check(it>=0){"Headset output failed"}}
                }
                if(written<0)break
                offset+=written
                if(written==0)delay(5)
            }
        }
    }

    @Synchronized fun close() {
        closed=true
        generation++
        segments.clear()
        queue.cancel()
        checkHead.cancel()
    }

    companion object {
        internal const val MAX_BUFFER_FRAMES=24_000L*24
    }
}
