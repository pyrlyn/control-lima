// HTTP API and the services behind it. Ktor sits behind our HttpServer interface (http/KtorHttpServer.kt)
// and the HttpPoster interface (alerts/KtorHttpPoster.kt); nothing else touches Ktor types. Exposed and the
// SQLite driver live only in metrics/SqliteMetricsStore.kt.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

kotlin { jvmToolchain(21) }

// Read-only commands against the installed limactl and colima. Neither `check` nor `build` depends on it.
val integrationTestSources = sourceSets.create("integrationTest") {
    compileClasspath += sourceSets.main.get().output
    runtimeClasspath += sourceSets.main.get().output
}
configurations[integrationTestSources.implementationConfigurationName].extendsFrom(configurations.implementation.get(), configurations.api.get())
configurations[integrationTestSources.runtimeOnlyConfigurationName].extendsFrom(configurations.runtimeOnly.get())

dependencies {
    api(project(":shared"))
    api(project(":providers:process"))
    api(project(":providers:lima"))
    api(project(":providers:colima"))
    api(project(":providers:docker"))
    api(project(":providers:kube"))
    api(project(":providers:host"))
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.netty)
    implementation(libs.ktor.server.websockets)
    implementation(libs.ktor.client.core)
    implementation(libs.ktor.client.cio)
    implementation(libs.exposed.core)
    implementation(libs.exposed.jdbc)
    implementation(libs.sqlite.jdbc)
    testImplementation(kotlin("test"))
    testImplementation(libs.ktor.server.test.host)
    testImplementation(testFixtures(project(":providers:process")))
    "integrationTestImplementation"(kotlin("test-junit5"))
}

tasks.test { useJUnitPlatform() }

tasks.register<Test>("integrationTest") {
    group = "verification"
    description = "Runs read-only commands against the installed limactl and colima. Opt-in."
    testClassesDirs = integrationTestSources.output.classesDirs
    classpath = integrationTestSources.runtimeClasspath
    useJUnitPlatform()
    // The answer depends on what is installed, which Gradle does not see.
    outputs.upToDateWhen { false }
    testLogging {
        events("passed", "skipped", "failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        showStandardStreams = true
    }
}
