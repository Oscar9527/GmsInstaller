package com.gms.installer

import com.gms.installer.data.source.VersionSelector
import com.gms.installer.model.ApkSourceType
import com.gms.installer.model.PackageFileType
import com.gms.installer.model.RemotePackageVersion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VersionSelectorTest {
    @Test fun frameworkUsesHighestVersionNotAboveSdk() {
        val versions = listOf(23, 25, 26, 35).map { version("com.google.android.gsf.login", it.toLong(), "$it") }
        assertEquals(25, VersionSelector.select("com.google.android.gsf.login", versions, device(sdk = 25))!!.versionCode)
        assertEquals(23, VersionSelector.select("com.google.android.gsf.login", versions, device(sdk = 20))!!.versionCode)
    }

    @Test fun gmsPrefersCompatibleArm64NodpiAtSameVersion() {
        val pkg = "com.google.android.gms"
        val versions = listOf(
            version(pkg, 100, "26.1 (100900-1)"),
            version(pkg, 101, "26.1 (100403-1)"),
            version(pkg, 101, "26.1 (100400-2)"),
        )
        assertEquals("26.1 (100400-2)", VersionSelector.select(pkg, versions, device("arm64-v8a"))!!.versionName)
    }

    @Test fun gmsSelects32BitArmVariantAndRejectsX86() {
        val pkg = "com.google.android.gms"
        val versions = listOf(version(pkg, 200, "x86 (100900-1)"), version(pkg, 199, "arm (100300-1)"))
        assertEquals(199, VersionSelector.select(pkg, versions, device("armeabi-v7a"))!!.versionCode)
    }

    @Test fun playStoreUsesNewestAndApkWinsTie() {
        val pkg = "com.android.vending"
        val values = listOf(version(pkg, 3, "3", PackageFileType.XAPK), version(pkg, 3, "3", PackageFileType.APK), version(pkg, 2, "2"))
        assertEquals(PackageFileType.APK, VersionSelector.select(pkg, values, device())!!.fileType)
    }

    @Test fun realArm64PhoneVariantBeatsHigherTvGoVariantCode() {
        val pkg = "com.google.android.gms"
        val values = listOf(
            version(pkg, 264531112, "26.45.31 (080306-999999999)"),
            version(pkg, 264531013, "26.45.31 (100400-999999998)"),
        )

        val selected = VersionSelector.select(pkg, values, device("arm64-v8a", sdk = 35))!!

        assertEquals(264531013, selected.versionCode)
        assertEquals("26.45.31 (100400-999999998)", selected.versionName)
    }

    @Test fun xapkDoesNotOverrideVariantArchitectureScore() {
        val pkg = "com.google.android.gms"
        val values = listOf(
            version(pkg, 264531011, "26.45.31 (100900-1)", PackageFileType.XAPK),
            version(pkg, 264531010, "26.45.31 (100400-1)", PackageFileType.APK),
        )
        assertEquals("26.45.31 (100400-1)", VersionSelector.select(pkg, values, device("arm64-v8a"))!!.versionName)
    }

    @Test fun gsfUsesAndroidMajorWhenVersionCodeIsBuildNumber() {
        val pkg = "com.google.android.gsf"
        val values = listOf(
            version(pkg, 15375138, "15"),
            version(pkg, 16304122, "16-15304122"),
            version(pkg, 1410182995, "14-10182995"),
        )
        assertEquals("15", VersionSelector.select(pkg, values, device(sdk = 35))!!.versionName)
        assertEquals("14-10182995", VersionSelector.select(pkg, values, device(sdk = 34))!!.versionName)
    }

    @Test fun apkMirrorLabelsPreferArm64NodpiApk() {
        val pkg = "com.google.android.gms"
        val wrong = version(pkg, 300, "26.0 (100900-1)").copy(archLabel = "x86", dpiLabel = "320dpi")
        val right = version(pkg, 299, "26.0 (100400-1)").copy(archLabel = "arm64-v8a", minSdkLabel = "Android 12+", dpiLabel = "nodpi")
        assertEquals(right, VersionSelector.select(pkg, listOf(wrong, right), device("arm64-v8a", 35)))
    }

    @Test fun gsfRejectsAndroid16VariantOnAndroid15() {
        val pkg = "com.google.android.gsf"
        val android16 = version(pkg, 36, "15").copy(minSdkLabel = "Android 16+")
        val android15 = version(pkg, 35, "15").copy(minSdkLabel = "Android 15+")

        assertEquals(35, VersionSelector.select(pkg, listOf(android16, android15), device(sdk = 35))!!.versionCode)
    }

    @Test fun gsfMapsAndroid12ToApi31() {
        val pkg = "com.google.android.gsf"
        val android12 = version(pkg, 12000000, "12")
        val android13 = version(pkg, 13000000, "13")

        assertEquals("12", VersionSelector.select(pkg, listOf(android12, android13), device(sdk = 31))!!.versionName)
    }

    @Test fun playStoreFiltersX86AndHigherMinSdkVariants() {
        val pkg = "com.android.vending"
        val compatible = version(pkg, 100, "compatible").copy(archLabel = "arm64-v8a", minSdkLabel = "Android 15+")
        val x86 = version(pkg, 300, "x86").copy(archLabel = "x86", minSdkLabel = "Android 15+")
        val android16 = version(pkg, 200, "android16").copy(archLabel = "arm64-v8a", minSdkLabel = "Android 16+")

        assertEquals(compatible, VersionSelector.select(pkg, listOf(x86, android16, compatible), device("arm64-v8a", 35)))
    }

    @Test fun anyBrandWithoutRootPrefersNearbyCompatibleGmsApk() {
        val pkg = "com.google.android.gms"
        val bundle = version(pkg, 264530013, "26.45.30 (100400-1)", PackageFileType.XAPK)
        val nearby = version(pkg, 264430013, "26.44.30 (100400-1)")
        val wrongAbi = version(pkg, 264530014, "26.45.30 (100900-2)").copy(archLabel = "x86_64")
        val candidates = listOf(bundle, nearby, wrongAbi)
        val poco = device().copy(brand = "POCO")

        assertEquals(nearby, VersionSelector.select(pkg, candidates, poco))
        assertEquals(bundle, VersionSelector.select(pkg, candidates, poco, rootInstallEnabled = true))
        assertEquals(nearby, VersionSelector.select(pkg, candidates, device()))
        assertEquals(bundle, VersionSelector.select(pkg, candidates, device(), rootInstallEnabled = true))
    }

    @Test fun nonRootPrefersCompatiblePlayStoreApksWithinOneMinorVersion() {
        val pkg = "com.android.vending"
        val bundle = version(pkg, 500, "48.5.0", PackageFileType.APKM)
        val tooOld = version(pkg, 480, "48.3.9")
        val nearby = version(pkg, 490, "48.4.0")
        val wrongMajor = version(pkg, 485, "47.5.0")
        val wrongSdk = version(pkg, 495, "48.4.5").copy(minSdkLabel = "Android 16+")
        val pixel = device().copy(brand = "Google")

        assertEquals(bundle, VersionSelector.select(pkg, listOf(bundle, tooOld, wrongMajor, wrongSdk), pixel))
        assertEquals(nearby, VersionSelector.select(pkg, listOf(bundle, nearby, wrongSdk), pixel))
    }

    @Test fun gsfNeverSelectsAnApkBelowTheBuiltInVersion() {
        val pkg = "com.google.android.gsf"
        val older = version(pkg, 34, "14")
        val matching = version(pkg, 35, "15").copy(source = ApkSourceType.MINDTHEGAPPS, minSdkLabel = "Android 15+")
        val incompatible = version(pkg, 36, "16")

        assertEquals(matching, VersionSelector.select(pkg, listOf(older, matching, incompatible), device(), minVersionCode = 35))
        assertNull(VersionSelector.select(pkg, listOf(older, incompatible), device(), minVersionCode = 35))
    }
}

private fun version(pkg: String, code: Long, name: String, type: PackageFileType = PackageFileType.APK) = RemotePackageVersion(pkg, pkg, name, code, 10, type, "https://x/$code/$type", source = ApkSourceType.APKPURE, statusText = "USABLE")
