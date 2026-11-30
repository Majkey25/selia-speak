package cz.localvoice.app

import android.content.Context
import android.content.pm.ActivityInfo
import android.text.InputType
import android.view.Surface as DisplaySurface
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

private const val WINDOW_TRANSITION_TIMEOUT_MS = 750L

@Composable
internal fun MicrophonePlacement(
    activity: ComponentActivity,
    floatingReady: Boolean,
    onReviewAccess: () -> Unit,
    onClose: () -> Unit,
) {
    val orientation = BubbleOrientation.from(LocalConfiguration.current)
    @Suppress("DEPRECATION") // WindowManager provides the activity display on Android 9.
    val display = activity.windowManager.defaultDisplay
    val entryRotation = rememberSaveable { display.rotation }
    val entryOrientation = rememberSaveable { orientation }
    val previousOrientation = rememberSaveable { activity.requestedOrientation }
    val previousSoftInput = rememberSaveable { activity.window.attributes.softInputMode }
    var placementOrientation by rememberSaveable { mutableStateOf<Int?>(null) }
    val selectOrientation: (BubbleOrientation) -> Unit = { mode ->
        val requested = mode.activityOrientation()
        placementOrientation = requested
        activity.requestedOrientation = requested
    }
    val currentClose by rememberUpdatedState(onClose)
    val keyboardInsets = WindowInsets.ime
    val density = LocalDensity.current
    var closing by rememberSaveable { mutableStateOf(false) }
    val close = { closing = true }
    BackHandler(onBack = close)
    LaunchedEffect(closing) {
        if (closing) {
            WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                .hide(WindowInsetsCompat.Type.ime())
            // Finish the IME transition before restoring orientation and the window's soft input mode.
            withTimeoutOrNull(WINDOW_TRANSITION_TIMEOUT_MS) {
                snapshotFlow { keyboardInsets.getBottom(density) }.first { it == 0 }
            }
            // EMUI can keep the last forced rotation when its user's rotation lock is on.
            // Android lets manufacturers swap the normal and reverse quarter turns.
            val preferReverse = entryRotation == DisplaySurface.ROTATION_180 ||
                entryRotation == (if (entryOrientation == BubbleOrientation.PORTRAIT) DisplaySurface.ROTATION_90
                    else DisplaySurface.ROTATION_270)
            for (reverse in listOf(preferReverse, !preferReverse)) {
                if (display.rotation == entryRotation) break
                activity.requestedOrientation = entryOrientation.activityOrientation(reverse)
                withTimeoutOrNull(WINDOW_TRANSITION_TIMEOUT_MS) {
                    while (display.rotation != entryRotation) withFrameNanos { }
                }
            }
            currentClose()
        }
    }
    val sizes = BubblePreferences.sizes
    var bubble by remember { mutableStateOf(UserSettings.bubble(activity)) }
    var editor by remember { mutableStateOf<EditText?>(null) }
    val sizeIndex = sizes.indexOf(bubble.sizePercent)
    DisposableEffect(activity) {
        val window = activity.window
        val observer = UserSettings.observeMicrophoneAppearance(activity) { bubble = UserSettings.bubble(activity) }
        val lifecycleObserver = LifecycleEventObserver { owner, _ ->
            ServiceConnection.updatePlacement(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        }
        activity.lifecycle.addObserver(lifecycleObserver)
        // Window.setSoftInputMode(0) leaves the previous mode in place on Android 10.
        window.attributes = window.attributes.apply { softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE }
        if (!closing) placementOrientation?.let { activity.requestedOrientation = it }
        onDispose {
            activity.lifecycle.removeObserver(lifecycleObserver)
            ServiceConnection.updatePlacement(false)
            activity.requestedOrientation = previousOrientation
            window.attributes = window.attributes.apply { softInputMode = previousSoftInput }
            WindowCompat.getInsetsController(window, window.decorView)
                .hide(WindowInsetsCompat.Type.ime())
            observer.close()
        }
    }
    DisposableEffect(activity, editor, orientation, closing) {
        val field = editor
        val showKeyboard = Runnable {
            if (field?.hasWindowFocus() == true &&
                activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            ) {
                field.requestFocus()
                WindowCompat.getInsetsController(activity.window, field).show(WindowInsetsCompat.Type.ime())
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) field?.post(showKeyboard)
        }
        val windowFocus = ViewTreeObserver.OnWindowFocusChangeListener { focused ->
            if (focused) field?.post(showKeyboard)
        }
        if (field != null && !closing) {
            field.viewTreeObserver.addOnWindowFocusChangeListener(windowFocus)
            activity.lifecycle.addObserver(observer)
        }
        onDispose {
            activity.lifecycle.removeObserver(observer)
            field?.viewTreeObserver?.takeIf { it.isAlive }?.removeOnWindowFocusChangeListener(windowFocus)
            field?.removeCallbacks(showKeyboard)
        }
    }
    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(horizontal = 24.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.appearance_placement_title), Modifier.weight(1f),
                    style = MaterialTheme.typography.headlineSmall)
                if (orientation == BubbleOrientation.LANDSCAPE) {
                    OrientationChoices(orientation, selectOrientation)
                }
                TextButton(onClick = close) { Text(stringResource(R.string.appearance_placement_done)) }
            }
            if (orientation == BubbleOrientation.PORTRAIT) {
                OrientationChoices(orientation, selectOrientation)
            }
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val editorColor = MaterialTheme.colorScheme.onSurface.toArgb()
                val hintColor = MaterialTheme.colorScheme.onSurfaceVariant.toArgb()
                AndroidView(
                    modifier = Modifier.fillMaxWidth(),
                    factory = { context ->
                        EditText(context).apply {
                            id = R.id.microphone_placement_input
                            isSaveEnabled = false
                            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
                            setSingleLine(true)
                            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                            setHint(R.string.appearance_keyboard_sample)
                        }.also { editor = it }
                    },
                    update = { view ->
                        view.setTextColor(editorColor)
                        view.setHintTextColor(hintColor)
                    },
                )
                if (!floatingReady) {
                    Text(stringResource(R.string.appearance_placement_access))
                    Button(onClick = onReviewAccess) { Text(stringResource(R.string.review_permissions)) }
                } else {
                    Text(stringResource(R.string.appearance_drag_help), style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val smaller = stringResource(R.string.appearance_make_smaller)
                        IconButton(onClick = { UserSettings.saveBubble(activity, bubble.copy(sizePercent = sizes[sizeIndex - 1])) },
                            enabled = sizeIndex > 0, modifier = Modifier.semantics { contentDescription = smaller }) {
                            Text("−", style = MaterialTheme.typography.headlineSmall)
                        }
                        Text(stringResource(R.string.appearance_size_value, bubble.sizePercent))
                        IconButton(onClick = { UserSettings.saveBubble(activity, bubble.copy(sizePercent = sizes[sizeIndex + 1])) },
                            enabled = sizeIndex < sizes.lastIndex) {
                            Icon(painterResource(R.drawable.ic_add), stringResource(R.string.appearance_make_larger))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OrientationChoices(orientation: BubbleOrientation, onSelect: (BubbleOrientation) -> Unit) {
    FlowRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (mode in BubbleOrientation.entries) {
            val portrait = mode == BubbleOrientation.PORTRAIT
            val label = if (portrait) R.string.appearance_portrait else R.string.appearance_landscape
            FilterChip(selected = orientation == mode, onClick = { onSelect(mode) },
                label = { Text(stringResource(label)) })
        }
    }
}

private fun BubbleOrientation.activityOrientation(reverse: Boolean = false): Int = when (this) {
    BubbleOrientation.PORTRAIT -> if (reverse) ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT
        else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    BubbleOrientation.LANDSCAPE -> if (reverse) ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE
        else ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
}

internal fun Context.isMicrophonePlacementField(node: AccessibilityNodeInfo?): Boolean =
    node != null && node.packageName?.toString() == packageName &&
        node.viewIdResourceName == resources.getResourceName(R.id.microphone_placement_input)
