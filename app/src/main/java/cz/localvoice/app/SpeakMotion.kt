package cz.localvoice.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

private const val ENTER_MS = 250
private const val COLLAPSE_MS = 160
private const val PRESS_MS = 120
private const val RELEASE_MS = 150
private const val SUBTLE_SCALE = 0.97f
private val easeOut = CubicBezierEasing(0.32f, 0.72f, 0f, 1f)

@Composable
internal fun Modifier.dialogEntrance(): Modifier = entranceMotion(0.dp, SUBTLE_SCALE, 0f)

@Composable
internal fun Modifier.setupStepEntrance(forward: Boolean): Modifier {
    val rightToLeft = LocalLayoutDirection.current == LayoutDirection.Rtl
    val offset = if (forward != rightToLeft) 20.dp else (-20).dp
    return entranceMotion(offset, 1f, 0.85f)
}

@Composable
private fun Modifier.entranceMotion(offset: Dp, initialScale: Float, initialAlpha: Float): Modifier {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(progress) { progress.animateTo(1f, tween(ENTER_MS, easing = easeOut)) }
    return graphicsLayer {
        val remaining = 1f - progress.value
        translationX = offset.toPx() * remaining
        scaleX = 1f - (1f - initialScale) * remaining
        scaleY = scaleX
        alpha = 1f - (1f - initialAlpha) * remaining
    }
}

@Composable
internal fun Modifier.pressFeedback(source: InteractionSource): Modifier {
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) SUBTLE_SCALE else 1f,
        animationSpec = tween(if (pressed) PRESS_MS else RELEASE_MS, easing = easeOut),
        label = "Button press",
    )
    return graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

@Composable
internal fun ExpandDetails(
    visible: Boolean,
    spacing: Dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        enter = expandVertically(tween(ENTER_MS, easing = easeOut), expandFrom = Alignment.Top) +
            fadeIn(tween(ENTER_MS, easing = easeOut)),
        exit = shrinkVertically(tween(COLLAPSE_MS, easing = easeOut), shrinkTowards = Alignment.Top) +
            fadeOut(tween(COLLAPSE_MS, easing = easeOut)),
    ) {
        // AnimatedVisibility keeps drawing the old content until it collapses.
        val exitInput = if (visible) Modifier else Modifier
            .clearAndSetSemantics { hideFromAccessibility() }
            .focusProperties { canFocus = false }
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                }
            }
        Column(exitInput.padding(top = spacing), verticalArrangement = Arrangement.spacedBy(spacing), content = content)
    }
}
