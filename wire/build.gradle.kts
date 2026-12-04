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

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

dependencies {
    api("net.seilent.funekit:api")
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
}
