import com.android.build.api.artifact.SingleArtifact
import net.seilent.funekit.logic.CheckNoScrapeTask
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.attributes.Attribute
import org.w3c.dom.Element
import java.net.URLEncoder
import java.util.Properties
import javax.xml.parsers.DocumentBuilderFactory

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.baselineprofile)
}

val keystoreFile = rootProject.file("app/keystores/keystore.properties")

val flavor = "fdroid"

android {
    namespace = "net.seilent.funeplayer"
    compileSdk = 36
    ndkVersion = "29.0.14206865"

    defaultConfig {
        applicationId = "net.seilent.funeplayer"
        minSdk = 27
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
        buildConfigField("boolean", "SAVER_ON", "true")
    }

    flavorDimensions += "store"
    productFlavors {
        create(flavor) { dimension = "store" }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
        }
        debug {
            ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
            buildConfigField("boolean", "SAVER_ON", "false")
        }
        create("benchmark") {
            initWith(getByName("release"))
            buildConfigField("boolean", "SAVER_ON", "false")
            isDebuggable = false
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
        }
        create("flip") {
            initWith(getByName("benchmark"))
            buildConfigField("boolean", "SAVER_ON", "true")
            matchingFallbacks += listOf("release")
        }
    }

    sourceSets {
        getByName("debug") {
            kotlin.directories += "src/reads/kotlin"
        }
        getByName("benchmark") {
            kotlin.directories += "src/reads/kotlin"
        }
        getByName("flip") {
            kotlin.directories += "src/reads/kotlin"
            kotlin.directories += "src/benchmark/kotlin"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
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
    implementation(project(":state"))
    implementation("net.seilent.funekit:core")
    implementation("net.seilent.funekit:artist")
    implementation(project(":ui"))
    implementation(project(":engine"))
    implementation(project(":client"))
    add("${flavor}Implementation", project(":netease"))
    add("${flavor}Implementation", project(":youtube"))
    implementation(libs.androidx.profileinstaller)
    baselineProfile(project(":baselineprofile"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.activity.compose)
    implementation(libs.androidx.core)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.androidx.browser)
    debugImplementation("net.seilent.funekit:fake")
    testImplementation("net.seilent.funekit:fake")
    testImplementation("net.seilent.funekit:sheet")
    testImplementation(testFixtures("net.seilent.funekit:artist"))
    testImplementation(testFixtures("net.seilent.funekit:screens"))
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.androidx.window.testing)
    add("testDebugImplementation", project(":rig"))
    debugImplementation(libs.compose.ui.test.manifest)
}

val gmsBans = listOf("com.google.android.gms", "com.google.firebase", "com.android.billingclient")

val checkNoGms = tasks.register("checkNoGms")

fun banName(check: String, flavor: String, type: String) =
    check + flavor.replaceFirstChar { it.uppercase() } + if (type == "Release") "" else type

listOf("Release", "Benchmark", "Flip").forEach { type ->
    val task = tasks.register(banName("checkNoGms", flavor, type)) {
        val conf = "${flavor}${type}RuntimeClasspath"
        val banned = gmsBans
        val ids = configurations.named(conf)
            .map { c -> c.incoming.resolutionResult.allComponents.mapNotNull { (it.id as? ModuleComponentIdentifier)?.let { m -> "${m.group}:${m.module}" } } }
        inputs.property("ids", ids)
        doLast {
            val bad = ids.get().filter { id -> banned.any { id.startsWith(it) } }
            check(bad.isEmpty()) { "$conf has $banned: $bad" }
        }
    }
    checkNoGms.configure { dependsOn(task) }
}

val checkNoScrape = tasks.register("checkNoScrape")

val artifactType = Attribute.of("artifactType", String::class.java)

val scrapers = mapOf(":netease" to "netease", ":youtube" to "youtube")

listOf("Release", "Benchmark", "Flip").forEach { type ->
    val conf = "${flavor}${type}RuntimeClasspath"
    val scans = listOf(Triple("", scrapers.keys.toSet(), emptySet<String>())) +
        scrapers.map { (path, source) -> Triple(source.replaceFirstChar { it.uppercase() }, setOf(path), setOf(source)) }
    scans.forEach { (source, paths, allowed) ->
        val inside = allowed.isNotEmpty()
        val task = tasks.register<CheckNoScrapeTask>(banName("checkNoScrape$source", flavor, type)) {
            classes.from(configurations.named(conf).map { c ->
                c.incoming.artifactView {
                    attributes { attribute(artifactType, "android-classes-jar") }
                    componentFilter { id -> ((id as? ProjectComponentIdentifier)?.buildTreePath in paths) == inside }
                }.files
            })
            allow.set(allowed)
            stamp.set(layout.buildDirectory.file("checks/$name"))
        }
        checkNoScrape.configure { dependsOn(task) }
    }
}

