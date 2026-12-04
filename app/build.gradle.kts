plugins {
    id("com.android.application")
}

android {
    namespace = "com.mirrortv.receiver"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.mirrortv.receiver"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Signed with the debug key so the APK can be sideloaded without extra setup.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }

    packaging {
        resources {
            excludes += setOf(
                "META-INF/INDEX.LIST",
                "META-INF/io.netty.versions.properties",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/*.kotlin_module",
                "META-INF/versions/**",
            )
        }
    }

    lint {
        abortOnError = false
    }
}

val netty = "4.2.20.Final"

dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.4")

    // AirPlay protocol (vendored from serezhka/java-airplay, MIT) dependencies
    implementation("io.netty:netty-codec-http:$netty")
    implementation("io.netty:netty-handler:$netty")
    implementation("io.netty:netty-transport:$netty")
    implementation("com.googlecode.plist:dd-plist:1.30")
    implementation("net.i2p.crypto:eddsa:0.3.0")
    implementation("org.whispersystems:curve25519-java:0.5.0")
    implementation("org.jmdns:jmdns:3.6.1")
    implementation("io.lindstrom:m3u8-parser:0.30")
    implementation("org.slf4j:slf4j-api:2.0.16")
    implementation("com.github.tony19:logback-android:3.0.0")

    compileOnly("org.projectlombok:lombok:1.18.48")
    annotationProcessor("org.projectlombok:lombok:1.18.48")
}
