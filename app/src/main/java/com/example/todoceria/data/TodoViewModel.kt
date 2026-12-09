package com.example.todoceria.data

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.google.firebase.firestore.ListenerRegistration
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.Calendar

class TodoViewModel(application: Application) : AndroidViewModel(application) {

    private val dao = TodoDatabase.get(application).todoDao()
    private val firebaseRepo = FirebaseRepository()

    private var tasksListener: ListenerRegistration? = null
    private var profileListener: ListenerRegistration? = null

    val tasks: StateFlow<List<TaskEntity>> = dao.observeTasks()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val profile: StateFlow<ProfileEntity?> = dao.observeProfile()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _isAuthLoading = MutableStateFlow(false)
    val isAuthLoading: StateFlow<Boolean> = _isAuthLoading.asStateFlow()

    private val _syncError = MutableStateFlow<String?>(null)
    val syncError: StateFlow<String?> = _syncError.asStateFlow()

    init {
        restoreFirebaseSession()
    }

    fun clearSyncError() {
        _syncError.value = null
    }

    private fun restoreFirebaseSession() {
        viewModelScope.launch {
            val user = firebaseRepo.currentUser
            if (user != null) {
                val existing = dao.getProfile()
                if (existing == null || existing.uid != user.uid || !existing.isLoggedIn) {
                    val fallbackName = user.displayName?.takeIf { it.isNotBlank() }
                        ?: existing?.name?.takeIf { it.isNotBlank() }
                        ?: user.email?.substringBefore("@")
                        ?: "Teman"
                    val resolvedEmail = user.email ?: existing?.email.orEmpty()
                    dao.upsertProfile(
                        ProfileEntity(
                            uid = user.uid,
                            name = fallbackName,
                            email = resolvedEmail,
                            avatarIndex = existing?.avatarIndex ?: 0,
                            isLoggedIn = true
                        )
                    )
                }
                startListeners(user.uid)
                syncPendingLocalTasks(user.uid)
            } else {
                dao.getProfile()?.let { p ->
                    if (p.isLoggedIn) {
                        dao.upsertProfile(p.copy(isLoggedIn = false))
                    }
                }
            }
        }
    }

    private fun startListeners(uid: String) {
        stopListeners()

        tasksListener = firebaseRepo.listenTasks(
            uid = uid,
            onTasks = { remoteTasks, _ ->
                viewModelScope.launch {
                    dao.syncRemoteTasks(remoteTasks)
                }
            },
            onError = { message ->
                _syncError.value = message
            }
        )

        profileListener = firebaseRepo.listenProfile(
            uid = uid,
            onProfile = { name, email, avatarIndex ->
                viewModelScope.launch {
                    val current = dao.getProfile() ?: return@launch
                    val updated = current.copy(
                        name = name?.takeIf { it.isNotBlank() } ?: current.name,
                        email = email?.takeIf { it.isNotBlank() } ?: current.email,
                        avatarIndex = avatarIndex ?: current.avatarIndex
                    )
                    if (updated != current) {
                        dao.upsertProfile(updated)
                    }
                }
            },
            onError = { message ->
                _syncError.value = message
            }
        )
    }

    private fun stopListeners() {
        tasksListener?.remove()
        tasksListener = null
        profileListener?.remove()
        profileListener = null
    }

    private suspend fun syncPendingLocalTasks(uid: String) {
        val pending = dao.getAllTasksOnce().filter { it.remoteId.isBlank() }
        pending.forEach { local ->
            val remoteId = firebaseRepo.newTaskId(uid)
            val updated = local.copy(remoteId = remoteId)
            dao.updateTask(updated)
            firebaseRepo.upsertTask(uid, updated) { err -> _syncError.value = err }
        }
    }

    fun addTask(
        title: String,
        description: String,
        dueMillis: Long,
        priority: Priority,
        onSaved: () -> Unit
    ) {
        viewModelScope.launch {
            val cal = Calendar.getInstance().apply { timeInMillis = dueMillis }
            val uid = firebaseRepo.currentUser?.uid
            val remoteId = if (uid != null) firebaseRepo.newTaskId(uid) else ""
            val entity = TaskEntity(
                remoteId = remoteId,
                title = title,
                description = description,
                dueMillis = dueMillis,
                dayOfWeek = cal.get(Calendar.DAY_OF_WEEK),
                priority = priority.name
            )
            dao.insertTask(entity)
            if (uid != null) {
                firebaseRepo.upsertTask(uid, entity) { err -> _syncError.value = err }
            }
            onSaved()
        }
    }