val checkNoFakeRelease = tasks.register("checkNoFakeRelease")

val checkHomeAlias = tasks.register("checkHomeAlias")

val flipTypes = setOf("flip", "benchmarkFlip", "nonMinifiedFlip")

abstract class HomeAliasCheck : DefaultTask() {
    @get:InputFile
    abstract val manifest: RegularFileProperty

    @get:Input
    abstract val wanted: Property<Boolean>

    @TaskAction
    fun run() {
        val has = Regex("<activity-alias\\b[^>]*android:name=\"[^\"]*\\.Home\"").containsMatchIn(manifest.get().asFile.readText())
        check(has == wanted.get()) { "${manifest.get().asFile}: the .Home alias is ${if (has) "present" else "absent"}" }
    }
}

val checkNoHomeFlip = tasks.register("checkNoHomeFlip")

abstract class HomeFlipCheck : DefaultTask() {
    @get:InputFile
    abstract val manifest: RegularFileProperty

    @TaskAction
    fun run() {
        val file = manifest.get().asFile
        check("android.intent.category.HOME" !in file.readText()) { "$file: the HOME category in a flip manifest" }
    }
}

val checkNoUsbAskFlip = tasks.register("checkNoUsbAskFlip")

abstract class UsbAskCheck : DefaultTask() {
    @get:InputFile
    abstract val manifest: RegularFileProperty

    @TaskAction
    fun run() {
        val file = manifest.get().asFile
        val text = file.readText()
        check("android.hardware.usb.action.USB_DEVICE_ATTACHED" !in text) { "$file: a USB_DEVICE_ATTACHED filter in a flip manifest" }
    }
}

val checkNoSensitive = tasks.register("checkNoSensitive")

val sensitiveNames = listOf(
    "RECORD_AUDIO", "READ_SMS", "RECEIVE_SMS", "SEND_SMS", "RECEIVE_MMS", "READ_CALL_LOG", "READ_CONTACTS", "QUERY_ALL_PACKAGES",
    "SYSTEM_ALERT_WINDOW", "REQUEST_INSTALL_PACKAGES", "MANAGE_EXTERNAL_STORAGE", "PACKAGE_USAGE_STATS",
    "BIND_NOTIFICATION_LISTENER_SERVICE", "BIND_ACCESSIBILITY_SERVICE", "BIND_DEVICE_ADMIN",
).map { "android.permission.$it" }.toSet() + setOf(
    "android.service.notification.NotificationListenerService",
    "android.accessibilityservice.AccessibilityService",
    "android.app.action.DEVICE_ADMIN_ENABLED",
    "android.hardware.microphone",
)

abstract class SensitiveCheck : DefaultTask() {
    @get:InputFile
    abstract val manifest: RegularFileProperty

    @get:Input
    abstract val names: SetProperty<String>

    @TaskAction
    fun run() {
        val ns = "http://schemas.android.com/apk/res/android"
        val file = manifest.get().asFile
        val listed = names.get()
        val bad = mutableListOf<String>()
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(file)
        val all = doc.getElementsByTagName("*")
        for (i in 0 until all.length) {
            val e = all.item(i) as Element
            for (a in listOf("name", "permission")) {
                val v = e.getAttributeNS(ns, a)
                if (v in listed) bad += "$file: ${e.tagName} $v"
            }
        }
        check(bad.isEmpty()) { bad.joinToString("; ") }
    }
}

val releaseTypes = setOf("release", "benchmarkRelease", "nonMinifiedRelease")

val checkNoReadRelease = tasks.register("checkNoReadRelease")

abstract class ReadCheck : DefaultTask() {
    @get:InputFile
    abstract val manifest: RegularFileProperty

    @TaskAction
    fun run() {
        val file = manifest.get().asFile
        check(".ReadActivity" !in file.readText()) { "$file: ReadActivity in a release manifest" }
    }
}

val checkKeyguard = tasks.register("checkKeyguard")

val keyguardShown = setOf("net.seilent.funeplayer.LockActivity")

val keyguardAllowed = setOf("app/src/main/kotlin/net/seilent/funeplayer/Keyguard.kt requestDismissKeyguard")

val keyguardNames = listOf(
    "setShowWhenLocked", "FLAG_SHOW_WHEN_LOCKED", "FLAG_DISMISS_KEYGUARD", "setInheritShowWhenLocked",
    "setTurnScreenOn", "FLAG_TURN_SCREEN_ON", "disableKeyguard", "requestDismissKeyguard",
)

val keyguardSources = rootProject.fileTree(rootProject.projectDir) {
    include("*/src/**/*.kt", "*/src/**/*.java", "kit/*/src/**/*.kt", "kit/*/src/**/*.java")
    exclude(".*/**", "**/src/test*/**", "**/src/androidTest*/**", "build-logic/**", "kit/build-logic/**")
}

