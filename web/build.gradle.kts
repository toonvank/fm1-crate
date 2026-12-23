plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("org.jetbrains.kotlin.plugin.compose")
}

/** The web version, which the desktop version shows as well. ./gradlew :web:jsBrowserDistribution puts it in web/build/dist/js/productionExecutable. */
kotlin {
    js {
        browser { commonWebpackConfig { outputFileName = "crate.js" }; testTask { enabled = false } }
        binaries.executable()
    }
    sourceSets.jsMain.dependencies {
        implementation(project(":core"))
        implementation("org.jetbrains.compose.runtime:runtime:1.9.3")
        implementation("org.jetbrains.compose.html:html-core:1.9.3")
    }
}
