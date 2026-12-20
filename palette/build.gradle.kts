import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// The themes: plain Kotlin, the same for the phone and the watch, and written down for the web (palettes.json).
plugins {
    alias(libs.plugins.kotlin.jvm)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    testImplementation(libs.junit)
}

// Writes every color of every theme into palettes.json, which the tests hold the code to and the web is made from.
tasks.register<JavaExec>("record") {
    group = "verification"
    description = "Writes palettes.json again, after a theme was added or changed."
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("org.beyondmaps.palette.RecordKt")
    args(layout.projectDirectory.file("palettes.json").asFile.path)
}
