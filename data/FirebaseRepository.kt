package com.example.todoceria.data

import android.util.Log
import com.google.android.gms.tasks.Task
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.auth.EmailAuthProvider
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.UserProfileChangeRequest
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.Calendar
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class FirebaseRepository(
    private val auth: FirebaseAuth = FirebaseAuth.getInstance(),
    private val firestore: FirebaseFirestore = FirebaseFirestore.getInstance()
) {
    val currentUser: FirebaseUser?
        get() = auth.currentUser

    private fun userDoc(uid: String) = firestore.collection(COLLECTION_USERS).document(uid)

    private fun tasksCollection(uid: String) = userDoc(uid).collection(COLLECTION_TASKS)

    fun newTaskId(uid: String): String = tasksCollection(uid).document().id

    suspend fun register(name: String, email: String, password: String): Result<ProfileEntity> =
        runCatching {
            val authResult = auth.createUserWithEmailAndPassword(email, password).awaitResult()
            val user = authResult.user ?: error("Gagal membuat akun Firebase")

            val profileUpdates = UserProfileChangeRequest.Builder()
                .setDisplayName(name)
                .build()
            user.updateProfile(profileUpdates).awaitResult()

            val profileData = mapOf(
                "uid" to user.uid,
                "name" to name,
                "email" to email,
                "avatarIndex" to 0,
                "updatedAt" to System.currentTimeMillis()
            )
            // Queue or sync user profile to Firestore; do not fail sign-up if offline
            saveUserDocSafe(user.uid, profileData)

            ProfileEntity(
                uid = user.uid,
                name = name,
                email = email,
                avatarIndex = 0,
                isLoggedIn = true
            )
        }.recoverCatching { throwable ->
            throw IllegalStateException(mapFirebaseError(throwable), throwable)
        }

    suspend fun login(email: String, password: String): Result<ProfileEntity> =
        runCatching {
            val authResult = auth.signInWithEmailAndPassword(email, password).awaitResult()
            val user = authResult.user ?: error("Gagal masuk ke akun Firebase")

            val fallbackName = user.displayName?.takeIf { it.isNotBlank() }
                ?: email.substringBefore("@")
            val resolvedEmail = user.email ?: email

            val profile = fetchOrCreateProfile(user.uid, fallbackName, resolvedEmail)
            profile.copy(isLoggedIn = true)
        }.recoverCatching { throwable ->
            throw IllegalStateException(mapFirebaseError(throwable), throwable)
        }

    suspend fun fetchOrCreateProfile(
        uid: String,
        fallbackName: String,
        fallbackEmail: String
    ): ProfileEntity {
        return try {
            val snapshot = userDoc(uid).get().awaitResult()
            if (snapshot.exists()) {
                ProfileEntity(
                    uid = uid,
                    name = snapshot.getString("name")?.takeIf { it.isNotBlank() } ?: fallbackName,
                    email = snapshot.getString("email")?.takeIf { it.isNotBlank() } ?: fallbackEmail,
                    avatarIndex = (snapshot.getLong("avatarIndex") ?: 0L).toInt(),
                    isLoggedIn = true
                )
            } else {
                val data = mapOf(
                    "uid" to uid,
                    "name" to fallbackName,
                    "email" to fallbackEmail,
                    "avatarIndex" to 0,
                    "updatedAt" to System.currentTimeMillis()
                )
                saveUserDocSafe(uid, data)
                ProfileEntity(
                    uid = uid,
                    name = fallbackName,
                    email = fallbackEmail,
                    avatarIndex = 0,
                    isLoggedIn = true
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Gagal mengambil profil Firestore, menggunakan profil Auth lokal", e)
            ProfileEntity(
                uid = uid,
                name = fallbackName,
                email = fallbackEmail,
                avatarIndex = 0,
                isLoggedIn = true
            )
        }
    }

    suspend fun updateProfile(uid: String, name: String, email: String): Result<String?> =
        runCatching {
            val user = auth.currentUser ?: error("Sesi login tidak ditemukan")
            if (user.displayName != name) {
                val req = UserProfileChangeRequest.Builder().setDisplayName(name).build()
                user.updateProfile(req).awaitResult()
            }

            var infoMessage: String? = null
            val effectiveEmail = if (!user.email.equals(email, ignoreCase = true)) {
                user.verifyBeforeUpdateEmail(email).awaitResult()
                infoMessage = "Link verifikasi email baru dikirim ke $email"
                user.email ?: email
            } else {
                email
            }

            userDoc(uid).set(
                mapOf(
                    "uid" to uid,
                    "name" to name,
                    "email" to effectiveEmail,
                    "updatedAt" to System.currentTimeMillis()
                ),
                SetOptions.merge()
            )
            infoMessage
        }.recoverCatching { throwable ->
            throw IllegalStateException(mapFirebaseError(throwable), throwable)
        }

    suspend fun changePassword(oldPassword: String, newPassword: String): Result<Unit> =
        runCatching {
            val user = auth.currentUser ?: error("Sesi login tidak ditemukan")
            val email = user.email ?: error("Email akun tidak tersedia")
            val credential = EmailAuthProvider.getCredential(email, oldPassword)
            user.reauthenticate(credential).awaitResult()
            user.updatePassword(newPassword).awaitResult()
            Unit
        }.recoverCatching { throwable ->
            throw IllegalStateException(mapFirebaseError(throwable), throwable)
        }

    fun updateAvatar(uid: String, avatarIndex: Int, onError: (String) -> Unit) {
        userDoc(uid)
            .set(
                mapOf(
                    "uid" to uid,
                    "avatarIndex" to avatarIndex,
                    "updatedAt" to System.currentTimeMillis()
                ),
                SetOptions.merge()
            )
            .addOnFailureListener { e ->
                Log.e(TAG, "Gagal update avatar ke Firestore", e)
                onError(mapFirebaseError(e))
            }
    }

    fun upsertTask(uid: String, task: TaskEntity, onError: (String) -> Unit) {
        if (task.remoteId.isBlank()) return
        val data = mapOf(
            "id" to task.remoteId,
            "title" to task.title,
            "description" to task.description,
            "dueMillis" to task.dueMillis,
            "dayOfWeek" to task.dayOfWeek,
            "priority" to task.priority,
            "isDone" to task.isDone,
            "updatedAt" to System.currentTimeMillis()
        )
        tasksCollection(uid)
            .document(task.remoteId)
            .set(data, SetOptions.merge())
            .addOnFailureListener { e ->
                Log.e(TAG, "Gagal menyimpan tugas ke Firestore", e)
                onError(mapFirebaseError(e))
            }
    }

    fun setTaskDone(uid: String, remoteId: String, done: Boolean, onError: (String) -> Unit) {
        if (remoteId.isBlank()) return
        tasksCollection(uid)
            .document(remoteId)
            .update(
                mapOf(
                    "isDone" to done,
                    "updatedAt" to System.currentTimeMillis()
                )
            )
            .addOnFailureListener { e ->
                Log.e(TAG, "Gagal memperbarui status tugas di Firestore", e)
                onError(mapFirebaseError(e))
            }
    }

    fun deleteTask(uid: String, remoteId: String, onError: (String) -> Unit) {
        if (remoteId.isBlank()) return
        tasksCollection(uid)
            .document(remoteId)
            .delete()
            .addOnFailureListener { e ->
                Log.e(TAG, "Gagal menghapus tugas di Firestore", e)
                onError(mapFirebaseError(e))
            }
    }

    fun listenTasks(
        uid: String,
        onTasks: (tasks: List<TaskEntity>, hasPendingWrites: Boolean) -> Unit,
        onError: (String) -> Unit
    ): ListenerRegistration {
        return tasksCollection(uid)
            .orderBy("dueMillis", Query.Direction.ASCENDING)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    Log.e(TAG, "Firestore tasks listener error", error)
                    onError(mapFirebaseError(error))
                    return@addSnapshotListener
                }
                if (snapshot == null) return@addSnapshotListener

                val list = snapshot.documents.mapNotNull { doc ->
                    val title = doc.getString("title") ?: return@mapNotNull null
                    val dueMillis = doc.getLong("dueMillis") ?: System.currentTimeMillis()
                    val fallbackDay = Calendar.getInstance().apply {
                        timeInMillis = dueMillis
                    }.get(Calendar.DAY_OF_WEEK)
                    val priorityRaw = doc.getString("priority") ?: Priority.MEDIUM.name
                    val validPriority = Priority.entries.firstOrNull { it.name == priorityRaw }?.name
                        ?: Priority.MEDIUM.name

                    TaskEntity(
                        remoteId = doc.id,
                        title = title,
                        description = doc.getString("description").orEmpty(),
                        dueMillis = dueMillis,
                        dayOfWeek = (doc.getLong("dayOfWeek") ?: fallbackDay.toLong()).toInt(),
                        priority = validPriority,
                        isDone = doc.getBoolean("isDone") ?: false
                    )
                }
                onTasks(list, snapshot.metadata.hasPendingWrites())
            }
    }

    fun listenProfile(
        uid: String,
        onProfile: (name: String?, email: String?, avatarIndex: Int?) -> Unit,
        onError: (String) -> Unit
    ): ListenerRegistration {
        return userDoc(uid).addSnapshotListener { snapshot, error ->
            if (error != null) {
                Log.e(TAG, "Firestore profile listener error", error)
                onError(mapFirebaseError(error))
                return@addSnapshotListener
            }
            if (snapshot != null && snapshot.exists()) {
                onProfile(
                    snapshot.getString("name"),
                    snapshot.getString("email"),
                    snapshot.getLong("avatarIndex")?.toInt()
                )
            }
        }
    }

    fun logout() {
        auth.signOut()
    }

    private fun saveUserDocSafe(uid: String, data: Map<String, Any>) {
        userDoc(uid).set(data, SetOptions.merge()).addOnFailureListener { e ->
            Log.e(TAG, "Gagal menulis profil awal ke Firestore", e)
        }
    }

    private fun mapFirebaseError(error: Throwable): String = when (error) {
        is FirebaseNetworkException -> "Tidak ada koneksi internet. Periksa jaringan kamu."
        is FirebaseAuthException -> when (error.errorCode) {
            "ERROR_INVALID_EMAIL" -> "Format email tidak valid."
            "ERROR_WRONG_PASSWORD", "ERROR_INVALID_CREDENTIAL" -> "Email atau password salah."
            "ERROR_USER_NOT_FOUND" -> "Akun dengan email tersebut belum terdaftar."
            "ERROR_EMAIL_ALREADY_IN_USE" -> "Email sudah terdaftar. Silakan masuk."
            "ERROR_WEAK_PASSWORD" -> "Password terlalu lemah (minimal 6 karakter)."
            "ERROR_OPERATION_NOT_ALLOWED", "CONFIGURATION_NOT_FOUND" ->
                "Login Email/Password belum diaktifkan di Firebase Console."
            "ERROR_TOO_MANY_REQUESTS" -> "Terlalu banyak percobaan. Coba beberapa saat lagi."
            "ERROR_REQUIRES_RECENT_LOGIN" -> "Silakan login ulang terlebih dahulu untuk mengubah data ini."
            else -> error.localizedMessage ?: "Autentikasi Firebase gagal (${error.errorCode})."
        }
        is FirebaseFirestoreException -> when (error.code) {
            FirebaseFirestoreException.Code.PERMISSION_DENIED ->
                "Akses Firestore ditolak. Periksa Security Rules di Firebase Console."
            FirebaseFirestoreException.Code.UNAVAILABLE ->
                "Server Firestore tidak dapat dijangkau. Data disimpan secara lokal."
            else -> error.localizedMessage ?: "Terjadi kesalahan pada Firestore."
        }
        else -> error.localizedMessage ?: "Terjadi kesalahan saat menghubungi Firebase."
    }

    companion object {
        private const val TAG = "FirebaseRepository"
        private const val COLLECTION_USERS = "users"
        private const val COLLECTION_TASKS = "tasks"
    }
}

private suspend fun <T> Task<T>.awaitResult(): T = suspendCancellableCoroutine { cont ->
    addOnSuccessListener { result ->
        if (cont.isActive) cont.resume(result)
    }.addOnFailureListener { exception ->
        if (cont.isActive) cont.resumeWithException (exception)
    }
}
