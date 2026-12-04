plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "net.seilent.funeplayer.client"
    compileSdk = 36

    defaultConfig {
        minSdk = 27
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                it.systemProperty("http.proxyHost", "127.0.0.1")
                it.systemProperty("http.proxyPort", "9")
                it.systemProperty("https.proxyHost", "127.0.0.1")
                it.systemProperty("https.proxyPort", "9")
            }
        }
    }
}

dependencies {
    api("net.seilent.funekit:api")
    implementation(project(":wire"))
    testImplementation(project(":engine"))
    testImplementation("net.seilent.funekit:fake")
    testImplementation(testFixtures("net.seilent.funekit:api"))
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.media3.session)
    testDebugImplementation(project(":rig"))
}
