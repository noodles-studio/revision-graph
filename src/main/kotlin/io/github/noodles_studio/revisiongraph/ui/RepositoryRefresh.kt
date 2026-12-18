package io.github.noodles_studio.revisiongraph.ui

import java.nio.file.Path

/** Keep Git changes until a visible view consumes them, even when a mapping event arrives last. */
internal class RepositoryRefresh {
    enum class Action { WAIT, EMPTY, LOAD, KEEP }

    var initialized = false
    private val changes = mutableSetOf<Path>()

    fun changed(root: Path) {
        changes.add(root)
    }

    fun onVisible(previous: Path?, selected: Path?, force: Boolean = false): Action {
        val reload = selected != null && (force || previous != selected || selected in changes)
        changes.clear()
        return when {
            selected == null -> if (initialized) Action.EMPTY else Action.WAIT
            reload -> Action.LOAD
            else -> Action.KEEP
        }
    }
}
