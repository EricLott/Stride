package run.companion

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

// Estimates are optional. Missing nutrients must not be counted as measured zeros.
@Entity(indices = [Index("atMs")])
data class Meal(
    @PrimaryKey val id: String,
    val atMs: Long,
    val food: String,
    val portion: String = "",
    val kcal: Int? = null,
    val proteinGrams: Int? = null
)

@Entity
data class CoachGoal(
    @PrimaryKey val id: String,
    val title: String,
    val nextStep: String,
    val updatedAt: Long = System.currentTimeMillis(),
    val done: Int = 0,
    val skipped: Int = 0
)

@Entity(
    foreignKeys = [ForeignKey(
        entity = CoachGoal::class, parentColumns = ["id"], childColumns = ["goalId"],
        onDelete = ForeignKey.CASCADE
    )],
    indices = [Index("goalId", "atMs")]
)
data class GoalCheckIn(
    @PrimaryKey val id: String,
    val goalId: String,
    val completed: Boolean,
    val nextStep: String,
    val note: String = "",
    val atMs: Long = System.currentTimeMillis(),
    val priorStep: String = ""
)

@Entity(primaryKeys = ["profile", "id"])
data class CoachMemory(
    val id: String,
    val profile: String,
    val text: String,
    val atMs: Long = System.currentTimeMillis()
)

