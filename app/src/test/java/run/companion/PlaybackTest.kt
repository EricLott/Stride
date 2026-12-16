package run.companion

import org.junit.Assert.*
import org.junit.Test

class PlaybackTest{
    @Test fun lateChunksStaySilent(){
        val p=Playback()
        p.created("cue",1000)
        assertFalse(p.allow("cue",31000))
        assertFalse(p.allow("cue",31020))
        p.created("reply",null)
        assertFalse(p.allow("cue",31040))
        assertTrue(p.allow("reply",31040))
    }
    @Test fun interruptionBeforeOrAfterCreation(){
        val p=Playback()
        p.interrupt(2000)
        p.created("late",1000)
        assertFalse(p.allow("late",2001))
        p.created("new",3000)
        assertTrue(p.allow("new",4000))
        p.interrupt(4100)
        assertFalse(p.allow("new",4500))
        p.created("reply",null)
        p.done("new")
        assertTrue(p.allow("reply",5000))
        p.done("reply")
        assertFalse(p.allow("reply",5010))
    }
}
