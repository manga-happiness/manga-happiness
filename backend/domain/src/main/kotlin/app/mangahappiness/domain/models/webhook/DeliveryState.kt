package app.mangahappiness.domain.models.webhook

enum class DeliveryState {
    PENDING,
    IN_FLIGHT,
    SENT,
    FAILED,
}
