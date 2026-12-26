package app.mangahappiness.server.payloads

import kotlinx.serialization.Serializable

/** The solver (by name) that delivers a source's pages, until [until] (epoch milliseconds). */
@Serializable
data class SolverPageDeliveryBody(
    val solver: String,
    val until: Long,
)
