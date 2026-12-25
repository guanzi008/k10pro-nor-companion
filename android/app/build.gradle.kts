plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val webAssets = tasks.register<Sync>("bundleWorkbench") {
    from(rootProject.file("../web"))
    into(layout.buildDirectory.dir("generated/workbench"))
    exclude("sim/generated/**")
    includeEmptyDirs = false
}

android {
    namespace = "io.github.guanzi008.k10companion"
    compileSdk = 35
    defaultConfig {
        applicationId = "io.github.guanzi008.k10companion"
        minSdk = 26
        targetSdk = 35
        versionCode = 4
        versionName = "0.2.0"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions.jvmTarget = "17"
    sourceSets["main"].assets.srcDir(webAssets)
}

tasks.named("preBuild").configure { dependsOn(webAssets) }

dependencies {
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.webkit:webkit:1.12.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
}
