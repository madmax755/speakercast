import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Release signing material lives OUTSIDE the repository. Override the location with
// -Pspeakercast.keystoreProperties=/path/to/file.properties if needed.
val keystorePropsFile = file(
    (findProperty("speakercast.keystoreProperties") as String?)
        ?: "${rootDir.parentFile}/sonos-cast-keys/freecast-upload.properties"
)

// Play Store screenshots are rendered by Roborazzi tests (app/src/test/.../screenshots). They
// only run for `./gradlew storeScreenshots`; the normal unit-test run skips them.
val screenshotRun = gradle.startParameter.taskNames.any { it.substringAfterLast(':') == "storeScreenshots" }
val screenshotBuildDir = layout.buildDirectory.dir("outputs/store-screenshots")
val storeDir = file((findProperty("speakercast.storeDir") as String?) ?: "${rootDir.parentFile}/speakercast-store")

val keystoreProps = Properties().apply {
    if (keystorePropsFile.isFile) keystorePropsFile.inputStream().use { load(it) }
}

android {
    namespace = "com.maxkendall.speakercast"
    compileSdk = 36
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "com.maxkendall.speakercast"
        minSdk = 29
        targetSdk = 36
        versionCode = 1
        versionName = "1.0.0"
    }

    signingConfigs {
        if (keystorePropsFile.isFile) {
            create("release") {
                storeFile = file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "DebugProbesKt.bin")
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
        // Robolectric screenshot tests need Android resources. The normal JVM
        // unit-test run does not, and skipping them avoids resource-merge work.
        unitTests.isIncludeAndroidResources = screenshotRun
        unitTests.all { test ->
            if (screenshotRun) {
                test.filter.includeTestsMatching("com.maxkendall.speakercast.screenshots.*")
                test.systemProperty("roborazzi.test.record", "true")
                test.systemProperty("speakercast.screenshotDir", screenshotBuildDir.get().asFile.absolutePath)
                test.outputs.upToDateWhen { false }
            } else {
                test.exclude("com/maxkendall/speakercast/screenshots/**")
            }
        }
    }
    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.10.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")

    // Screenshot tests only (never packaged in the release app).
    testImplementation("org.robolectric:robolectric:4.16.1")
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.50.0")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

// Renders the Play Store screenshots and copies them to ../speakercast-store/screenshots
// (override the destination with -Pspeakercast.storeDir=/path).
tasks.register<Copy>("storeScreenshots") {
    group = "verification"
    description = "Renders the Play Store phone screenshots with Roborazzi."
    dependsOn("testDebugUnitTest")
    from(screenshotBuildDir)
    include("*.png")
    into(File(storeDir, "screenshots"))
}
