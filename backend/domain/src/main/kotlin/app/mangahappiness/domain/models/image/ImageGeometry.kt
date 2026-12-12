package app.mangahappiness.domain.models.image

object ImageGeometry {
    fun plan(
        width: Int,
        height: Int,
        target: Int,
        enabled: Boolean = true,
        animated: Boolean = false,
    ): SplitPlan {
        require(width > 0 && height > 0 && target > 0)
        val parts = if (enabled && !animated && height / width > 3) ((height.toLong() + target - 1) / target).toInt() else 1
        return SplitPlan(width, height, parts)
    }
}
