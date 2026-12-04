package net.seilent.funeplayer.baselineprofile

import androidx.benchmark.macro.MacrobenchmarkScope

const val PACKAGE = "net.seilent.funeplayer"

fun MacrobenchmarkScope.journey() {
    pressHome()
    startActivityAndWait()
    device.waitForIdle()
}
