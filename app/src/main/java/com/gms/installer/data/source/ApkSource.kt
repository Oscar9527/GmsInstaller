package com.gms.installer.data.source

import com.gms.installer.model.DeviceProfile
import com.gms.installer.model.RemotePackageVersion

interface ApkSource {
    suspend fun fetchVersions(packageName: String, device: DeviceProfile): List<RemotePackageVersion>
}
