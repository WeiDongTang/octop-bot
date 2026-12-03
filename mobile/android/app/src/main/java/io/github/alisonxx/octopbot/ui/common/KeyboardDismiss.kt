package io.github.alisonxx.octopbot.ui.common

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager

/**
 * A tap on blank space (one nothing under it handled) clears focus, which closes the keyboard.
 * Fields, buttons and scrolling keep their own taps, so the composer's send button leaves the
 * keyboard up. Nothing is consumed.
 */
@Composable
fun Modifier.dismissKeyboardOnBlankTap(): Modifier {
    val focusManager = LocalFocusManager.current
    return pointerInput(focusManager) {
        awaitEachGesture {
            // Children see the event first; a down or up they consumed was theirs.
            awaitFirstDown(requireUnconsumed = true)
            if (waitForUpOrCancellation() != null) focusManager.clearFocus()
        }
    }
}

/**
 * Any tap inside an area with no text inputs (a message list) clears focus, even on a bubble
 * that handles taps itself, like iOS. Only watched, never consumed, so the bubble's own tap and
 * long press still work; a drag (scrolling) does nothing.
 */
@Composable
fun Modifier.dismissKeyboardOnTapInside(onTap: () -> Unit = {}): Modifier {
    val focusManager = LocalFocusManager.current
    val tapped by rememberUpdatedState(onTap)
    return pointerInput(focusManager) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            while (true) {
                val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
                if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) break
                if (!change.pressed) {
                    focusManager.clearFocus()
                    tapped()
                    break
                }
            }
        }
    }
}
