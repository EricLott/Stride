package run.companion

import android.content.Context
import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

const val RD_PROFILE = "Stride R&D"

@Entity data class Workout(@PrimaryKey val id:Long, val ms:Long, val meters:Double, val status:String,
    @ColumnInfo(defaultValue="0") val manual:Boolean=false)
@Entity(primaryKeys=["runId","endMs"], foreignKeys=[
    ForeignKey(entity=Workout::class,parentColumns=["id"],childColumns=["runId"],onDelete=ForeignKey.CASCADE)
])
data class RunSegment(val runId:Long,val endMs:Long,val startMs:Long,val startMeters:Double,val endMeters:Double,
    val section:Int,val coverage:Int=0)
@Entity(primaryKeys=["runId","activeMs","segment"], foreignKeys=[
    ForeignKey(entity=Workout::class,parentColumns=["id"],childColumns=["runId"],onDelete=ForeignKey.CASCADE)
])
data class LocalTrackPoint(val runId:Long,val activeMs:Long,val segment:Int,val latitude:Double,val longitude:Double,val altitude:Double?=null)
data class RecordedRoute(val runId:Long,val samples:Long)
@Entity(foreignKeys=[
    ForeignKey(entity=Workout::class,parentColumns=["id"],childColumns=["runId"],onDelete=ForeignKey.CASCADE)
])
data class WorkoutJournalEntry(
    @PrimaryKey val runId:Long, val note:String="", val shoe:String="", val loopName:String="", val exertion:Int?=null,
    val title:String="",val tag:String=""
)
@Entity(primaryKeys=["runId","photoId"],foreignKeys=[
    ForeignKey(entity=Workout::class,parentColumns=["id"],childColumns=["runId"],onDelete=ForeignKey.CASCADE)
])
data class JournalPhoto(val runId:Long,val photoId:String,val jpeg:ByteArray)
enum class PhotoResult { Added, Duplicate, Full }
data class RunLabels(val runId:Long,val shoe:String,val loopName:String,val exertion:Int?)
@Entity(primaryKeys=["owner","name"]) data class Setting(val owner:String,val name:String,val value:String)
@Entity(primaryKeys=["runId","itemId","role"])
data class TranscriptEntry(
    val runId:Long, val itemId:String, val role:String, val text:String, val atMs:Long, val marked:Boolean=false
)
@Entity(primaryKeys=["destination","runId","itemId","role"])
data class TranscriptReceipt(val destination:String,val runId:Long,val itemId:String,val role:String)
data class RunDeliveryCounts(val total:Int,val received:Int)
data class PendingTurn(val cursor:Long,@Embedded val entry:TranscriptEntry)
private const val UNSENT = """ FROM TranscriptEntry t WHERE NOT EXISTS (
    SELECT 1 FROM TranscriptReceipt r WHERE r.destination=:destination AND r.runId=t.runId
    AND r.itemId=t.itemId AND r.role=t.role)"""
