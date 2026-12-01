plugins {
    alias(preferencesLibs.plugins.kotlin.jvm)
    `maven-publish`
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    compileOnly(preferencesLibs.kotlin.compiler.embeddable)
}

publishing {
    publications {
        register<MavenPublication>("compiler") {
            from(components["java"])
        }
    }
}
