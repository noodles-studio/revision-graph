package io.github.noodles_studio.revisiongraph.ui

import io.github.noodles_studio.revisiongraph.ui.RepositoryRefresh.Action
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals

class RepositoryRefreshTest {
    private val root = Path.of("project")
    private val other = Path.of("other")
    private val refresh = RepositoryRefresh()

    @Test fun `restored window loads a late root even after initialization reported no repositories`() {
        assertEquals(Action.WAIT, refresh.onVisible(null, null))
        refresh.initialized = true
        assertEquals(Action.EMPTY, refresh.onVisible(null, null))
        assertEquals(Action.LOAD, refresh.onVisible(null, root))
        assertEquals(Action.KEEP, refresh.onVisible(root, root))
    }

    @Test fun `already mapped root loads without waiting for the initialization callback`() {
        assertEquals(Action.LOAD, refresh.onVisible(null, root))
        refresh.initialized = true
        assertEquals(Action.KEEP, refresh.onVisible(root, root))
    }

    @Test fun `changes while hidden trigger one reload even if another repository changed last`() {
        refresh.changed(root)
        refresh.changed(root)
        refresh.changed(other)
        assertEquals(Action.LOAD, refresh.onVisible(root, root))
        assertEquals(Action.KEEP, refresh.onVisible(root, root))
        refresh.changed(other)
        assertEquals(Action.KEEP, refresh.onVisible(root, root))
    }

    @Test fun `root replacement removal and retry do not depend on a Git commit event`() {
        refresh.initialized = true
        assertEquals(Action.LOAD, refresh.onVisible(root, other))
        assertEquals(Action.EMPTY, refresh.onVisible(other, null))
        assertEquals(Action.LOAD, refresh.onVisible(null, other))
        assertEquals(Action.LOAD, refresh.onVisible(other, other, force = true))
    }
}
