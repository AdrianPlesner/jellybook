package dk.azp.jellybook.ui.reader

import android.view.KeyEvent

/**
 * Routes the volume keys to the open reader, so pages can be turned without touching a lit screen. The activity offers
 * every key event here first; with no reader open, or with the setting off, the keys keep changing the volume.
 */
class ReaderKeys {

    /** Called with true for the next page, false for the previous one. */
    var handler: ((forward: Boolean) -> Unit)? = null

    /** Returns true when the event was a page turn and must not also change the volume. */
    fun dispatch(event: KeyEvent): Boolean {
        val turn = handler ?: return false
        val forward = when (event.keyCode) {
            KeyEvent.KEYCODE_VOLUME_DOWN -> true
            KeyEvent.KEYCODE_VOLUME_UP -> false
            else -> return false
        }
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) turn(forward)
        return true
    }
}