@Dao interface Store : CoachStore {
    @Query("SELECT * FROM Setting WHERE owner=:profile AND name='GeminiVoice'") suspend fun voiceRows(profile:String):List<Setting>
    @Transaction suspend fun saveLiveVoice(profile:String,old:String,next:String):Boolean {
        if(!isActiveProfile(profile) || voiceRows(profile).liveVoice(profile).encode()!=old)return false
        val row=Setting(profile,"GeminiVoice",next)
        require(listOf(row).liveVoice(profile).encode()==next)
        save(row)
        return true
    }
    @Transaction suspend fun savePersona(profile:String,old:Persona?,next:Persona):Boolean = writePersona(profile,old,next)
    @Query("SELECT * FROM Setting WHERE name='Persona'") suspend fun personaRows():List<Setting>
    @Transaction suspend fun saveRunDisplay(profile:String,old:RunDisplay,next:RunDisplay):Boolean =
        writeRunDisplay(profile,old,next)
    @Transaction suspend fun updateTarget(profile:String,period:LogPeriod,km:String?,minutes:String?,frequency:Int?):Boolean {
        if(!isActiveProfile(profile)) return false
        val old=settingsForGoal().goals(period)
        fun number(n:Double?)=n?.let{java.math.BigDecimal.valueOf(it).stripTrailingZeros().toPlainString()}.orEmpty()
        saveGoals(period,km ?: number(old.km),minutes ?: number(old.minutes),(frequency ?: old.frequency)?.toString().orEmpty())
        return true
    }
    @Query("SELECT * FROM Setting WHERE owner='training:personal-goals'") suspend fun settingsForGoal():List<Setting>
    @Insert(onConflict=OnConflictStrategy.IGNORE) suspend fun insertCheckpoint(row:Workout):Long
    @Query("""UPDATE Workout SET ms=:ms, meters=:meters, status=:status
        WHERE id=:id AND status IN ('Running','Paused') AND ms<=:ms AND meters<=:meters""")
    suspend fun advanceCheckpoint(id:Long,ms:Long,meters:Double,status:String)
    @Transaction suspend fun checkpoint(row:Workout){
        if(insertCheckpoint(row)==-1L)advanceCheckpoint(row.id,row.ms,row.meters,row.status)
    }
    @Upsert suspend fun save(row:Workout)
    @Insert(onConflict=OnConflictStrategy.IGNORE) suspend fun saveTrackPoint(point:LocalTrackPoint)
    @Query("SELECT * FROM LocalTrackPoint WHERE runId=:runId ORDER BY activeMs,segment")
    fun trackPoints(runId:Long):Flow<List<LocalTrackPoint>>
    @Query("""SELECT w.id AS runId,(SELECT COUNT(*) FROM LocalTrackPoint p WHERE p.runId=w.id) AS samples
        FROM Workout w WHERE w.status='Finished' AND EXISTS(SELECT 1 FROM LocalTrackPoint p WHERE p.runId=w.id)
        ORDER BY w.id DESC LIMIT MAX(0,MIN(:limit,5)) OFFSET MAX(0,:skip)""")
    fun routePage(limit:Int,skip:Long):Flow<List<RecordedRoute>>
    @Query("""SELECT w.* FROM Workout w WHERE w.status='Finished'
        AND EXISTS(SELECT 1 FROM LocalTrackPoint p WHERE p.runId=w.id LIMIT 1 OFFSET 1)
        ORDER BY w.id DESC LIMIT 100""")
    fun recentRouteWorkouts():Flow<List<Workout>>
    @Query("""SELECT * FROM LocalTrackPoint WHERE runId=:id AND activeMs BETWEEN :start AND :end
        ORDER BY activeMs,segment LIMIT MAX(0,MIN(:limit,20001)) OFFSET MAX(0,:skip)""")
    fun trackWindow(id:Long,start:Long,end:Long,limit:Int,skip:Long):Flow<List<LocalTrackPoint>>
    @Query("DELETE FROM LocalTrackPoint WHERE runId=:runId") suspend fun eraseTrack(runId:Long)
    @Query("DELETE FROM LocalTrackPoint") suspend fun eraseAllTracks()
    @Insert(onConflict=OnConflictStrategy.IGNORE) suspend fun saveSegments(rows:List<RunSegment>)
    @Query("SELECT * FROM RunSegment WHERE runId=:runId ORDER BY endMs")
    fun runSegments(runId:Long):Flow<List<RunSegment>>
    @Query("""SELECT DISTINCT s.runId FROM RunSegment s JOIN Workout w ON w.id=s.runId
        WHERE w.status='Finished' ORDER BY s.runId""")
    fun finishedSegmentRunIds():Flow<List<Long>>
    @Query("SELECT * FROM WorkoutJournalEntry WHERE runId=:runId")
    fun runJournal(runId:Long):Flow<WorkoutJournalEntry?>
    @Query("SELECT * FROM WorkoutJournalEntry") fun searchJournal():Flow<List<WorkoutJournalEntry>>
    @Query("SELECT photoId FROM JournalPhoto WHERE runId=:runId ORDER BY rowid") fun photoIds(runId:Long):Flow<List<String>>
    @Query("SELECT jpeg FROM JournalPhoto WHERE runId=:runId AND photoId=:id") suspend fun photoBytes(runId:Long,id:String):ByteArray?
    @Query("SELECT COUNT(*) FROM JournalPhoto WHERE runId=:runId") suspend fun photoCount(runId:Long):Int
    @Query("SELECT EXISTS(SELECT 1 FROM JournalPhoto WHERE runId=:runId AND photoId=:id)") suspend fun hasPhoto(runId:Long,id:String):Boolean
    @Insert(onConflict=OnConflictStrategy.IGNORE) suspend fun insertJournalPhoto(row:JournalPhoto)
    @Query("DELETE FROM JournalPhoto WHERE runId=:runId AND photoId=:id") suspend fun removePhoto(runId:Long,id:String)
    @Transaction suspend fun attachPhoto(runId:Long,jpeg:ByteArray):PhotoResult {
        require(jpeg.size in 4..JOURNAL_PHOTO_BYTES && jpeg[0]==0xff.toByte() && jpeg[1]==0xd8.toByte() &&
            jpeg[jpeg.lastIndex-1]==0xff.toByte() && jpeg.last()==0xd9.toByte())
        val id=journalPhotoId(jpeg)
        if(hasPhoto(runId,id))return PhotoResult.Duplicate
        if(photoCount(runId)>=JOURNAL_PHOTO_LIMIT)return PhotoResult.Full
        insertJournalPhoto(JournalPhoto(runId,id,jpeg))
        return PhotoResult.Added
    }
    @Query("SELECT runId,shoe,loopName,exertion FROM WorkoutJournalEntry")
    fun journalLabels():Flow<List<RunLabels>>
    @Query("SELECT * FROM WorkoutJournalEntry WHERE runId=:runId")
    suspend fun savedJournal(runId:Long):WorkoutJournalEntry?
    @Upsert suspend fun writeJournal(row:WorkoutJournalEntry)
    @Transaction suspend fun saveJournal(original:WorkoutJournalEntry,edited:WorkoutJournalEntry):Boolean {
        require(original.runId==edited.runId)
        val value=edited.validatedJournal()
        val current=savedJournal(value.runId) ?: WorkoutJournalEntry(value.runId)
        if(current==value)return true
        if(current!=original)return false
        writeJournal(value)
        return true
    }
    @Upsert suspend fun save(row:Setting)
    @Query("SELECT value FROM Setting WHERE owner=:owner AND name=:name")
    suspend fun savedSettingValue(owner:String,name:String):String?
    @Transaction suspend fun startAuroraExpedition(departure:AuroraDeparture) {
        val saved = savedSettingValue(AURORA_OWNER, AURORA_DEPARTURE)
        if (saved != null && parseAuroraDeparture(saved) != null) return
        save(Setting(AURORA_OWNER, AURORA_DEPARTURE, "${departure.startedAt}:${departure.minutesPerStop}"))
    }
    // Turn IDs identify immutable, finalized events on both the phone and the desktop.
    @Insert(onConflict=OnConflictStrategy.IGNORE) suspend fun saveTranscript(row:TranscriptEntry)
    @Query("SELECT COUNT(*)"+UNSENT)
    fun pendingTranscriptCount(destination:String):Flow<Int>
    @Query("""SELECT COUNT(t.itemId) AS total, COUNT(r.itemId) AS received FROM TranscriptEntry t
        LEFT JOIN TranscriptReceipt r ON r.destination=:destination AND r.runId=t.runId
        AND r.role=t.role AND r.itemId=t.itemId WHERE t.runId=:runId""")
    fun runDeliveryCounts(destination:String,runId:Long):Flow<RunDeliveryCounts>
    @Query("SELECT t.rowid AS cursor, t.*"+UNSENT+" AND t.rowid>:after ORDER BY t.rowid LIMIT 32")
    suspend fun pendingTranscripts(destination:String,after:Long):List<PendingTurn>
    @Insert(onConflict=OnConflictStrategy.IGNORE)
    suspend fun acknowledgeTranscripts(rows:List<TranscriptReceipt>)
    @Query("SELECT * FROM TranscriptEntry WHERE runId=:runId ORDER BY atMs, rowid")
    fun transcript(runId:Long):Flow<List<TranscriptEntry>>
    @Query("SELECT DISTINCT runId FROM TranscriptEntry")
    fun transcriptRunIds():Flow<List<Long>>
    @Query("DELETE FROM Setting WHERE owner=:owner AND name=:name") suspend fun clear(owner:String,name:String)
    @Query("SELECT * FROM Workout ORDER BY id DESC") fun history():Flow<List<Workout>>
    @Query("SELECT * FROM Setting") fun settings():Flow<List<Setting>>
    @Query("SELECT id FROM Workout WHERE status IN ('Running','Paused')") suspend fun unfinishedIds():List<Long>
    @Query("UPDATE Workout SET status='Interrupted' WHERE id IN (:ids) AND status IN ('Running','Paused')")
    suspend fun recover(ids:List<Long>)
}
@Database(entities=[Workout::class,Setting::class,TranscriptEntry::class,TranscriptReceipt::class,
    WorkoutJournalEntry::class,RunSegment::class,LocalTrackPoint::class,JournalPhoto::class,
    Meal::class,CoachGoal::class,GoalCheckIn::class,CoachMemory::class],version=5,exportSchema=false)