internal val COACH_RECORDS = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""CREATE TABLE Meal (id TEXT NOT NULL PRIMARY KEY, atMs INTEGER NOT NULL,
            food TEXT NOT NULL, portion TEXT NOT NULL, kcal INTEGER, proteinGrams INTEGER)""")
        db.execSQL("CREATE INDEX index_Meal_atMs ON Meal(atMs)")
        db.execSQL("""CREATE TABLE CoachGoal (id TEXT NOT NULL PRIMARY KEY, title TEXT NOT NULL,
            nextStep TEXT NOT NULL, updatedAt INTEGER NOT NULL, done INTEGER NOT NULL, skipped INTEGER NOT NULL)""")
        db.execSQL("""CREATE TABLE GoalCheckIn (id TEXT NOT NULL PRIMARY KEY, goalId TEXT NOT NULL,
            completed INTEGER NOT NULL, nextStep TEXT NOT NULL, note TEXT NOT NULL, atMs INTEGER NOT NULL,
            priorStep TEXT NOT NULL, FOREIGN KEY(goalId) REFERENCES CoachGoal(id) ON DELETE CASCADE)""")
        db.execSQL("CREATE INDEX index_GoalCheckIn_goalId_atMs ON GoalCheckIn(goalId,atMs)")
        db.execSQL("""CREATE TABLE CoachMemory (id TEXT NOT NULL, profile TEXT NOT NULL, text TEXT NOT NULL,
            atMs INTEGER NOT NULL, PRIMARY KEY(profile,id))""")
    }
}

private fun String.checkedText(limit: Int, optional: Boolean = false): String {
    val value = trim()
    require(value.length <= limit && (optional || value.isNotEmpty()) && value.none { it.isISOControl() })
    return value
}

private fun validateRecord(id: String, atMs: Long) {
    require(id == id.checkedText(256) && atMs in 1..253402300799999L)
}

private fun Meal.validated(): Meal {
    validateRecord(id, atMs)
    require(kcal == null || kcal in 0..20000)
    require(proteinGrams == null || proteinGrams in 0..1000)
    return copy(food = food.checkedText(160), portion = portion.checkedText(80, optional = true))
}

private fun CoachGoal.validated(): CoachGoal {
    validateRecord(id, updatedAt)
    return copy(title = title.checkedText(160), nextStep = nextStep.checkedText(300))
}

private fun CoachMemory.validated(): CoachMemory {
    validateRecord(id, atMs)
    require(isPersonaId(profile))
    return copy(text = text.checkedText(300))
}

/** Shared facts live separately from each companion's private notes. */
interface CoachStore {
    @Query("SELECT * FROM Meal ORDER BY atMs DESC, rowid DESC")
    fun meals(): Flow<List<Meal>>

    @Query("SELECT * FROM Meal WHERE atMs >= :startMs AND atMs < :endMs ORDER BY atMs DESC, rowid DESC")
    fun mealsBetween(startMs: Long, endMs: Long): Flow<List<Meal>>

    @Query("SELECT * FROM Meal WHERE id=:id")
    suspend fun savedMeal(id: String): Meal?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertMeal(row: Meal): Long

    @Update suspend fun updateMeal(row: Meal)

    @Transaction suspend fun addMeal(row: Meal): Boolean {
        val value = row.validated()
        return insertMeal(value) != -1L || savedMeal(value.id) == value
    }

    @Transaction suspend fun editMeal(original: Meal, edited: Meal): Boolean {
        require(original.id == edited.id)
        val value = edited.validated()
        val current = savedMeal(value.id)
        if (current == value) return true
        if (current != original) return false
        updateMeal(value)
        return true
    }

    @Query("DELETE FROM Meal WHERE id=:id")
    suspend fun removeMeal(id: String): Int

    @Transaction suspend fun deleteMeal(id: String) = removeMeal(id) == 1

    @Query("SELECT * FROM CoachGoal ORDER BY updatedAt DESC, rowid DESC")
    fun coachGoals(): Flow<List<CoachGoal>>

    @Query("SELECT * FROM CoachGoal WHERE id=:id")
    suspend fun savedGoal(id: String): CoachGoal?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertGoal(row: CoachGoal): Long

    @Update suspend fun updateGoal(row: CoachGoal)

    @Transaction suspend fun addGoal(row: CoachGoal): Boolean {
        require(row.done == 0 && row.skipped == 0)
        val value = row.validated()
        return insertGoal(value) != -1L || savedGoal(value.id) == value
    }

    @Transaction suspend fun editGoal(original: CoachGoal, edited: CoachGoal): Boolean {
        require(original.id == edited.id && original.done == edited.done && original.skipped == edited.skipped)
        val value = edited.validated()
        val current = savedGoal(original.id) ?: return false
        if (current.title == value.title && current.nextStep == value.nextStep) return true
        if (current != original) return false
        updateGoal(value.copy(updatedAt = maxOf(original.updatedAt + 1, System.currentTimeMillis())))
        return true
    }

    @Query("DELETE FROM CoachGoal WHERE id=:id")
    suspend fun removeGoal(id: String): Int

    @Transaction suspend fun deleteGoal(id: String) = removeGoal(id) == 1

    @Query("SELECT * FROM GoalCheckIn WHERE goalId=:goalId ORDER BY atMs DESC, rowid DESC")
    fun checkIns(goalId: String): Flow<List<GoalCheckIn>>

    @Query("SELECT * FROM GoalCheckIn ORDER BY atMs DESC, rowid DESC LIMIT MAX(0, MIN(:limit,100))")
    fun recentCheckIns(limit: Int): Flow<List<GoalCheckIn>>

    @Query("SELECT * FROM GoalCheckIn WHERE id=:id")
    suspend fun savedCheckIn(id: String): GoalCheckIn?

    @Insert suspend fun insertCheckIn(row: GoalCheckIn)

    @Transaction suspend fun checkIn(row: GoalCheckIn, expected: CoachGoal): Boolean {
        validateRecord(row.id, row.atMs)
        require(row.goalId == expected.id)
        val value = row.copy(
            priorStep = expected.nextStep,
            nextStep = row.nextStep.checkedText(300),
            note = row.note.checkedText(300, optional = true)
        )
        // An acknowledged retry sees the previous action, never the next step.
        savedCheckIn(value.id)?.let { return it == value }
        if (savedGoal(value.goalId) != expected) return false
        insertCheckIn(value)
        updateGoal(expected.copy(
            nextStep = value.nextStep,
            updatedAt = maxOf(expected.updatedAt + 1, value.atMs),
            done = if (value.completed) expected.done + 1 else expected.done,
            skipped = if (value.completed) expected.skipped else expected.skipped + 1
        ))
        return true
    }

    @Query("SELECT * FROM CoachMemory WHERE profile=:profile ORDER BY atMs DESC, rowid DESC")
    fun memories(profile: String): Flow<List<CoachMemory>>

    @Query("SELECT * FROM CoachMemory WHERE profile=:profile AND id=:id")
    suspend fun savedMemory(profile: String, id: String): CoachMemory?

    @Query("SELECT COALESCE((SELECT value FROM Setting WHERE owner='App' AND name='profile'),'River') = :profile")
    suspend fun isActiveProfile(profile: String): Boolean

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertMemory(row: CoachMemory): Long

    @Update suspend fun updateMemory(row: CoachMemory)

    @Transaction suspend fun addMemory(row: CoachMemory): Boolean {
        val value = row.validated()
        if (!isActiveProfile(value.profile)) return false
        return insertMemory(value) != -1L || savedMemory(value.profile, value.id) == value
    }

    @Transaction suspend fun editMemory(original: CoachMemory, edited: CoachMemory): Boolean {
        require(original.profile == edited.profile && original.id == edited.id && original.atMs == edited.atMs)
        val value = edited.validated()
        if (!isActiveProfile(value.profile)) return false
        val current = savedMemory(value.profile, value.id)
        if (current == value) return true
        if (current != original) return false
        updateMemory(value)
        return true
    }

    @Query("DELETE FROM CoachMemory WHERE profile=:profile AND id=:id")
    suspend fun removeMemory(profile: String, id: String): Int

    @Transaction suspend fun deleteMemory(profile: String, id: String) =
        isActiveProfile(profile) && removeMemory(profile, id) == 1
}
