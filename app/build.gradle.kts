import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Datos de firma: viven fuera del control de versiones (firma.properties en la raíz).
val firma = Properties().apply {
    val f = rootProject.file("firma.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "com.lectordocumentos.app"
    compileSdk { version = release(37) { minorApiLevel = 2 } }

    defaultConfig {
        applicationId = "com.lectordocumentos.app"
        minSdk = 35
        targetSdk = 37
        versionCode = 2
        versionName = "1.0.0"
        // "usuario/repositorio" de GitHub; vacío = actualizaciones sin configurar.
        buildConfigField("String", "REPO_GITHUB", "\"Jockeradg/lector-pdf\"")
    }
    signingConfigs {
        if (!firma.isEmpty) create("propia") {
            storeFile = rootProject.file(firma.getProperty("archivo"))
            storePassword = firma.getProperty("clave")
            keyAlias = firma.getProperty("alias")
            keyPassword = firma.getProperty("clave")
        }
    }
    buildTypes {
        debug {
            applicationIdSuffix = ".pruebas"
            ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        }
        release {
            vcsInfo.include = false
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("propia")
            ndk { abiFilters += "arm64-v8a" }
        }
        // Igual de optimizada que la definitiva, pero instalable junto a ella y en el emulador.
        create("ensayo") {
            initWith(getByName("release"))
            applicationIdSuffix = ".pruebas"
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
            ndk { abiFilters += "x86_64" }
        }
    }
    // No incluir en la APK datos del entorno de compilación.
    dependenciesInfo { includeInApk = false; includeInBundle = false }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    androidResources { localeFilters += "es" }
    // La app solo está en español, así que no hay traducciones que echar en falta.
    lint { disable += "MissingTranslation" }
}

// Versiones exactas de lo que va dentro de la APK (app/gradle.lockfile), para buscar vulnerabilidades conocidas.
// Tras cambiar una dependencia: gradlew :app:dependencies --configuration releaseRuntimeClasspath --write-locks
configurations.matching { it.name == "releaseRuntimeClasspath" }.configureEach {
    resolutionStrategy.activateDependencyLocking()
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.appcompat:appcompat:1.8.0")
    implementation("androidx.core:core-ktx:1.20.0")
    implementation("androidx.core:core-splashscreen:1.2.0")
    implementation("androidx.fragment:fragment-compose:1.9.2")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
    implementation("com.google.android.material:material:1.14.0")
    implementation("androidx.pdf:pdf-viewer-fragment:1.0.0-beta01")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    testImplementation("junit:junit:4.13.2")
    // En las pruebas de JVM, org.json de Android es solo un esqueleto.
    testImplementation("org.json:json:20250517")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
}
