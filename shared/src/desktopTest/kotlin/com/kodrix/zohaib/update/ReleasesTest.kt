package com.kodrix.zohaib.update

import kotlin.test.*

class ReleasesTest {
    @Test fun comparesVersions() {
        assertTrue(Releases.isNewer("v2.0.0", "1.1.2"))
        assertTrue(Releases.isNewer("v1.10.0", "1.9.9"))
        assertTrue(Releases.isNewer("2.1", "2.0.9"))
        assertTrue(Releases.isNewer("2.1.0", "2.1.0-beta1"))
        assertFalse(Releases.isNewer("v2.0.0", "2.0.0"))
        assertFalse(Releases.isNewer("v2.0", "2.0.0"))
        assertFalse(Releases.isNewer("v2.0.0-beta1", "2.0.0"))
        assertFalse(Releases.isNewer("nightly", "2.0.0"))
    }

    private val release = listOf("SHA256SUMS", "kodrix-2.0.0-arm64-v8a.apk", "kodrix-2.0.0-armeabi-v7a.apk", "kodrix-2.0.0-universal.apk", "kodrix-2.0.0-x86.apk", "kodrix-2.0.0-x86_64.apk")
        .map { Releases.Asset(it, "https://example.com/$it") }

    @Test fun picksTheApkForThePhone() {
        fun pick(vararg abis: String) = Releases.pickApk(release, abis.toList())?.name
        assertEquals("kodrix-2.0.0-arm64-v8a.apk", pick("arm64-v8a", "armeabi-v7a"))
        assertEquals("kodrix-2.0.0-armeabi-v7a.apk", pick("armeabi-v7a"))
        assertEquals("kodrix-2.0.0-x86_64.apk", pick("x86_64", "x86"))
        assertEquals("kodrix-2.0.0-x86.apk", pick("x86"))
        assertEquals("kodrix-2.0.0-universal.apk", pick("riscv64"))
    }
}
