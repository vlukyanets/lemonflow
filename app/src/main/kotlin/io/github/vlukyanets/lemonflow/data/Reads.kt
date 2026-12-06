package io.github.vlukyanets.lemonflow.data

import android.util.Log
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull

/** Bumped by [readAgain]; failed reads waiting to try again watch it. */
private val readAgainRequests = MutableStateFlow(0L)

/** The database opened after all (Try again): failed reads try again now, not after their pause. */
fun readAgain() = readAgainRequests.update { it + 1 }

/**
 * Keeps a flow read from the database going through errors (the database can't be opened, the
 * disk is full) instead of ending the app: the error is logged and the flow read again after a
 * pause growing from 1 to 30 seconds, or at once on [readAgain].
 */
fun <T> Flow<T>.retryReads(): Flow<T> = retryWhen { cause, attempt ->
    Log.w(TAG, "A database read failed; reading again", cause)
    val seen = readAgainRequests.value
    withTimeoutOrNull((1_000L shl attempt.coerceAtMost(5).toInt()).coerceAtMost(30_000L)) {
        readAgainRequests.first { it != seen }
    }
    true
}

private const val TAG = "LemonFlow"
