package app.mangahappiness.domain.models.source.lifecycle

enum class SourceOperationKind {
    INSTALL,
    UPDATE,

    /** Explicit, confirmed replacement by the registered origin's current offer, whatever its version. */
    REINSTALL,
    UNINSTALL,
    ;

    /** Update and forced reinstall replace an existing installation through the same gated flow. */
    val replacesInstallation: Boolean get() = this == UPDATE || this == REINSTALL
}
