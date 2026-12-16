package run.companion

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class ResearchSpeakerTest {
    private val reply=ReplyAudio("reply","runner",1000L)

    @Test fun reportsPlaybackOnlyAfterTheHeadMovesEvenAfterTheLastWrite()=runBlocking {
        var head=0L
        val wrote=CompletableDeferred<Unit>()
        val events=Channel<PlaybackReading>(Channel.UNLIMITED)
        val speaker=ResearchSpeaker({head},{_,_,count->wrote.complete(Unit);count},{head=0},{1240L})
        val player=launch{speaker.play{events.trySend(it)}}
        try {
            assertTrue(speaker.offer(reply,ByteArray(4800))) // 100 ms
            withTimeout(2000){wrote.await()}
            delay(30)
            assertTrue(events.tryReceive().isFailure)
            head=960 // 40 ms rendered
            val started=withTimeout(2000){events.receive()}
            assertTrue(started.firstProgress)
            assertFalse(started.interrupted)
            assertEquals(40L,started.playedMs)
            assertEquals(1240L,started.observedAtMs)
            val cut=speaker.interrupt().single()
            assertEquals(reply,cut.reply)
            assertFalse(cut.firstProgress)
            assertTrue(cut.interrupted)
            assertEquals(40L,cut.playedMs)
            assertEquals(100L,cut.queuedMs)
            assertFalse(speaker.hasAudio())
            assertTrue(speaker.interrupt().isEmpty())
        }finally{player.cancelAndJoin();speaker.close()}
    }

    @Test fun interruptedPartialWriteCannotLeakIntoTheNextReply()=runBlocking {
        val attempted=CompletableDeferred<Unit>()
        val resumed=CompletableDeferred<Unit>()
        var flushed=false
        var staleWrites=0
        val speaker=ResearchSpeaker({0L},{bytes,offset,size->
            if(bytes.first()==1.toByte()) {
                if(flushed)staleWrites++
                if(offset==0)2 else {attempted.complete(Unit);0}
            }else {resumed.complete(Unit);size}
        },{flushed=true})
        val player=launch{speaker.play{}}
        try {
            speaker.offer(reply,ByteArray(48){1})
            withTimeout(2000){attempted.await()}
            val cut=speaker.interrupt().single()
            assertTrue(cut.interrupted)
            assertFalse(cut.firstProgress)
            assertEquals(0L,cut.playedFrames)
            speaker.offer(reply.copy(id="next"),ByteArray(48){2})
            withTimeout(2000){resumed.await()}
            assertEquals(0,staleWrites)
        }finally{player.cancelAndJoin();speaker.close()}
    }

    @Test fun measuresEachQueuedItemSeparatelyAndIgnoresDrainedAudio() {
        var head=0L
        val speaker=ResearchSpeaker({head},{_,_,count->count},{head=0})
        speaker.offer(reply,ByteArray(4800))
        val next=reply.copy(id="second")
        speaker.offer(next,ByteArray(2400))
        head=2640
        val observed=speaker.interrupt()
        assertFalse(observed[0].interrupted)
        assertEquals(100L,observed[0].playedMs)
        assertEquals(next,observed[1].reply)
        assertEquals(10L,observed[1].playedMs)
        assertEquals(50L,observed[1].queuedMs)
        speaker.close()
    }

    @Test fun boundsQueuedDurationIndependentlyOfTheNumberOfDeltas() {
        val speaker=ResearchSpeaker({0L},{_,_,count->count},{})
        repeat(240){assertTrue(speaker.offer(reply,ByteArray(4800)))}
        assertFalse(speaker.offer(reply,ByteArray(2)))
        val cut=speaker.interrupt().single()
        assertEquals(24_000L,cut.queuedMs)
        assertTrue(speaker.offer(reply.copy(id="next"),ByteArray(2)))
        speaker.close()
        assertFalse(speaker.offer(reply,ByteArray(2)))
    }
}
