import com.android.build.api.dsl.LibraryExtension

plugins {
    alias(preferencesLibs.plugins.android.library)
    `maven-publish`
}

extensions.configure<LibraryExtension>("android") {
    namespace = "yangfentuozi.preferences.runtime"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        minSdk = 29
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    publishing {
        singleVariant("release")
    }
}

dependencies {
    api(preferencesLibs.kotlinx.coroutines.core)
}

publishing {
    publications {
        register<MavenPublication>("runtime") {
            afterEvaluate {
                from(components["release"])
            }
        }
    }
}
