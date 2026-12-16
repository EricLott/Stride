package run.companion

import android.content.Context
import android.content.ContextWrapper
import androidx.room.Room
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[33])
class RdTelemetryTest {
    private val app:Context get()=RuntimeEnvironment.getApplication()

    @Test fun destinationAndSeparateConsentAreRequired(){
        val tester=object:ContextWrapper(app){override fun getPackageName()="run.companion.research"}
        val regular=object:ContextWrapper(app){override fun getPackageName()="run.companion"}
        val prefs=app.getSharedPreferences("connection",0)
        val url="https://example.org"
        prefs.edit().putString("url",url).putString("token","sealed-test-only").apply()
        assertTrue(RdTelemetry.access(tester).grants.isEmpty())
        prefs.edit().putString("rdTarget",url).putString("rdActivity","activity").apply()
        assertEquals(listOf("activity"),RdTelemetry.access(tester).grants)
        assertTrue(RdTelemetry.access(tester).turns.isBlank())
        assertTrue(RdTelemetry.access(regular).grants.isEmpty())
        prefs.edit().putString("url",url+"/other").apply()
        assertTrue(RdTelemetry.access(tester).grants.isEmpty())
    }

    @Test fun onlyKnownTokenCountsAndModalitiesSurvive(){
        val raw=JSONObject("""{"promptTokenCount":18,"thoughtsTokenCount":2,"lat":21,"key":"private",
            "promptTokensDetails":[{"modality":"AUDIO","tokenCount":15},{"modality":"private","tokenCount":1}],
            "responseTokensDetails":[{"modality":"TEXT","tokenCount":5}]}""")
        val value=RdFields.usage(raw)
        assertEquals(4,value.length())
        assertEquals(15,value.getInt("prompt_audio"))
        assertEquals(5,value.getInt("response_text"))
        assertFalse(RdFields.transcript("Example Bearer secret").contains("secret"))
        assertEquals(2048,RdFields.transcript("hi ".repeat(1500)).length)
    }

    @Test fun missingReceiptRetriesAcrossRestartAndRevokedDataCannotBeSent()=runBlocking {
        fun open()=Room.databaseBuilder(app,RdDatabase::class.java,"rd-test.db").allowMainThreadQueries().build()
        val access=listOf("activity","turn")
        val first=open()
        try{
            val queue=first.queue()
            queue.enqueue(RdItem("one","activity","""{"id":"one"}"""))
            queue.enqueue(RdItem("two","turn","""{"id":"two"}"""))
            assertTrue(runCatching{queue.deliver(access){"""{"ok":true,"ids":["wrong","two"]}"""}}.isFailure)
        }finally{first.close()}
        val second=open()
        try{
            val queue=second.queue()
            assertEquals(2,queue.batch(access).size)
            queue.revoke(listOf("activity"))
            assertTrue(queue.deliver(access){body->
                assertFalse(body.contains("two"))
                """{"ok":true,"ids":["one"]}"""
            })
            assertFalse(queue.deliver(access){error("Already acknowledged")})
        }finally{second.close()}
    }

    @Test fun queueDiscardsOnlyTheOldestRowsAtCapacity()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(app,RdDatabase::class.java).allowMainThreadQueries().build()
        try{
            db.openHelper.writableDatabase.execSQL("""
                WITH RECURSIVE ids(i) AS (VALUES(1) UNION ALL SELECT i+1 FROM ids WHERE i<2048)
                INSERT INTO RdItem(id,grant,json) SELECT CAST(i AS TEXT),'activity','{}' FROM ids
            """)
            db.queue().enqueue(RdItem("latest","activity","{}"))
            assertEquals("2",db.queue().batch(listOf("activity")).first().id)
        }finally{db.close()}
    }
}
