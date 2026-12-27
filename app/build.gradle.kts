plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.google.gms.google-services")
}

android {
    namespace = "id.brankasakun"
    compileSdk = 35

    defaultConfig {
        applicationId = "id.brankasakun"
        minSdk = 26
        targetSdk = 35
        versionCode = 16
        versionName = "1.2.11"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Hanya bahasa yang dipakai aplikasi; membuang resource bahasa lain library.
        resourceConfigurations += listOf("id", "en")
    }

    signingConfigs {
        getByName("debug") {
            // Kunci debug persisten khusus Brankas di home dir, supaya
            // update berikutnya menimpa tanpa uninstall dan sidik jari
            // SHA-1 untuk Firebase tetap sama antar-build. Bukan kunci Padu.
            // Gradle di VM ini berjalan sebagai root, jadi user.home
            // menunjuk /root; cari juga di /home/hatch tempat keystore
            // persisten disimpan.
            val existingDebugKeystore = listOf(
                file(System.getProperty("user.home") + "/brankas-debug.keystore"),
                file("/home/hatch/brankas-debug.keystore")
            ).firstOrNull { it.exists() }
            if (existingDebugKeystore != null) {
                storeFile = existingDebugKeystore
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }
    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            // Tanda tangan sama persis dengan debug (keystore persisten yang
            // sama) supaya APK release menimpa versi terpasang tanpa uninstall
            // dan sidik jari Firebase tidak berubah.
            signingConfig = signingConfigs.getByName("debug")
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

dependencies {
    implementation(platform("com.google.firebase:firebase-bom:33.4.0"))
    implementation("com.google.firebase:firebase-auth")
    // Explicit: already resolved transitively at 1.8.0; used for compat
    // window-insets handling so startup avoids direct API 30+ references.
    implementation("androidx.core:core:1.8.0")
    // Daftar akun daur-ulang baris (RecyclerView) supaya 10.000+ akun lancar.
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.credentials:credentials:1.3.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.3.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")
    // Otorisasi scope Drive (appDataFolder) untuk backup Google Drive.
    implementation("com.google.android.gms:play-services-auth:21.3.0")
    testImplementation("junit:junit:4.13.2")
    // org.json asli untuk unit test JVM (stub Android melempar pengecualian).
    testImplementation("org.json:json:20240303")
}
