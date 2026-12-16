package run.companion

import org.junit.Assert.*
import org.junit.Test

class ResearchVoiceTest {
    @Test fun onlyMatchingCreateErrorsOrMatchingResponseCompletionReleaseTheSlot(){
        val slot=ResearchResponseSlot()
        val first=slot.reserve()!!
        assertNull(slot.reserve())
        assertFalse(slot.failed("config-update"))
        assertFalse(slot.created("old-create","other"))
        assertTrue(slot.created(first,"response-1"))
        assertFalse(slot.matches("old-response"))
        assertTrue(slot.matches("response-1"))
        assertFalse(slot.failed(first))
        assertFalse(slot.done("old-response"))
        assertTrue(slot.done("response-1"))
        val second=slot.reserve()!!
        assertNotEquals(first,second)
        assertFalse(slot.done("response-1"))
        assertTrue(slot.failed(second))
        assertFalse(slot.occupied)
    }

    @Test fun silentGeneratedRepliesAndToolsNeverReachHistoryOrSettings(){
        val rows=mutableListOf<TranscriptEntry>()
        val chat=ResearchTurns(42,true){rows.add(it)}
        chat.runnerStarted("marker",100)
        chat.committed("marker")
        chat.takeQuestion()
        assertTrue(chat.runnerPending)
        assertFalse(chat.authorizesTool("marker","set_pace_watch"))
        chat.coachTranscript("silent","I can do that.",240,true)
        chat.transcript("marker","runner","Mark that.",250)
        assertFalse(chat.runnerPending)
        assertFalse(chat.authorizesTool("marker","set_pace_watch"))
        assertEquals(listOf("marker"),rows.map{it.itemId})
        chat.runnerStarted("ask",300)
        chat.committed("ask")
        chat.takeQuestion()
        chat.coachStarted("answer",340)
        chat.coachTranscript("answer","I will monitor your pace.",350,true)
        chat.transcript("ask","runner","Watch my pace.",400)
        assertTrue(chat.authorizesTool("ask","set_pace_watch"))
        assertFalse(chat.authorizesTool("ask","set_preference"))
        chat.audioQueued("answer")
        chat.audioQueued("answer")
        assertEquals(listOf("marker","ask","answer"),rows.map{it.itemId})
        assertEquals(340L,rows.last().atMs)
    }

    @Test fun failedTranscriptionReleasesPendingTurnAndAudio(){
        val chat=ResearchTurns(42,true){}
        chat.runnerStarted("a",100)
        chat.committed("a")
        chat.takeQuestion()
        chat.transcriptionFailed("older")
        assertTrue(chat.runnerPending)
        chat.transcriptionFailed("a")
        assertFalse(chat.runnerPending)
        assertFalse(chat.canPlayReply("a"))
        assertFalse(chat.permits("a"))
    }

    @Test fun toolRequestsMatchTheRunnerIntentAndScope(){
        fun permission(words:String,name:String,enabled:Boolean?=null,global:Boolean=false):Boolean{
            val chat=ResearchTurns(42,true){}
            chat.runnerStarted("turn",100)
            chat.transcript("turn","runner",words,200)
            chat.takeQuestion()
            return chat.authorizesTool("turn",name,enabled,global)
        }
        assertFalse(permission("I watch TV while running.","set_pace_watch",true))
        assertFalse(permission("I don't want you to watch my pace.","set_pace_watch",true))
        assertTrue(permission("Please stop monitoring my pace.","set_pace_watch",false))
        assertFalse(permission("Please stop monitoring my pace.","set_pace_watch",true))
        assertTrue(permission("Can you tell me if my pace drops?","set_pace_watch",true))
        assertFalse(permission("Don't be quieter.","set_preference"))
        assertTrue(permission("Can you talk less?","set_preference"))
        assertFalse(permission("Can you talk less?","set_preference",global=true))
        assertTrue(permission("Please be quieter for all my companions.","set_preference",global=true))
    }