    fun toggleTask(task: TaskEntity) {
        viewModelScope.launch {
            val nextDone = !task.isDone
            dao.setDone(task.id, nextDone)
            val uid = firebaseRepo.currentUser?.uid
            if (uid != null) {
                if (task.remoteId.isNotBlank()) {
                    firebaseRepo.setTaskDone(uid, task.remoteId, nextDone) { err ->
                        _syncError.value = err
                    }
                } else {
                    val remoteId = firebaseRepo.newTaskId(uid)
                    val updated = task.copy(remoteId = remoteId, isDone = nextDone)
                    dao.updateTask(updated)
                    firebaseRepo.upsertTask(uid, updated) { err -> _syncError.value = err }
                }
            }
        }
    }

    fun deleteTask(task: TaskEntity) {
        viewModelScope.launch {
            dao.deleteTask(task.id)
            val uid = firebaseRepo.currentUser?.uid
            if (uid != null && task.remoteId.isNotBlank()) {
                firebaseRepo.deleteTask(uid, task.remoteId) { err -> _syncError.value = err }
            }
        }
    }

    fun register(
        name: String,
        email: String,
        password: String,
        onResult: (Boolean, String?) -> Unit = { _, _ -> }
    ) {
        viewModelScope.launch {
            _isAuthLoading.value = true
            val result = firebaseRepo.register(name, email, password)
            _isAuthLoading.value = false
            result.onSuccess { profileEntity ->
                dao.upsertProfile(profileEntity)
                startListeners(profileEntity.uid)
                syncPendingLocalTasks(profileEntity.uid)
                onResult(true, null)
            }.onFailure { error ->
                onResult(false, error.message ?: "Pendaftaran gagal")
            }
        }
    }

    fun login(
        email: String,
        password: String,
        onResult: (Boolean, String?) -> Unit
    ) {
        viewModelScope.launch {
            _isAuthLoading.value = true
            val result = firebaseRepo.login(email, password)
            _isAuthLoading.value = false
            result.onSuccess { profileEntity ->
                val previous = dao.getProfile()
                if (previous != null && previous.uid.isNotBlank() && previous.uid != profileEntity.uid) {
                    dao.clearAllTasks()
                }
                dao.upsertProfile(profileEntity)
                startListeners(profileEntity.uid)
                syncPendingLocalTasks(profileEntity.uid)
                onResult(true, null)
            }.onFailure { error ->
                onResult(false, error.message ?: "Login gagal")
            }
        }
    }

    fun logout() {
        viewModelScope.launch {
            stopListeners()
            firebaseRepo.logout()
            dao.clearAllTasks()
            dao.clearProfile()
        }
    }

    fun setAvatar(index: Int) {
        viewModelScope.launch {
            val current = dao.getProfile() ?: return@launch
            dao.upsertProfile(current.copy(avatarIndex = index))
            val uid = firebaseRepo.currentUser?.uid ?: current.uid
            if (uid.isNotBlank()) {
                firebaseRepo.updateAvatar(uid, index) { err -> _syncError.value = err }
            }
        }
    }

    fun updateProfile(
        name: String,
        email: String,
        onResult: (Boolean, String?) -> Unit
    ) {
        viewModelScope.launch {
            val current = dao.getProfile()
            val uid = firebaseRepo.currentUser?.uid ?: current?.uid.orEmpty()
            if (uid.isBlank()) {
                onResult(false, "Sesi pengguna tidak ditemukan")
                return@launch
            }
            val result = firebaseRepo.updateProfile(uid, name, email)
            result.onSuccess { infoMessage ->
                val activeEmail = firebaseRepo.currentUser?.email ?: email
                current?.let { dao.upsertProfile(it.copy(name = name, email = activeEmail)) }
                onResult(true, infoMessage ?: "Profil berhasil diperbarui")
            }.onFailure { error ->
                onResult(false, error.message ?: "Gagal memperbarui profil")
            }
        }
    }

    fun changePassword(
        oldPassword: String,
        newPassword: String,
        onResult: (Boolean, String?) -> Unit
    ) {
        viewModelScope.launch {
            val result = firebaseRepo.changePassword(oldPassword, newPassword)
            result.onSuccess {
                onResult(true, "Password berhasil diubah")
            }.onFailure { error ->
                onResult(false, error.message ?: "Gagal mengubah password")
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        stopListeners()
    }
}
