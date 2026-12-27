plugins {
    id("com.android.application")
}

val signingEnvironment = listOf(
    "WUTINSPECTOR_KEYSTORE_PATH", "WUTINSPECTOR_KEYSTORE_PASSWORD",
    "WUTINSPECTOR_KEY_ALIAS", "WUTINSPECTOR_KEY_PASSWORD"
).associateWith { providers.environmentVariable(it).orNull }
val releaseSigningReady = signingEnvironment.values.all { !it.isNullOrBlank() }
val verifyReleaseSigning by tasks.registering {
    group = "verification"
    description = "Require all WutInspector release signing inputs."
    doLast {
        check(releaseSigningReady) {
            "Release signing requires WUTINSPECTOR_KEYSTORE_PATH, WUTINSPECTOR_KEYSTORE_PASSWORD, WUTINSPECTOR_KEY_ALIAS and WUTINSPECTOR_KEY_PASSWORD."
        }
        check(file(signingEnvironment.getValue("WUTINSPECTOR_KEYSTORE_PATH")!!).isFile) {
            "WutInspector release keystore is missing."
        }
    }
}

android {
    namespace = "com.wutinspector.app"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        applicationId = "com.wutinspector.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 2
        versionName = "0.1.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    signingConfigs {
        if (releaseSigningReady) {
            create("release") {
                storeFile = file(signingEnvironment.getValue("WUTINSPECTOR_KEYSTORE_PATH")!!)
                storeType = "PKCS12"
                storePassword = signingEnvironment.getValue("WUTINSPECTOR_KEYSTORE_PASSWORD")
                keyAlias = signingEnvironment.getValue("WUTINSPECTOR_KEY_ALIAS")
                keyPassword = signingEnvironment.getValue("WUTINSPECTOR_KEY_PASSWORD")
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            if (releaseSigningReady) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }
    buildFeatures { buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    lint { abortOnError = true }
}

tasks.configureEach {
    if (name == "preReleaseBuild" || name == "packageRelease" || name == "bundleRelease" || name == "assembleRelease") {
        dependsOn(verifyReleaseSigning)
    }
}
dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
}
