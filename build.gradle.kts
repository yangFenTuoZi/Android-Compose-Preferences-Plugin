plugins {
    `java-gradle-plugin`
    `maven-publish`
    alias(preferencesLibs.plugins.kotlin.jvm)
    alias(preferencesLibs.plugins.android.library) apply false
}

allprojects {
    group = "yangfentuozi.preferences"
    version = "1.0"
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    compileOnly(preferencesLibs.kotlin.gradle.plugin.api)
}

val compilerMetadata = tasks.register<WriteProperties>("compilerMetadata") {
    destinationFile = layout.buildDirectory.file("generated/compiler-metadata/compiler.properties")
    property("version", project.version.toString())
}

tasks.processResources {
    from(compilerMetadata) {
        into("yangfentuozi/preferences/gradle")
    }
}

gradlePlugin {
    plugins {
        register("preferenceData") {
            id = "yangfentuozi.preference-data"
            implementationClass =
                "yangfentuozi.preferences.gradle.PreferenceDataGradlePlugin"
        }
    }
}
