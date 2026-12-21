package com.gabrielechi.nox.core.chat

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The graph paper behind the pages: same cases as GraphPaperTests.cs. */
class GraphPaperTest {
    @Test
    fun aLineEvery10AndAMajorOneEvery50() {
        val lines = GraphPaper.lines(origin = 0f, length = 100f)
        assertEquals((0..10).map { it * 10f }, lines.map { it.position })
        assertEquals(listOf(0f, 50f, 100f), lines.filter { it.major }.map { it.position })
    }

    @Test
    fun aStripFurtherDownContinuesTheSamePaper() {
        val lines = GraphPaper.lines(origin = 34f, length = 30f)
        assertEquals(listOf(6f, 16f, 26f), lines.map { it.position })
        assertEquals(listOf(16f), lines.filter { it.major }.map { it.position })
    }

    @Test
    fun majorLinesAreStrongerOnBothPapers() {
        for (light in listOf(true, false)) assertTrue(GraphPaper.ink(light).run { minor < major })
    }
}