abstract class KeyguardCheck : DefaultTask() {
    @get:InputFile
    abstract val manifest: RegularFileProperty

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    @get:Internal
    abstract val root: DirectoryProperty

    @get:Input
    abstract val shown: SetProperty<String>

    @get:Input
    abstract val names: ListProperty<String>

    @get:Input
    abstract val allowed: SetProperty<String>

    @TaskAction
    fun run() {
        val ns = "http://schemas.android.com/apk/res/android"
        val file = manifest.get().asFile
        val ok = shown.get()
        val bad = mutableListOf<String>()
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(file)
        val all = doc.getElementsByTagName("*")
        for (i in 0 until all.length) {
            val e = all.item(i) as Element
            val name = e.getAttributeNS(ns, "name")
            if (e.hasAttributeNS(ns, "showWhenLocked") && (e.tagName != "activity" || name !in ok)) bad += "$file: showWhenLocked on ${e.tagName} $name"
            for (a in listOf("turnScreenOn", "inheritShowWhenLocked")) if (e.hasAttributeNS(ns, a)) bad += "$file: $a on ${e.tagName} $name"
            if (name == "android.permission.DISABLE_KEYGUARD") bad += "$file: ${e.tagName} $name"
        }
        val base = root.get().asFile
        val calls = allowed.get()
        val words = names.get().map { it to Regex("\\b$it\\b") }
        for (f in sources.files.sorted()) {
            val rel = f.relativeTo(base).invariantSeparatorsPath
            f.readLines().forEachIndexed { i, line ->
                for ((n, r) in words) if (r.containsMatchIn(line) && "$rel $n" !in calls) bad += "$rel:${i + 1}: $n"
            }
        }
        check(bad.isEmpty()) { "keyguard flags outside the lock screen: ${bad.joinToString("; ")}" }
    }
}

androidComponents {
    onVariants { v ->
        if (v.buildType !in flipTypes) return@onVariants
        val task = tasks.register<UsbAskCheck>("checkNoUsbAsk" + v.name.replaceFirstChar { it.uppercase() }) {
            manifest.set(v.artifacts.get(SingleArtifact.MERGED_MANIFEST))
        }
        checkNoUsbAskFlip.configure { dependsOn(task) }
    }
    onVariants { v ->
        val variant = v.name.replaceFirstChar { it.uppercase() }
        val task = tasks.register<SensitiveCheck>("checkNoSensitive$variant") {
            manifest.set(v.artifacts.get(SingleArtifact.MERGED_MANIFEST))
            names.set(sensitiveNames)
        }
        checkNoSensitive.configure { dependsOn(task) }
        if (v.buildType == "debug") return@onVariants
        val built = setOf("package$variant", "package${variant}Bundle")
        tasks.matching { t -> t.name in built }.configureEach { dependsOn(task) }
    }
    onVariants { v ->
        if (v.buildType !in releaseTypes) return@onVariants
        val task = tasks.register<ReadCheck>("checkNoRead" + v.name.replaceFirstChar { it.uppercase() }) {
            manifest.set(v.artifacts.get(SingleArtifact.MERGED_MANIFEST))
        }
        checkNoReadRelease.configure { dependsOn(task) }
    }
    onVariants { v ->
        val type = v.buildType ?: return@onVariants
        if (type == "debug") return@onVariants
        val task = tasks.register(banName("checkNoFakeRelease", v.flavorName.orEmpty(), type.replaceFirstChar { it.uppercase() })) {
            val conf = "${v.name}RuntimeClasspath"
            val paths = configurations.named(conf)
                .map { c -> c.incoming.resolutionResult.allComponents.mapNotNull { (it.id as? ProjectComponentIdentifier)?.projectPath } }
            inputs.property("paths", paths)
            doLast {
                check(":fake" !in paths.get()) { "$conf has project :fake" }
            }
        }
        checkNoFakeRelease.configure { dependsOn(task) }
    }
    onVariants { v ->
        val type = v.buildType ?: return@onVariants
        val task = tasks.register<HomeAliasCheck>("checkHomeAlias" + v.name.replaceFirstChar { it.uppercase() }) {
            manifest.set(v.artifacts.get(SingleArtifact.MERGED_MANIFEST))
            wanted.set(type !in flipTypes)
        }
        checkHomeAlias.configure { dependsOn(task) }
    }
    onVariants { v ->
        val task = tasks.register<KeyguardCheck>("checkKeyguard" + v.name.replaceFirstChar { it.uppercase() }) {
            manifest.set(v.artifacts.get(SingleArtifact.MERGED_MANIFEST))
            sources.from(keyguardSources)
            root.set(rootProject.layout.projectDirectory)
            shown.set(keyguardShown)
            names.set(keyguardNames)
            allowed.set(keyguardAllowed)
        }
        checkKeyguard.configure { dependsOn(task) }
    }
    onVariants { v ->
        if (v.buildType !in flipTypes) return@onVariants
        val task = tasks.register<HomeFlipCheck>("checkNoHomeFlip" + v.name.replaceFirstChar { it.uppercase() }) {
            manifest.set(v.artifacts.get(SingleArtifact.MERGED_MANIFEST))
        }
        checkNoHomeFlip.configure { dependsOn(task) }
    }
}

