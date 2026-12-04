package net.seilent.funeplayer.engine

import java.io.File

object CoreFile {
    private const val NAME = "native-core"
    const val FAKE = "fake"
    const val JNI = "jni"

    fun fake(dir: File): Boolean = File(dir, NAME).takeIf { it.isFile }?.readText()?.trim() == FAKE

    fun write(dir: File, core: String) = File(dir, NAME).writeText(core)
}