    @Test fun conversationStartsAtCommitAndDoesNotRequestTheSameReplyTwice(){
        val chat=ResearchTurns(42L,true){}
        chat.runnerStarted("a",100L)
        chat.committed("a")
        assertEquals("a",chat.takeQuestion())
        assertFalse(chat.canPlayReply("a"))
        chat.transcript("a","runner","I'm trying a new route today.",1500L)
        assertTrue(chat.canPlayReply("a"))
        assertNull(chat.takeQuestion())
        chat.runnerStarted("b",2000L)
        chat.committed("b")
        assertEquals("b",chat.takeQuestion())
        chat.transcript("b","runner","Mark that.",2500L)
        assertFalse(chat.permits("b"))
        assertFalse(chat.canPlayReply("b"))
        assertFalse(chat.canPlayReply("a"))
    }

    @Test fun conversationAcceptsAStatementWhenTheTranscriptArrivesFirst(){
        val chat=ResearchTurns(42L,true){}
        chat.runnerStarted("a",100L)
        chat.transcript("a","runner","That hill surprised me.",800L)
        chat.committed("a")
        assertEquals("a",chat.takeQuestion())
        assertTrue(chat.canPlayReply("a"))
        assertNull(chat.takeQuestion())
    }

    private val entries=mutableListOf<TranscriptEntry>()
    private val turns=ResearchTurns(42L){entries.add(it)}

    private fun say(text:String,id:String="turn"):String?{
        turns.runnerStarted(id,1000L)
        turns.transcript(id,"runner",text,5000L)
        return turns.takeQuestion()
    }

    @Test fun fieldRequestsAuthorizeOnlyTheRequestedTriggerInQuestionMode() {
        assertEquals("timer", say("Remind me in five minutes", "timer"))
        assertTrue(turns.authorizesTool("timer", "set_run_cue", cueKind = "timer"))
        assertFalse(turns.authorizesTool("timer", "set_run_cue", cueKind = "distance"))
        assertFalse(turns.authorizesTool("timer", "set_run_cue", cueKind = "timer", cueId = "cue-1"))

        assertEquals("distance", say("Tell me when I reach 3K", "distance"))
        assertTrue(turns.authorizesTool("distance", "set_run_cue", cueKind = "distance"))
        assertFalse(turns.authorizesTool("distance", "set_run_cue", cueKind = "timer"))
        assertFalse(turns.authorizesTool("timer", "set_run_cue", cueKind = "timer"))
    }

    @Test fun listEditAndCancelUseSeparatePermissions() {
        assertEquals("list", say("Which cues are active", "list"))
        assertTrue(turns.authorizesTool("list", "list_run_cues"))
        assertFalse(turns.authorizesTool("list", "cancel_run_cue", cueKind = "timer", cueId = "cue-1"))

        assertEquals("edit", say("Change my timer to two minutes", "edit"))
        assertTrue(turns.authorizesTool("edit", "list_run_cues"))
        assertTrue(turns.authorizesTool("edit", "set_run_cue", cueKind = "timer", cueId = "cue-1"))
        assertFalse(turns.authorizesTool("edit", "set_run_cue", cueKind = "timer"))
        assertFalse(turns.authorizesTool("edit", "set_run_cue", cueKind = "distance", cueId = "cue-2"))

        assertEquals("cancel", say("Cancel my timer", "cancel"))
        assertTrue(turns.authorizesTool("cancel", "cancel_run_cue", cueKind = "timer", cueId = "cue-1"))
        assertFalse(turns.authorizesTool("cancel", "cancel_run_cue", cueKind = "distance", cueId = "cue-2"))

        assertEquals("named", say("Cancel cue 2", "named"))
        assertTrue(turns.authorizesTool("named", "cancel_run_cue", cueId = "cue-2"))
        assertFalse(turns.authorizesTool("named", "cancel_run_cue", cueId = "cue-1"))
    }

