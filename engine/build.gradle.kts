import java.util.Properties

plugins {
    alias(libs.plugins.android.library)
}

val noLastFm = providers.gradleProperty("noLastFm").isPresent
val lastFm = rootProject.file("app/keystores/lastfm.properties").takeIf { it.exists() && !noLastFm }?.let { f ->
    Properties().apply { f.inputStream().use { load(it) } }
}
val lastFmHex = Regex("[0-9a-f]{32}")

fun lastFmValue(name: String) = "\"" + lastFm?.getProperty(name)?.trim()?.takeIf { lastFmHex.matches(it) }.orEmpty() + "\""

android {
    namespace = "net.seilent.funeplayer.engine"
    compileSdk = 36
    ndkVersion = "29.0.14206865"

    defaultConfig {
        minSdk = 27
        consumerProguardFiles("consumer-rules.pro")
        buildConfigField("String", "LASTFM_KEY", "\"\"")
        buildConfigField("String", "LASTFM_SECRET", "\"\"")
        externalNativeBuild {
            cmake {
                arguments += listOf("-DANDROID_STL=c++_static")
                targets += "funeplayer"
            }
        }
    }

    buildTypes {
        getByName("debug") {
            ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
        }
        getByName("release") {
            ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
            buildConfigField("String", "LASTFM_KEY", lastFmValue("lastfm.key"))
            buildConfigField("String", "LASTFM_SECRET", lastFmValue("lastfm.secret"))
        }
    }

    buildFeatures {
        buildConfig = true
    }

    externalNativeBuild {
        cmake {
            path = file("CMakeLists.txt")
            version = "4.1.2"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                it.maxHeapSize = "2g"
                it.systemProperty("http.proxyHost", "127.0.0.1")
                it.systemProperty("http.proxyPort", "9")
                it.systemProperty("https.proxyHost", "127.0.0.1")
                it.systemProperty("https.proxyPort", "9")
            }
        }
    }
}

dependencies {
    api(project(":wire"))
    implementation(project(":artist"))
    implementation("net.seilent.funekit:core")
    implementation("net.seilent.funekit:artist")
    implementation(libs.media3.session)
    debugImplementation("net.seilent.funekit:fake")
    testImplementation(testFixtures("net.seilent.funekit:artist"))
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.kotlinx.coroutines.test)
}
