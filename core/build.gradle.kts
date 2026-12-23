plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("org.jetbrains.kotlin.plugin.serialization")
}

/** Everything that can be tested without a phone. `jvm` is for the Android app, `js` for the web and desktop versions. */
kotlin {
    jvmToolchain(17)
    compilerOptions { freeCompilerArgs.add("-Xexpect-actual-classes") }
    jvm()
    js { nodejs { testTask { useMocha { timeout = "60s" } } }; browser { testTask { enabled = false } } }
    sourceSets {
        commonMain.dependencies {
            api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
            api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
        }
        commonTest { kotlin.srcDir("src/sim/kotlin") }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
        }
    }
}
tasks.withType<Test> { useJUnitPlatform(); environment("FM1_TEST_CATALOG", System.getenv("FM1_TEST_CATALOG") ?: "") }
