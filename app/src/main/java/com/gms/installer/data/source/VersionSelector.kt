package com.gms.installer.data.source

import com.gms.installer.model.DeviceProfile
import com.gms.installer.model.GmsComponent
import com.gms.installer.model.PackageFileType
import com.gms.installer.model.RemotePackageVersion

object VersionSelector {
    private val variantPattern = Regex("\\((\\d{2})(\\d{2})(\\d{2})-")
    private val nonPhoneVariants = setOf("05", "06", "08")
    private val minimumSdkByVariant = mapOf("19" to 31, "15" to 29, "10" to 28, "04" to 23)
    private val releasePattern = Regex("""^\s*(\d+)\.(\d+)(?:\D|$)""")

    fun select(
        packageName: String,
        versions: List<RemotePackageVersion>,
        device: DeviceProfile,
        rootInstallEnabled: Boolean = false,
        minVersionCode: Long = 0,
    ): RemotePackageVersion? {
        val candidates = versions.filter {
            it.packageName == packageName && it.versionCode > 0 &&
                it.versionCode >= minVersionCode && it.downloadUrl.isNotBlank()
        }
        if (candidates.isEmpty()) return null
        val preferApk = !rootInstallEnabled
        return when (packageName) {
            GmsComponent.GSF.packageName -> selectGsf(candidates, device.sdkInt)
            GmsComponent.GAM.packageName -> selectFramework(candidates, device.sdkInt)
            GmsComponent.GMS.packageName -> selectGms(candidates, device, preferApk)
            GmsComponent.PLAY_STORE.packageName -> selectPlayStore(candidates, device, preferApk)
            else -> candidates.maxWithOrNull(commonComparator)
        }
    }

    private fun selectFramework(versions: List<RemotePackageVersion>, sdk: Int): RemotePackageVersion {
        val eligible = versions.filter { it.versionCode <= sdk }.ifEmpty { listOf(versions.minBy { it.versionCode }) }
        return eligible.maxWith(commonComparator)
    }

    private fun selectGsf(versions: List<RemotePackageVersion>, sdk: Int): RemotePackageVersion? {
        val requiredSdk = versions.associateWith { version ->
            listOfNotNull(
                parseMinSdk(version.minSdkLabel),
                gsfTargetSdk(version),
                version.versionCode.takeIf { it in 21..45 }?.toInt(),
            ).maxOrNull()
        }
        val eligible = versions.filter { requiredSdk[it]?.let { minimum -> minimum <= sdk } == true }
        return eligible.maxWithOrNull(compareBy<RemotePackageVersion> { requiredSdk[it] ?: Int.MIN_VALUE }
            .thenBy { it.versionCode }
            .thenBy { if (it.fileType == PackageFileType.APK) 1 else 0 })
    }

    private fun gsfTargetSdk(version: RemotePackageVersion): Int? {
        val major = Regex("""^\s*(\d{1,2})(?:\D|$)""").find(version.versionName)?.groupValues?.get(1)?.toIntOrNull()
        return major?.let(::androidMajorToApi)
    }

    private fun selectGms(versions: List<RemotePackageVersion>, device: DeviceProfile, preferApk: Boolean): RemotePackageVersion? {
        val primaryAbi = device.supportedAbis.firstOrNull().orEmpty().lowercase()
        val parsed = versions.associateWith(::parseVariant)
        val phonePreferred = if (parsed.values.any { it != null && it.xy !in nonPhoneVariants }) {
            versions.filter { parsed[it]?.xy !in nonPhoneVariants }
        } else {
            versions
        }
        val sdkCompatible = phonePreferred.filter { version ->
            val minimumSdk = parseMinSdk(version.minSdkLabel) ?: parsed[version]?.let { minimumSdkByVariant[it.xy] }
            minimumSdk == null || minimumSdk <= device.sdkInt
        }
        val abiCompatible = sdkCompatible.filter { version ->
            val zz = parsed[version]?.zz
            val variantCompatible = when {
                zz == null -> true
                primaryAbi == "arm64-v8a" -> zz !in setOf("07", "08", "09")
                primaryAbi.startsWith("armeabi") -> zz !in setOf("04", "07", "08", "09")
                primaryAbi == "x86_64" -> zz !in setOf("03", "04")
                primaryAbi == "x86" -> zz !in setOf("03", "04", "09")
                else -> true
            }
            variantCompatible && archCompatible(version.archLabel, primaryAbi)
        }
        val ranking = compareBy<RemotePackageVersion> { it.versionCode / 1000 }
            .thenBy { compatibilityScore(it, primaryAbi) }
            .thenBy { if (it.fileType == PackageFileType.APK) 1 else 0 }
            .thenBy { if (it.statusText.equals("USABLE", true)) 1 else 0 }
            .thenBy { it.versionCode }
        return selectCompatible(abiCompatible, ranking, preferApk)
    }

