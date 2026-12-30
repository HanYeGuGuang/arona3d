plugins {
    id("com.android.application")
}

val aronaUrl: String = (project.findProperty("arona.url") as String?)
    ?: "https://arona3d.hanyeguguang.ccwu.cc/"

android {
    namespace = "com.hanyeguguang.arona3d"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.hanyeguguang.arona3d"
        minSdk = 26
        targetSdk = 35
        versionCode = 3
        versionName = "1.0.2"
        buildConfigField("String", "ARONA_URL", "\"$aronaUrl\"")
    }

    buildFeatures {
        buildConfig = true
    }

    signingConfigs {
        create("release") {
            val ks = file("keystore/arona3d.jks")
            if (ks.exists()) {
                // 口令优先取 gradle.properties / -P 参数，默认值仅供本地调试，请自行改掉
                storeFile = ks
                storePassword = (project.findProperty("arona.storePassword") as String?) ?: "arona3d2026"
                keyAlias = (project.findProperty("arona.keyAlias") as String?) ?: "arona3d"
                keyPassword = (project.findProperty("arona.keyPassword") as String?) ?: "arona3d2026"
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            signingConfig = signingConfigs.getByName("release").takeIf { file("keystore/arona3d.jks").exists() }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
