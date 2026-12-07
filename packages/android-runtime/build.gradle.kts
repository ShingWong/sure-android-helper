// SPDX-License-Identifier: MIT
plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.shingwong.sure.android"
    compileSdk = 36

    defaultConfig {
        minSdk = 29
        targetSdk = 36
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        buildConfig = false
    }

    testOptions {
        unitTests.isIncludeAndroidResources = false
    }

    packaging {
        resources.excludes += setOf(
            "META-INF/LICENSE*",
            "META-INF/NOTICE*",
            "META-INF/*.kotlin_module",
        )
    }
}

dependencies {
    // AndroidX is Apache-2.0; both versions are the M0-measured pins.
    api("androidx.webkit:webkit:1.14.0")
    api("androidx.core:core-ktx:1.17.0")

    // Locked by M0: bundled modern SQLite (Apache-2.0, SQLite 3.50.1).
    implementation("androidx.sqlite:sqlite-bundled:2.6.1")

    // Android has no platform MX/SRV/TXT API. dnsjava is BSD-2-Clause.
    implementation("dnsjava:dnsjava:3.6.3")

    // Test-only. JUnit 4 is EPL-1.0 and is never packaged in the runtime AAR.
    testImplementation("junit:junit:4.13.2")

    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test:core:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("junit:junit:4.13.2")
}