val lastFmFile = rootProject.file("app/keystores/lastfm.properties")
val noLastFm = providers.gradleProperty("noLastFm").isPresent
val lastFmHex = Regex("[0-9a-f]{32}")

val checkLastFmKey = tasks.register("checkLastFmKey") {
    val file = lastFmFile
    val skip = noLastFm
    val hex = lastFmHex
    doLast {
        if (skip) return@doLast
        check(file.exists()) { "app/keystores/lastfm.properties missing: add lastfm.key and lastfm.secret or pass -PnoLastFm" }
        val p = Properties().apply { file.inputStream().use { load(it) } }
        for (name in listOf("lastfm.key", "lastfm.secret")) {
            check(hex.matches(p.getProperty(name)?.trim().orEmpty())) { "$name in app/keystores/lastfm.properties is not 32 lowercase hex" }
        }
    }
}

tasks.matching { t -> t.name == "pre${flavor.replaceFirstChar { it.uppercase() }}ReleaseBuild" }.configureEach { dependsOn(checkLastFmKey) }

val checkNoKeyLeak = tasks.register("checkNoKeyLeak") {
    val root = rootProject.projectDir
    val keys = mapOf(keystoreFile to listOf("storePassword", "keyPassword"), lastFmFile to listOf("lastfm.key", "lastfm.secret"))
    rootProject.subprojects.forEach { mustRunAfter(it.tasks.withType<Test>()) }
    doLast {
        val present = keys.filterKeys { it.exists() }
        if (present.isEmpty()) {
            logger.lifecycle("no key file, scan skipped")
            return@doLast
        }
        val values = present.flatMap { (file, names) ->
            val p = Properties().apply { file.inputStream().use { load(it) } }
            names.mapNotNull { p.getProperty(it)?.trim()?.takeIf { v -> v.isNotEmpty() } }
        }
        val needles = values.flatMap { listOf(it, URLEncoder.encode(it, "UTF-8"), it.uppercase(), it.lowercase()) }.distinct()
        fun scanned(rel: List<String>): Boolean {
            if (rel.isEmpty()) return true
            if (rel.any { it in setOf(".git", ".gradle", ".kotlin", ".cxx") }) return false
            if (rel.take(2) == listOf("app", "keystores")) return false
            val b = rel.indexOf("build")
            return b < 0 || b == rel.lastIndex || rel[b + 1] in setOf("test-results", "reports")
        }
        val hits = root.walkTopDown()
            .onEnter { scanned(it.relativeTo(root).invariantSeparatorsPath.split('/').filter { s -> s.isNotEmpty() }) }
            .filter { it.isFile }
            .filter { f ->
                val rel = f.relativeTo(root).invariantSeparatorsPath.split('/')
                val b = rel.indexOf("build")
                b < 0 || b < rel.lastIndex - 1
            }
            .filter { f ->
                val text = String(f.readBytes(), Charsets.ISO_8859_1)
                needles.any { text.contains(it) }
            }
            .map { it.relativeTo(root).invariantSeparatorsPath }
            .toList()
        check(hits.isEmpty()) { "key value found in: ${hits.joinToString(", ")}" }
        logger.lifecycle("no key leak in ${root.name}")
    }
}

rootProject.subprojects.forEach { p -> p.tasks.withType<Test>().configureEach { finalizedBy(checkNoKeyLeak) } }

val sheets = gradle.startParameter.taskRequests.any { r -> r.args.any { "Sheet" in it } }

tasks.withType<Test>().configureEach {
    if (!sheets) {
        filter.excludeTestsMatching("net.seilent.funeplayer.launcher.sheet.*")
        filter.excludeTestsMatching("net.seilent.funeplayer.music.sheet.*")
        filter.excludeTestsMatching("net.seilent.funeplayer.widget.sheet.*")
    }
}

tasks.named("check") { dependsOn(checkNoGms, checkNoScrape, checkNoFakeRelease, checkHomeAlias, checkKeyguard, checkNoHomeFlip, checkNoUsbAskFlip, checkNoSensitive, checkNoReadRelease, checkNoKeyLeak) }
