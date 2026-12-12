package app.mangahappiness.application.services

import app.mangahappiness.application.SourceRuntime
import app.mangahappiness.application.models.RuntimeCompatibility

/** Reports whether the runner matches this application; an incompatible runner blocks the interface. */
class RuntimeCompatibilityService(
    private val runtime: SourceRuntime,
) {
    fun compatibility(): RuntimeCompatibility = runtime.compatibility()
}
