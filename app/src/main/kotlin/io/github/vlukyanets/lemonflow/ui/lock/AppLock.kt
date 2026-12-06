package io.github.vlukyanets.lemonflow.ui.lock

import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricManager.Authenticators
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import android.os.SystemClock
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.vlukyanets.lemonflow.R
import io.github.vlukyanets.lemonflow.data.Settings
import io.github.vlukyanets.lemonflow.data.SettingsRepository
import io.github.vlukyanets.lemonflow.ui.IconAction
import io.github.vlukyanets.lemonflow.ui.appContainer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/**
 * The "App lock" setting (spec: App lock): the app's screens stay covered until the owner passes
 * the system's fingerprint, face or screen lock check - after the process starts, and after the
 * app spent the chosen timeout (30 seconds by default) or more out of sight. The data is
 * protected by the database encryption either way; this keeps out someone holding the unlocked
 * phone. The timeout lets the system file picker (backup) and a quick look at another app pass
 * without a check. The notification's buttons, the widget and the launcher shortcuts work without it.
 */
class AppLock(private val context: Context, settings: SettingsRepository, scope: CoroutineScope) {
    /** The setting; null until the database is open. */
    val enabled: StateFlow<Boolean?> = settings.observe().map { it.appLock }.stateIn(scope, SharingStarted.Eagerly, null)

    /** How long the app may be out of sight without locking again. */
    private val timeoutMillis: StateFlow<Long> = settings.observe()
        .map { it.appLockTimeoutSeconds * 1000L }
        .stateIn(scope, SharingStarted.Eagerly, Settings.LOCK_TIMEOUTS.first() * 1000L)

    private val _unlocked = MutableStateFlow(false)

    /** Passed the check since the app last locked; the screens show when this or ![enabled]. */
    val unlocked: StateFlow<Boolean> = _unlocked

    private var leftAt: Long? = null

    /** The check is asked for once by itself each time the app locks; then only from the button. */
    private var autoPrompted = false

    /**
     * The screens aren't drawn: set the moment the app goes out of sight with the lock on, so the
     * first frame on coming back is already blank. The cover is a window of its own and shows a
     * frame or two after the activity's; without this the plan flashed up in between. Snapshot
     * state, not a flow: it must reach the screens while the activity is stopped.
     */
    var veiled by mutableStateOf(false)
        private set

    /** The activity stopped (not for a rotation or a theme switch). */
    fun onBackground() {
        leftAt = SystemClock.elapsedRealtime()
        if (enabled.value == true) veiled = true
    }

    /** The activity started: locks again when it was away long enough, else shows the screens again. */
    fun onForeground() {
        val left = leftAt ?: return
        leftAt = null
        if (SystemClock.elapsedRealtime() - left >= timeoutMillis.value) {
            _unlocked.value = false
            autoPrompted = false
        } else if (_unlocked.value) {
            veiled = false
        }
    }

    /** "Lock now": covers the screens at once; the check is asked for by itself as on any lock. */
    fun lockNow() {
        veiled = true
        _unlocked.value = false
        autoPrompted = false
    }

    fun unlock() {
        _unlocked.value = true
        veiled = false
        // A long screen-lock PIN entry stops the activity too; passing it must not lock again.
        leftAt = null
    }

    /** True the first time it's asked after the app locked. */
    fun takeAutoPrompt(): Boolean {
        if (autoPrompted) return false
        autoPrompted = true
        return true
    }

    /**
     * Whether the phone has a screen lock (or biometrics) the check can use. Without one the lock
     * can't work, and the app opens as if it were off rather than locking the owner out.
     */
    fun isAvailable(): Boolean =
        context.getSystemService(BiometricManager::class.java).canAuthenticate(AUTHENTICATORS) == BiometricManager.BIOMETRIC_SUCCESS

