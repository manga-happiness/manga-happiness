package app.mangahappiness.application.stores

/** The installed sources whose pages a challenge solver may deliver when their site refuses the server. */
interface SourcePageDeliveryStore {
    fun pageDeliverySources(): Set<String>

    /** Allows or stops it for [sourceId]; false when the source is not installed. */
    fun savePageDelivery(
        sourceId: String,
        allowed: Boolean,
    ): Boolean
}