    private fun selectPlayStore(versions: List<RemotePackageVersion>, device: DeviceProfile, preferApk: Boolean): RemotePackageVersion? {
        val primaryAbi = device.supportedAbis.firstOrNull().orEmpty().lowercase()
        val compatible = versions
            .filter { parseMinSdk(it.minSdkLabel)?.let { minimum -> minimum <= device.sdkInt } != false }
            .filter { archCompatible(it.archLabel, primaryAbi) }
        val ranking = compareBy<RemotePackageVersion> { it.versionCode }
            .thenBy { compatibilityScore(it, primaryAbi) }
            .thenBy { if (it.fileType == PackageFileType.APK) 1 else 0 }
            .thenBy { if (it.statusText.equals("USABLE", true)) 1 else 0 }
        return selectCompatible(compatible, ranking, preferApk)
    }

    private fun selectCompatible(
        versions: List<RemotePackageVersion>,
        ranking: Comparator<RemotePackageVersion>,
        preferApk: Boolean,
    ): RemotePackageVersion? {
        val best = versions.maxWithOrNull(ranking) ?: return null
        if (!preferApk || best.fileType == PackageFileType.APK) return best
        val bestRelease = releaseNumbers(best.versionName)
        return versions.filter { candidate ->
            candidate.fileType == PackageFileType.APK && (
                candidate.versionCode == best.versionCode ||
                    bestRelease != null && releaseNumbers(candidate.versionName)?.let { (major, minor) ->
                        major == bestRelease.first && kotlin.math.abs(minor - bestRelease.second) <= 1
                    } == true
                )
        }.maxWithOrNull(ranking) ?: best
    }

    private fun releaseNumbers(name: String): Pair<Int, Int>? {
        val match = releasePattern.find(name) ?: return null
        val major = match.groupValues[1].toIntOrNull() ?: return null
        val minor = match.groupValues[2].toIntOrNull() ?: return null
        return major to minor
    }

    private fun compatibilityScore(version: RemotePackageVersion, abi: String): Int {
        var labelScore = when {
            version.archLabel.isNullOrBlank() -> 0
            archMatches(version.archLabel, abi) -> 40
            version.archLabel.contains("universal", true) || version.archLabel.contains("noarch", true) -> 20
            else -> -40
        }
        if (version.dpiLabel?.contains("nodpi", true) == true) labelScore += 16
        val variant = parseVariant(version) ?: return 5 + labelScore
        val zz = variant.zz
        val dd = variant.dd
        var score = if (dd == "00") 20 else 0
        score += when {
            abi == "arm64-v8a" && zz == "04" -> 12
            abi.startsWith("armeabi") && zz == "03" -> 12
            abi == "x86_64" && zz == "09" -> 12
            abi == "x86" && zz in setOf("07", "08") -> 12
            else -> 0
        }
        return score + labelScore
    }

    private fun archMatches(label: String, abi: String): Boolean {
        val normalized = label.lowercase().replace('_', '-')
        return when (abi) {
            "arm64-v8a" -> normalized.contains("arm64-v8a")
            "armeabi-v7a" -> normalized.contains("armeabi-v7a")
            "x86_64" -> normalized.contains("x86-64") || normalized.contains("x86_64")
            "x86" -> Regex("(^|[^a-z0-9_])x86([^_0-9]|$)").containsMatchIn(normalized)
            else -> normalized.contains(abi.lowercase())
        }
    }

    private fun archCompatible(label: String?, abi: String): Boolean =
        label.isNullOrBlank() ||
            label.contains("universal", true) ||
            label.contains("noarch", true) ||
            archMatches(label, abi)

    private fun parseMinSdk(label: String?): Int? {
        val androidMajor = label?.let { Regex("(?i)Android\\s*(\\d+)").find(it)?.groupValues?.get(1)?.toIntOrNull() } ?: return null
        return androidMajorToApi(androidMajor)
    }

    private fun androidMajorToApi(major: Int): Int? = when (major) {
        6 -> 23
        7 -> 24
        8 -> 26
        9 -> 28
        10 -> 29
        11 -> 30
        12 -> 31
        13 -> 33
        14 -> 34
        15 -> 35
        16 -> 36
        17 -> 37
        in 18..Int.MAX_VALUE -> major + 20
        else -> null
    }

    private fun parseVariant(version: RemotePackageVersion): Variant? {
        val match = variantPattern.find(version.versionName) ?: return null
        return Variant(match.groupValues[1], match.groupValues[2], match.groupValues[3])
    }

    private data class Variant(val xy: String, val zz: String, val dd: String)

    private val commonComparator = compareBy<RemotePackageVersion> { it.versionCode }
        .thenBy { if (it.fileType == PackageFileType.APK) 1 else 0 }
        .thenBy { if (it.statusText.equals("USABLE", true)) 1 else 0 }
}