    companion object {
        // Strong (class 3) biometrics only: a class 2 face unlock can be fooled by a photo on
        // some phones. Without one, the screen lock PIN, pattern or password.
        private const val AUTHENTICATORS = Authenticators.BIOMETRIC_STRONG or Authenticators.DEVICE_CREDENTIAL

        /** Shows the system's check; [onDone] gets whether it passed (false on cancel or error). */
        fun authenticate(context: Context, title: String, onDone: (Boolean) -> Unit) {
            val prompt = BiometricPrompt.Builder(context)
                .setTitle(title)
                .setAllowedAuthenticators(AUTHENTICATORS)
                .build()
            prompt.authenticate(
                CancellationSignal(),
                context.mainExecutor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onDone(true)

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) = onDone(false)
                },
            )
        }
    }
}

/**
 * Shows [content] once the lock setting is known, and covers it while the app is locked. The
 * cover is a full-screen dialog composed after the content, so it lies above the content's own
 * dialogs and sheets that were open by then; the content stays composed underneath, keeping its
 * state. A dialog or sheet opened later would be a window above the cover, so the screens open
 * none while [isAppCovered] (a share, Quick add wait for the unlock).
 */
@Composable
fun LockGate(content: @Composable () -> Unit) {
    val lock = appContainer().lock
    val enabled by lock.enabled.collectAsStateWithLifecycle()
    val unlocked by lock.unlocked.collectAsStateWithLifecycle()
    // Until the setting is read, nothing shows but the window background: no glimpse of the plan.
    if (enabled == null) return
    // Locked or about to be: the screens stay composed (keeping their state) but aren't drawn,
    // and accessibility services can't read them under the cover either.
    val hidden = enabled == true && (!unlocked || lock.veiled)
    Box(Modifier.fillMaxSize().then(if (hidden) Modifier.drawWithContent {}.clearAndSetSemantics {} else Modifier)) {
        content()
    }
    // Veiled too, as soon as the app goes out of sight: on coming back the cover is already
    // there, above any dialog that was open, rather than a frame or two late.
    if (hidden) LockCover(lock, locked = !unlocked)
}

/** Whether the app is locked or about to be: no dialog or sheet may open now. */
@Composable
fun isAppCovered(): Boolean {
    val lock = appContainer().lock
    val enabled by lock.enabled.collectAsStateWithLifecycle()
    val unlocked by lock.unlocked.collectAsStateWithLifecycle()
    return enabled != false && (!unlocked || lock.veiled)
}

/** A key in a top bar that locks the app at once; shown only while App lock is on and can work. */
@Composable
fun LockNowAction() {
    val lock = appContainer().lock
    val enabled by lock.enabled.collectAsStateWithLifecycle()
    if (enabled != true || !lock.isAvailable()) return
    IconAction(R.drawable.ic_lock, stringResource(R.string.app_lock_now), { lock.lockNow() })
}

/** The cover; [locked] false: only veiled (out of sight within the timeout), so nothing to pass. */
@Composable
private fun LockCover(lock: AppLock, locked: Boolean) {
    val context = LocalContext.current
    val title = stringResource(R.string.app_lock_prompt)
    fun prompt() = AppLock.authenticate(context, title) { passed -> if (passed) lock.unlock() }
    LaunchedEffect(lock, locked) {
        if (locked && !lock.isAvailable()) lock.unlock()
    }
    // Asks by itself once the activity is in front; a cancelled check leaves the button.
    LifecycleResumeEffect(lock, locked) {
        if (locked && lock.takeAutoPrompt()) prompt()
        onPauseOrDispose {}
    }
    Dialog(
        onDismissRequest = {},
        properties = DialogProperties(
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(
                verticalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.fillMaxSize().padding(32.dp),
            ) {
                Image(painterResource(R.drawable.logo_parrot), contentDescription = null, modifier = Modifier.size(120.dp))
                if (locked) {
                    Text(stringResource(R.string.app_lock_locked), style = MaterialTheme.typography.titleMedium)
                    Button(onClick = { prompt() }) { Text(stringResource(R.string.app_lock_unlock)) }
                }
            }
        }
    }
}
