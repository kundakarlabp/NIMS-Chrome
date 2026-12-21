plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "org.kundakarlab.nimsresults"
    compileSdk = 35

    defaultConfig {
        applicationId = "org.kundakarlab.nimsresults.recovery"
        minSdk = 26
        targetSdk = 35
        versionCode = 20012
        versionName = "2.0.11"
        val provenanceSha = System.getenv("GITHUB_SHA")?.take(12)
            ?.takeIf { it.matches(Regex("[a-fA-F0-9]{12}")) } ?: "local"
        buildConfigField("String", "SOURCE_COMMIT", "\"$provenanceSha\"")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    // Update-compatible builds require the EXISTING installation's signer.
    // Never generate a new key automatically or silently substitute a new
    // debug keystore. Credentials are read from CI environment, not the repo.
    val signingStore = System.getenv("NIMS_SIGNING_STORE_FILE").orEmpty()
    val signingPass = System.getenv("NIMS_SIGNING_STORE_PASSWORD").orEmpty()
    val signingAlias = System.getenv("NIMS_SIGNING_KEY_ALIAS").orEmpty()
    val signingKeyPass = System.getenv("NIMS_SIGNING_KEY_PASSWORD").orEmpty()
    val supplied = listOf(signingStore, signingPass, signingAlias, signingKeyPass)
    require(supplied.all(String::isBlank) || supplied.all(String::isNotBlank)) {
        "Provide all four persistent signing inputs or none."
    }
    if (supplied.all(String::isNotBlank)) {
        signingConfigs {
            create("nimsPersistent") {
                storeFile = file(signingStore)
                storePassword = signingPass
                keyAlias = signingAlias
                keyPassword = signingKeyPass
            }
        }
        buildTypes {
            // Local unit-test artifacts can still use a debug variant,
            // but clinician-distributed builds MUST be non-debuggable.
            getByName("debug") {
                signingConfig = signingConfigs.getByName("nimsPersistent")
            }
            getByName("release") {
                isDebuggable = false
                signingConfig = signingConfigs.getByName("nimsPersistent")
            }
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources.excludes += setOf(
            // Unused post-quantum-cryptography lookup tables bundled by a
            // transitive PDFBox/BouncyCastle dependency. Clinical PDF read,
            // page rendering, and conventional encrypted PDF functionality
            // do not depend on SIKE or Picnic algorithm parameter tables.
            "org/bouncycastle/pqc/crypto/picnic/lowmc.properties",
            "org/bouncycastle/pqc/crypto/sike/p434.properties",
            "org/bouncycastle/pqc/crypto/sike/p503.properties",
            "org/bouncycastle/pqc/crypto/sike/p610.properties",
            "org/bouncycastle/pqc/crypto/sike/p751.properties",
            "META-INF/DEPENDENCIES",
            "META-INF/LICENSE",
            "META-INF/LICENSE.txt",
            "META-INF/NOTICE",
            "META-INF/NOTICE.txt"
        )
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.activity:activity-compose:1.10.1")
    // Resolve an AndroidX Fragment version compatible with Activity Result APIs.
    implementation("androidx.fragment:fragment:1.8.9")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.7")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0")
    // Bundled, offline capable fallback for a captured photo or QR image;
    // Google Code Scanner alone relies on a Play Services module download.
    implementation("com.google.mlkit:barcode-scanning:17.3.0")
    implementation("androidx.core:core:1.15.0")
    implementation("org.jsoup:jsoup:1.18.3")
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("com.squareup.okhttp3:okhttp-tls:4.12.0")
}
