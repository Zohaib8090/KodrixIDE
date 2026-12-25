package com.kodrix.zohaib.update

/** Choosing the right download from a GitHub release. */
object Releases {
    data class Asset(val name: String, val url: String)

    /**
     * True when [candidate] is a later version than [current]. Tags may start with "v".
     * A version with a suffix, such as 2.1.0-beta1, comes before the plain one.
     */
    fun isNewer(candidate: String, current: String): Boolean {
        val a = parse(candidate) ?: return false
        val b = parse(current) ?: return false
        for (i in 0 until maxOf(a.numbers.size, b.numbers.size)) {
            val difference = a.numbers.getOrElse(i) { 0 }.compareTo(b.numbers.getOrElse(i) { 0 })
            if (difference != 0) return difference > 0
        }
        return when {
            a.suffix == b.suffix -> false
            a.suffix.isEmpty() -> true
            b.suffix.isEmpty() -> false
            else -> a.suffix > b.suffix
        }
    }

    private class Version(val numbers: List<Int>, val suffix: String)

    private fun parse(text: String): Version? {
        val match = Regex("^v?(\\d+(?:\\.\\d+)*)(?:[-+](.*))?$").find(text.trim()) ?: return null
        val numbers = match.groupValues[1].split('.').map { it.toIntOrNull() ?: return null }
        return Version(numbers, match.groupValues[2])
    }

    /**
     * The APK for this phone: the first architecture it supports that the release has, else the
     * universal one. [supported] is in the phone's order of preference.
     */
    fun pickApk(assets: List<Asset>, supported: List<String>): Asset? {
        val apks = assets.filter { it.name.endsWith(".apk", ignoreCase = true) }
        for (abi in supported) apks.firstOrNull { architectureOf(it.name) == abi }?.let { return it }
        return apks.firstOrNull { architectureOf(it.name) == "universal" }
    }

    // x86_64 before x86, which it contains.
    private fun architectureOf(name: String): String? =
        listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86", "universal").firstOrNull { name.contains(it) }
}
