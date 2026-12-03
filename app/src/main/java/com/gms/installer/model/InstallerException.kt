package com.gms.installer.model

import java.io.IOException

internal open class InstallerException(message: String, cause: Throwable? = null) : IOException(message, cause)