    @Test fun incidentalWordsAndNegationCannotSetOrCancelAReminder() {
        val chat = ResearchTurns(42, true) {}
        listOf("I usually set a timer for five minutes.", "Please don't remind me in five minutes.",
            "Tell me about running three kilometers.", "Cancel my appointment after the timer.",
            "Change my shoes before the five minute timer.").forEachIndexed { index, text ->
            val id = index.toString()
            chat.runnerStarted(id, 100)
            chat.transcript(id, "runner", text, 120)
            chat.takeQuestion()
            assertFalse(text, chat.authorizesTool(id, "set_run_cue", cueKind = "timer"))
            assertFalse(text, chat.authorizesTool(id, "set_run_cue", cueKind = "distance"))
            assertFalse(text, chat.authorizesTool(id, "set_run_cue", cueKind = "timer", cueId = "cue-1"))
            assertFalse(text, chat.authorizesTool(id, "cancel_run_cue", cueKind = "timer", cueId = "cue-1"))
        }
        say("Tell me when my pace goes over six minutes per kilometer")
        assertTrue(turns.authorizesTool("turn", "set_pace_watch", enablePace = true))
        assertFalse(turns.authorizesTool("turn", "set_run_cue", cueKind = "timer"))
        assertFalse(turns.authorizesTool("turn", "set_run_cue", cueKind = "distance"))
    }

    @Test fun editsAndCancellationsRequireOneMatchingActiveCue() {
        val active = mapOf("cue-1" to "timer", "cue-2" to "timer", "cue-3" to "distance", "pace" to "pace")
        fun allowed(words: String, id: String, editing: Boolean = false): Boolean {
            assertEquals(words, say(words, words))
            val tool = if (editing) "set_run_cue" else "cancel_run_cue"
            return turns.authorizesTool(words, tool, cueId = id, cueKind = active[id], candidateIds = active)
        }
        assertFalse(allowed("Cancel my reminder", "cue-3"))
        assertFalse(allowed("Cancel my timer", "cue-2"))
        assertTrue(allowed("Cancel my distance reminder", "cue-3"))
        assertTrue(allowed("Cancel cue one", "cue-1"))
        assertFalse(allowed("Cancel cue number two", "cue-1"))
        assertTrue(allowed("Change cue-2 to five minutes", "cue-2", editing = true))
        assertFalse(allowed("Change my reminder to five minutes", "cue-2", editing = true))
        assertTrue(allowed("Cancel the pace alert", "pace"))
    }

    @Test fun marksSilentlyAndKeepsPreviousExchange(){
        assertEquals("ask",say("what's my pace","ask"))
        turns.coachStarted("answer",2000L)
        turns.transcript("answer","coach","Six minutes per kilometer.",2400L)
        turns.runnerStarted("bookmark",3000L)
        turns.transcript("bookmark","runner","Stride, mark that!",4200L)
        turns.transcript("bookmark","runner","Stride, mark that!",4300L)
        assertNull(turns.takeQuestion())
        assertEquals(listOf("ask","answer","bookmark"),entries.map{it.itemId})
        assertEquals(listOf(1000L,2000L,3000L),entries.map{it.atMs})
        assertTrue(entries.last().marked)
        assertFalse(entries.first().marked)
        assertNull(say("Mark that?", "second bookmark"))
        assertTrue(entries.last().marked)
    }

    @Test fun recordsThinkingAloudWithoutSpeaking(){
        listOf("When I run, the headset glitches.","What I mean is it talks too much.",
            "Let me think out loud.", "My pace feels good.").forEachIndexed { i, note ->
            assertNull(say(note,"note-$i"))
        }
        assertEquals(4,entries.size)
    }

    @Test fun acceptsQuestionsAndExplicitRequestsWithoutAsrPunctuation(){
        listOf("can you hear me","how far have I run","what is my pace","Stride, walk me through the bug",
            "give me my average pace","Any idea why?").forEachIndexed { i, question ->
            val id="question-$i"
            assertEquals(id,say(question,id))
            assertTrue(turns.permits(id))
            assertNull(turns.takeQuestion())
        }
    }

    @Test fun oldTranscriptionsAreSavedAtTheirStartTimeButDoNotTriggerReplies(){
        turns.runnerStarted("a",2000L)
        turns.runnerStarted("b",4000L)
        turns.transcript("b","runner","Just thinking.",5000L)
        turns.transcript("a","runner","What was my pace?",6000L)
        assertNull(turns.takeQuestion())
        assertEquals(2000L,entries.last().atMs)
    }

    @Test fun newSpeechInvalidatesAnOutstandingReply(){
        assertEquals("one",say("how am I doing","one"))
        turns.runnerStarted("two",2500L)
        assertFalse(turns.permits("one"))
        assertFalse(turns.permits(""))
    }
}
