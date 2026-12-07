plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "net.seilent.funeplayer.wire"
    compileSdk = 36

    defaultConfig {
        minSdk = 27
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        aidl = true
    }
}

dependencies {
    api(project(":codec"))
    api("net.seilent.funekit:api")
}
