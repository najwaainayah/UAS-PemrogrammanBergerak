package com.example.todoceria.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

enum class Priority { LOW, MEDIUM, HIGH }

@Entity(tableName = "tasks")
data class TaskEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val remoteId: String = "",
    val title: String,
    val description: String,
    val dueMillis: Long,
    val dayOfWeek: Int,      // Calendar.DAY_OF_WEEK: 1 = Sunday ... 7 = Saturday
    val priority: String,    // Priority.name
    val isDone: Boolean = false
)

@Entity(tableName = "profile")
data class ProfileEntity(
    @PrimaryKey val id: Int = 1,
    val uid: String = "",
    val name: String,
    val email: String,
    val password: String = "",
    val avatarIndex: Int = 0,
    val isLoggedIn: Boolean = false
)

@Dao
interface TodoDao {
    @Query("SELECT * FROM tasks ORDER BY dueMillis ASC")
    fun observeTasks(): Flow<List<TaskEntity>>

    @Query("SELECT * FROM tasks")
    suspend fun getAllTasksOnce(): List<TaskEntity>

    @Query("SELECT * FROM tasks WHERE remoteId = :remoteId LIMIT 1")
    suspend fun getTaskByRemoteId(remoteId: String): TaskEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTask(task: TaskEntity): Long

    @Update
    suspend fun updateTask(task: TaskEntity)

    @Query("UPDATE tasks SET isDone = :done WHERE id = :id")
    suspend fun setDone(id: Long, done: Boolean)

    @Query("DELETE FROM tasks WHERE id = :id")
    suspend fun deleteTask(id: Long)

    @Query("DELETE FROM tasks")
    suspend fun clearAllTasks()

    @Transaction
    suspend fun syncRemoteTasks(remoteTasks: List<TaskEntity>) {
        val localTasks = getAllTasksOnce()
        val byRemoteId = localTasks.filter { it.remoteId.isNotBlank() }.associateBy { it.remoteId }
        val remoteIds = remoteTasks.map { it.remoteId }.toSet()

        // Remove synced tasks that no longer exist in Firestore
        localTasks.filter { it.remoteId.isNotBlank() && it.remoteId !in remoteIds }
            .forEach { deleteTask(it.id) }

        // Upsert tasks from Firestore while preserving local Room primary keys
        remoteTasks.forEach { remote ->
            val existing = byRemoteId[remote.remoteId]
            if (existing != null) {
                if (existing != remote.copy(id = existing.id)) {
                    updateTask(remote.copy(id = existing.id))
                }
            } else {
                insertTask(remote)
            }
        }
    }

    @Query("SELECT * FROM profile WHERE id = 1")
    fun observeProfile(): Flow<ProfileEntity?>

    @Query("SELECT * FROM profile WHERE id = 1")
    suspend fun getProfile(): ProfileEntity?

    @Upsert
    suspend fun upsertProfile(profile: ProfileEntity)

    @Query("DELETE FROM profile")
    suspend fun clearProfile()
}

@Database(entities = [TaskEntity::class, ProfileEntity::class], version = 2, exportSchema = false)
abstract class TodoDatabase : RoomDatabase() {
    abstract fun todoDao(): TodoDao

    companion object {
        @Volatile
        private var INSTANCE: TodoDatabase? = null

        fun get(context: Context): TodoDatabase =
            INSTANCE ?: synchronized(this) {
                Room.databaseBuilder(
                    context.applicationContext,
                    TodoDatabase::class.java,
                    "todo_ceria.db"
                )
                    .fallbackToDestructiveMigration()
                    .build()
                    .also { INSTANCE = it }
            }
    }
}
