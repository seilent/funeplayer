plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "net.seilent.funeplayer.rig"
    compileSdk = 36

    defaultConfig {
        minSdk = 27
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    api(project(":client"))
    api(project(":engine"))
    api("net.seilent.funekit:fake")
    api(libs.robolectric)
    api(libs.kotlinx.coroutines.test)
}
