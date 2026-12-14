package dk.azp.jellybook.ui.reader

/**
 * The moves the reader's controls and the volume keys need, whichever kind of book is open. The active reader fills these
 * in while it is on screen.
 */
class ReaderNavigator {
    var next: () -> Unit = {}
    var previous: () -> Unit = {}

    /** Jumps to a point given as a share of the whole book, from 0 to 1. */
    var seek: (Float) -> Unit = {}
}