abstract class Data:RoomDatabase(){
    abstract fun store():Store
    companion object {
        @Volatile private var db:Data?=null
        val TRANSCRIPTS = object:Migration(1,2) {
            override fun migrate(db:SupportSQLiteDatabase) {
                db.execSQL("""CREATE TABLE IF NOT EXISTS TranscriptEntry (
                    runId INTEGER NOT NULL, itemId TEXT NOT NULL, role TEXT NOT NULL,
                    text TEXT NOT NULL, atMs INTEGER NOT NULL, marked INTEGER NOT NULL,
                    PRIMARY KEY(runId, itemId, role))""")
            }
        }
        val TRANSCRIPT_RECEIPTS = object:Migration(2,3) {
            override fun migrate(db:SupportSQLiteDatabase) {
                db.execSQL("""CREATE TABLE IF NOT EXISTS TranscriptReceipt (
                    destination TEXT NOT NULL, runId INTEGER NOT NULL, itemId TEXT NOT NULL, role TEXT NOT NULL,
                    PRIMARY KEY(destination,runId,itemId,role))""")
            }
        }
        val JOURNAL_AND_SEGMENTS = object:Migration(3,4) {
            override fun migrate(db:SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE Workout ADD COLUMN manual INTEGER NOT NULL DEFAULT 0")
                db.execSQL("""CREATE TABLE WorkoutJournalEntry (runId INTEGER NOT NULL PRIMARY KEY,
                    note TEXT NOT NULL, shoe TEXT NOT NULL, loopName TEXT NOT NULL, exertion INTEGER, title TEXT NOT NULL, tag TEXT NOT NULL,
                    FOREIGN KEY(runId) REFERENCES Workout(id) ON UPDATE NO ACTION ON DELETE CASCADE)""")
                db.execSQL("""CREATE TABLE JournalPhoto (runId INTEGER NOT NULL,photoId TEXT NOT NULL,jpeg BLOB NOT NULL,
                    PRIMARY KEY(runId,photoId),FOREIGN KEY(runId) REFERENCES Workout(id) ON UPDATE NO ACTION ON DELETE CASCADE)""")
                db.execSQL("""CREATE TABLE RunSegment (runId INTEGER NOT NULL, endMs INTEGER NOT NULL,
                    startMs INTEGER NOT NULL, startMeters REAL NOT NULL, endMeters REAL NOT NULL, section INTEGER NOT NULL, coverage INTEGER NOT NULL,
                    PRIMARY KEY(runId,endMs), FOREIGN KEY(runId) REFERENCES Workout(id) ON UPDATE NO ACTION ON DELETE CASCADE)""")
                db.execSQL("""CREATE TABLE LocalTrackPoint (runId INTEGER NOT NULL, activeMs INTEGER NOT NULL,
                    segment INTEGER NOT NULL, latitude REAL NOT NULL, longitude REAL NOT NULL, altitude REAL,
                    PRIMARY KEY(runId,activeMs,segment), FOREIGN KEY(runId) REFERENCES Workout(id) ON UPDATE NO ACTION ON DELETE CASCADE)""")
            }
        }
        val MIGRATIONS = arrayOf(TRANSCRIPTS,TRANSCRIPT_RECEIPTS,JOURNAL_AND_SEGMENTS,COACH_RECORDS)
        fun of(c:Context)= db ?: synchronized(this){ db ?: Room.databaseBuilder(c.applicationContext,Data::class.java,"stride.db")
            .addMigrations(*MIGRATIONS).build().also{db=it} }
    }
}
fun List<Setting>.setting(owner:String,name:String,default:String="")=firstOrNull{it.owner==owner && it.name==name}?.value ?: default
enum class Dial { Chattiness,Tone }
fun List<Setting>.dial(owner:String,d:Dial)=setting(owner,d.name,setting("All",d.name,"50")).toIntOrNull()?.coerceIn(0,100) ?: 50
