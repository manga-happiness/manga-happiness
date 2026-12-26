package app.mangahappiness.domain.models.source.session

/** The solver (by name) that delivers a source's pages while its site refuses the server, until [until] (epoch milliseconds). */
data class SolverPageDelivery(
    val solver: String,
    val until: Long,
)
