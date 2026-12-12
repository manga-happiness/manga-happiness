package app.mangahappiness.domain

import app.mangahappiness.domain.models.library.WorkNsfw
import app.mangahappiness.domain.services.WorkNsfwBusinessService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class WorkNsfwRulesTest {
    @Test
    fun `the work's own value wins and inherit follows the installed source`() {
        val expected =
            mapOf(
                (WorkNsfw.YES to true) to true,
                (WorkNsfw.YES to false) to true,
                (WorkNsfw.YES to null) to true,
                (WorkNsfw.NO to true) to false,
                (WorkNsfw.NO to false) to false,
                (WorkNsfw.NO to null) to false,
                (WorkNsfw.INHERIT to true) to true,
                (WorkNsfw.INHERIT to false) to false,
                (WorkNsfw.INHERIT to null) to false,
            )
        expected.forEach { (case, effective) ->
            assertEquals(effective, WorkNsfwBusinessService.effective(case.first, case.second), "$case")
        }
    }

    @Test
    fun `admission copies the source only when propagating`() {
        assertEquals(WorkNsfw.YES, WorkNsfwBusinessService.admitted(true, true))
        assertEquals(WorkNsfw.NO, WorkNsfwBusinessService.admitted(true, false))
        assertEquals(WorkNsfw.NO, WorkNsfwBusinessService.admitted(true, null))
        assertEquals(WorkNsfw.INHERIT, WorkNsfwBusinessService.admitted(false, true))
        assertEquals(WorkNsfw.INHERIT, WorkNsfwBusinessService.admitted(false, null))
    }

    @Test
    fun `stored values round trip`() {
        WorkNsfw.entries.forEach { assertEquals(it, WorkNsfw.of(it.stored)) }
    }
}
