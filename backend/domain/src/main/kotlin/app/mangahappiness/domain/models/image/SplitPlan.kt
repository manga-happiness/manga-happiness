package app.mangahappiness.domain.models.image

/** Constant-size plan: integer ratio and equal bands, with the remainder in the last band. */
data class SplitPlan(
    val width: Int,
    val height: Int,
    val parts: Int,
) {
    val split: Boolean get() = parts > 1

    fun slice(index: Int): ImageSlice {
        require(index in 0 until parts)
        val base = height / parts
        val top = index * base
        return ImageSlice(top, if (index == parts - 1) height - top else base)
    }
}
