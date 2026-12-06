import org.gradle.api.tasks.compile.JavaCompile

plugins { id("com.android.application") }

// 源码含中文/Emoji，强制 UTF-8
tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
}

android {
    namespace = "com.soundkiller"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.soundkiller"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "1.0.0"
    }

    signingConfigs {
        create("release") {
            storeFile = file("../keystore/soundkiller.jks")
            storePassword = "soundkiller"
            keyAlias = "soundkiller"
            keyPassword = "soundkiller"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

// Shizuku：把授权动作交给设备上的 Shizuku（等价无线 ADB，无需电脑）
dependencies {
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    implementation("androidx.annotation:annotation:1.9.1")
}