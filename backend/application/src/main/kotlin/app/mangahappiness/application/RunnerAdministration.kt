package app.mangahappiness.application

import app.mangahappiness.application.models.RunnerProcessStatus

/** Public state of the runner process and its administrator actions. */
interface RunnerAdministration {
    fun status(): RunnerProcessStatus

    /** Operations of the running generation a restart would interrupt now. */
    fun activeOperations(): Int

    /** Ends the running generation in order; the next need starts a new one. Returns the operations it interrupted. */
    fun restart(): Int
}
