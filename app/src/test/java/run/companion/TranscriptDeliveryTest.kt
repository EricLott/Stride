package run.companion

import android.content.Context
import android.content.ContextWrapper
import androidx.room.Room
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[33])
class TranscriptDeliveryTest {
    @get:Rule val temp=TemporaryFolder()
    private val app:Context get()=RuntimeEnvironment.getApplication()
    private val target="https://desktop-c33qs9o.tailaa60b1.ts.net:8443"
    private fun database(name:String)=Room.databaseBuilder(app,Data::class.java,name)
        .addMigrations(*Data.MIGRATIONS).allowMainThreadQueries().build()
    private fun turn(id:String,run:Long=1700000000000L)=TranscriptEntry(run,id,"runner","Mark that.",1200L,true)

    @Test fun successfulHealthOrUnrelatedReceiptCannotAcknowledgeATurn(){
        assertTrue(validDesktopReceipt("""{"ok":true,"runId":1700000000000}""",1700000000000L))
        assertFalse(validDesktopReceipt("""{"ok":true}""",71))
        assertFalse(validDesktopReceipt("""{"ok":true,"runId":72}""",71))
        assertFalse(validDesktopReceipt("""{"ok":"true","runId":"71"}""",71))
        assertFalse(validDesktopReceipt("a proxy page",71))
    }

    @Test fun optInIsScopedToExactBackendAndTesterPackage(){
        val tester=object:ContextWrapper(app){override fun getPackageName()="run.companion.research"}
        val other=object:ContextWrapper(app){override fun getPackageName()="run.companion"}
        assertTrue(TranscriptDelivery.enabled(tester,"$target/"))
        assertFalse(TranscriptDelivery.enabled(other,target))
        assertFalse(TranscriptDelivery.enabled(tester,"$target/other"))
        assertFalse(TranscriptDelivery.enabled(tester,"https://desktop-c33qs9o.tailaa60b1.ts.net"))
        assertNull(TranscriptDelivery.destination("https://user:pass@example.org"))
        assertNull(TranscriptDelivery.destination("http://example.org"))
        TranscriptDelivery.disable(tester)
        assertFalse(TranscriptDelivery.enabled(tester,target))
    }

    @Test fun priorVersionBacklogGetsReceiptsOnlyAfterAcceptanceEvenAfterRestart()=runBlocking {
        val name="stride-prior-release-copy.db"
        app.openOrCreateDatabase(name,Context.MODE_PRIVATE,null).use{old->
            old.execSQL("CREATE TABLE Workout (id INTEGER NOT NULL PRIMARY KEY, ms INTEGER NOT NULL, meters REAL NOT NULL, status TEXT NOT NULL)")
            old.execSQL("CREATE TABLE Setting (owner TEXT NOT NULL, name TEXT NOT NULL, value TEXT NOT NULL, PRIMARY KEY(owner,name))")
            old.execSQL("CREATE TABLE TranscriptEntry (runId INTEGER NOT NULL, itemId TEXT NOT NULL, role TEXT NOT NULL, text TEXT NOT NULL, atMs INTEGER NOT NULL, marked INTEGER NOT NULL, PRIMARY KEY(runId,itemId,role))")
            old.execSQL("INSERT INTO TranscriptEntry VALUES(71,'a','runner','Mark that.',500,1)")
            old.version=2
        }
        val directory=temp.newFolder("synthetic-desktop")
        val desktop=DesktopTranscriptFixture(directory)
        var attempts=0
        try{
            val firstOpen=database(name)
            try{
                val store=firstOpen.store()
                assertEquals(1,store.pendingTranscriptCount(target).first())
                val broken=TranscriptOutbox(store){runId,body->
                    desktop.post(runId,body)
                    attempts++
                    throw IOException("The acknowledgement was lost")
                }
                try{ broken.drain(target);fail("Expected an interrupted copy") }catch(_:IOException){}
                assertEquals(1,store.pendingTranscriptCount(target).first())
            }finally{firstOpen.close()}
            val secondOpen=database(name)
            try {
                val store=secondOpen.store()
                val recovered=TranscriptOutbox(store){runId,body->desktop.post(runId,body);attempts++}
                assertEquals(DeliveryResult(1,0),recovered.drain(target))
                assertEquals(DeliveryResult(0,0),recovered.drain(target))
                assertEquals(2,attempts)
                assertEquals(0,store.pendingTranscriptCount(target).first())
                assertEquals(1,store.pendingTranscriptCount("https://other.example").first())
                val saved=JSONObject(directory.resolve("run-71.json").readText())
                assertEquals(71,saved.getInt("runId"))
                assertEquals(1,saved.getJSONArray("entries").length())
                val entry=saved.getJSONArray("entries").getJSONObject(0)
                assertEquals("a",entry.getString("itemId"))
                assertEquals("runner",entry.getString("role"))
                assertEquals(500,entry.getLong("atMs"))
                assertTrue(entry.getBoolean("marked"))
                assertEquals("Mark that.",entry.getString("text"))
                assertEquals("Mark that.",store.transcript(71).first().single().text)
            }finally{secondOpen.close()}
        }finally{desktop.close();app.deleteDatabase(name)}
    }

    @Test fun oneConflictDoesNotBlockOtherRunsOrChangesDuringDelivery()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(app,Data::class.java).allowMainThreadQueries().build()
        try{
            val store=db.store()
            listOf(turn("first"),turn("conflict"),turn("second"),turn("another-run",91)).forEach{store.saveTranscript(it)}
            val saved=mutableSetOf<String>()
            val sender=TranscriptOutbox(store){_,body->
                val rows=JSONObject(body).getJSONArray("entries")
                val ids=(0 until rows.length()).map{rows.getJSONObject(it).getString("itemId")}
                if("conflict" in ids)throw DesktopHttpError(409)
                if(saved.isEmpty())store.saveTranscript(turn("arrived-during-upload",92))
                saved.addAll(ids)
            }
            assertEquals(DeliveryResult(4,1),sender.drain(target))
            assertEquals(setOf("first","second","another-run","arrived-during-upload"),saved)
            assertEquals(1,store.pendingTranscriptCount(target).first())
            store.saveTranscript(turn("first").copy(text="duplicate write"))
            assertEquals("Mark that.",store.transcript(turn("first").runId).first().first{it.itemId=="first"}.text)
        }finally{db.close()}
    }

    @Test fun longTurnPartsStayInBoundsAndPreserveUnicode()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(app,Data::class.java).allowMainThreadQueries().build()
        try{
            val store=db.store()
            val text="x".repeat(32767)+"🌱"+"é".repeat(80000)
            store.saveTranscript(turn("wordy").copy(text=text))
            val ids=mutableSetOf<String>()
            val joined=StringBuilder()
            val result=TranscriptOutbox(store){_,body->
                assertTrue(body.toByteArray().size<=256*1024)
                val entries=JSONObject(body).getJSONArray("entries")
                for(i in 0 until entries.length()){
                    val row=entries.getJSONObject(i)
                    assertTrue(ids.add(row.getString("itemId")))
                    assertTrue(row.getString("text").length<=32768)
                    joined.append(row.getString("text"))
                }
            }.drain(target)
            assertEquals(DeliveryResult(1,0),result)
            assertEquals(text,joined.toString())
        }finally{db.close()}
    }
}
