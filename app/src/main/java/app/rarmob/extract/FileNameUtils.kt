package app.rarmob.extract

object FileNameUtils {
    /**
     * Returns [desired] or a suffixed variant that does not collide with
     * any name in [existingLowercase]. Name comparison is case-insensitive
     * because many document providers use case-insensitive storage.
     */
    fun uniqueName(existingLowercase: Set<String>, desired: String): String {
        if (desired.lowercase() !in existingLowercase) return desired

        val dot = desired.lastIndexOf('.')
        val hasExtension = dot > 0 && dot < desired.length - 1
        val base = if (hasExtension) desired.substring(0, dot) else desired
        val extension = if (hasExtension) desired.substring(dot) else ""

        var index = 1
        while (index < 100_000) {
            val candidate = "$base ($index)$extension"
            if (candidate.lowercase() !in existingLowercase) return candidate
            index++
        }
        return "$base (${System.nanoTime()})$extension"
    }
}
