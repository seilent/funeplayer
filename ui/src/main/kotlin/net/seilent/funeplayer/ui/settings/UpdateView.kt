package net.seilent.funeplayer.ui.settings

const val UPDATE = "update"
const val UPDATE_APP = "update app"
const val NOT_INSTALLED = "not installed"
const val BUSY = "server busy"
const val CHECKING = "checking"
const val CHECKING_FILE = "checking file"
const val INSTALLING = "installing"

data class UpdateView(
    val tag: String? = null,
    val size: Long = 0,
    val newer: Boolean? = null,
    val status: String = "",
    val info: String = "",
    val note: UpdateNote? = null,
    val downloading: Boolean = false,
    val download: String = "",
    val got: Long = 0,
    val verifying: Boolean = false,
    val installing: Boolean = false,
) {
    val version: String? get() = tag?.removePrefix("v")
    val busy: Boolean get() = downloading || verifying
    val holds: Boolean get() = busy || installing
}

enum class UpdateNote { RateLimited, NotAllowed }
