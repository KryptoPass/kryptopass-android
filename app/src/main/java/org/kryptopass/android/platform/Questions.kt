package org.kryptopass.android.platform

import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.kryptopass.android.R
import org.kryptopass.android.services.Scanner
import org.kryptopass.screens.PasswordSheet

/** What the app asks over whatever is on the screen, from anywhere. One at a time, in the window that is in front. */
internal object Questions {
    sealed class Question<T : Any>(val window: ComponentActivity) {
        val answer = CompletableDeferred<T?>()
    }
    class Password(window: ComponentActivity, val title: String, val label: String, val detail: String?, val problem: String?, val again: Int) : Question<CharArray>(window)
    class Scan(window: ComponentActivity, val title: String, val accepts: (String) -> String?) : Question<String>(window)

    private val turn = Mutex()
    private val now = MutableStateFlow<Question<*>?>(null)
    private var count = 0

    /** @return null if the person closed it. Whoever asks clears it. */
    suspend fun password(title: String, label: String, wrong: Boolean, detail: String? = null): CharArray? =
        ask { Password(it, title, label, detail, if (wrong) textOf(R.string.app_wrong_password_field) else null, ++count) }

    /** Opens the camera. @param accepts null if the code is good, or why it is not. */
    suspend fun scan(title: String, accepts: (String) -> String?): String? = ask { Scan(it, title, accepts) }

    private suspend fun <T : Any> ask(make: (ComponentActivity) -> Question<T>): T? = turn.withLock {
        withContext(Dispatchers.Main) {
            val question = make(Windows.front.value ?: return@withContext null)
            now.value = question
            // Cancelled, as when everything locks, it takes away what it was showing.
            try { question.answer.await() } finally { now.compareAndSet(question, null) }
        }
    }

    /** Everything locked: nothing of what was being asked makes sense any more. */
    fun dismiss() { now.value?.answer?.complete(null) }

    /** Something covers the whole window: what is under it cannot be read nor reached meanwhile. */
    @Composable
    fun covers(window: ComponentActivity) = now.collectAsState().value.let { it is Scan && it.window === window }

    /** What every Activity of the app puts over its content, inside the theme. */
    @Composable
    fun Host(window: ComponentActivity) {
        val question = now.collectAsState().value?.takeIf { it.window === window } ?: return
        DisposableEffect(question) { onDispose { question.answer.complete(null) } }
        key(question) {
            when (question) {
                is Password -> PasswordSheet(question.title, question.label, question.detail, question.problem, { question.answer.complete(null) }) { question.answer.complete(it) }
                is Scan -> Scanner(question.title, question.accepts, { question.answer.complete(null) }) { question.answer.complete(it) }
            }
        }
    }
}
