package net.seilent.funeplayer.logic

import net.seilent.funekit.logic.Gen
import net.seilent.funekit.logic.GenException
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.SetProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.io.File

private fun <T> gen(what: () -> T): T = try {
    what()
} catch (e: GenException) {
    throw GradleException(e.message ?: "gen failed")
}

@CacheableTask
abstract class GenResTask : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val root: DirectoryProperty

    @get:OutputDirectory
    abstract val out: DirectoryProperty

    @TaskAction
    fun run() {
        val files = gen { Gen.glyphDrawables(root.get().asFile) }
        out.get().asFile.deleteRecursively()
        for ((name, text) in files) File(out.get().asFile, name).also { it.parentFile.mkdirs() }.writeText(text)
    }
}

@CacheableTask
abstract class CheckUiImportsTask : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    @get:Input
    abstract val projects: SetProperty<String>

    @get:Input
    abstract val packages: ListProperty<String>

    @get:OutputFile
    abstract val stamp: RegularFileProperty

    @TaskAction
    fun run() {
        val bad = projects.get().filter { it in setOf(":app", ":fake", ":engine", ":client") }
        if (bad.isNotEmpty()) throw GradleException("checkUiImports: :ui depends on $bad")
        val importLine = Regex("^import\\s+(net\\.seilent\\.[A-Za-z0-9_.]+)")
        val ok = packages.get()
        val hits = sources.asFileTree.matching { include("**/*.kt") }.files.sortedBy { it.path }.flatMap { f ->
            f.readLines().withIndex().mapNotNull { (i, line) ->
                val fq = importLine.find(line)?.groupValues?.get(1) ?: return@mapNotNull null
                if (ok.any { fq.startsWith("$it.") }) null else "${f.name}:${i + 1}: $fq"
            }
        }
        if (hits.isNotEmpty()) throw GradleException("checkUiImports:\n" + hits.joinToString("\n"))
        stamp.get().asFile.writeText("ok\n")
    }
}

class GenPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        val checks = project.layout.buildDirectory.dir("checks")
        project.tasks.register("genRes", GenResTask::class.java) {
            group = "funeplayer"
            root.set(project.rootProject.layout.projectDirectory.dir("kit/tokens/funeos"))
            out.set(project.layout.buildDirectory.dir("generated/funeos/res"))
        }
        val checkUiImports = project.tasks.register("checkUiImports", CheckUiImportsTask::class.java) {
            group = "verification"
            sources.from(project.layout.projectDirectory.dir("src"))
            val confs = listOf("debugCompileClasspath", "releaseCompileClasspath", "debugRuntimeClasspath", "releaseRuntimeClasspath")
            for (c in confs) projects.addAll(project.configurations.named(c).map { conf ->
                conf.incoming.resolutionResult.allComponents.mapNotNull { (it.id as? ProjectComponentIdentifier)?.projectPath }
            })
            packages.set(listOf("net.seilent.funeplayer.ui", "net.seilent.funekit"))
            stamp.set(checks.map { it.file("checkUiImports") })
        }
        project.tasks.matching { it.name == "check" }.configureEach { dependsOn(checkUiImports) }
    }
}
