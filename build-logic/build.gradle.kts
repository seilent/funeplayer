plugins {
    `kotlin-dsl`
}

gradlePlugin {
    plugins {
        create("gen") {
            id = "funeplayer.gen"
            implementationClass = "net.seilent.funeplayer.logic.GenPlugin"
        }
    }
}

dependencies {
    implementation("net.seilent.funekit:funekit-logic")
}
