package app.rarmob.extract

enum class OverwritePolicy {
    ASK,
    OVERWRITE,
    SKIP;

    companion object {
        fun fromName(name: String?): OverwritePolicy =
            entries.firstOrNull { it.name == name } ?: ASK
    }
}

data class ExtractionOptions(
    val overwritePolicy: OverwritePolicy = OverwritePolicy.ASK,
    val flattenPaths: Boolean = false,
    val extractToSubfolder: Boolean = false,
    val showSummary: Boolean = true
)
