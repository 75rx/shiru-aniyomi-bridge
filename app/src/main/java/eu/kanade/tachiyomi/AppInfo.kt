package eu.kanade.tachiyomi

@Suppress("UNUSED")
object AppInfo {
    fun getVersionCode(): Int = 1

    fun getVersionName(): String = "1.0.0"

    fun getSupportedImageMimeTypes(): List<String> = listOf(
        "image/jpeg",
        "image/png",
        "image/webp",
        "image/gif",
        "image/avif",
        "image/jxl",
    )
}
