plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.reboy"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.reboy.emulator"
        minSdk = 29 // Android 10
        targetSdk = 35
        // Sur GitHub, chaque compilation a un numéro plus grand que la précédente :
        // c'est lui que l'appli compare pour savoir si une mise à jour existe.
        val runNumber = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull()
        versionCode = runNumber ?: 1
        versionName = if (runNumber != null) "0.2.$runNumber" else "0.2.0"

        // Mises à jour intégrées : dépôt et version GitHub (« release ») suivis par l'appli
        buildConfigField("String", "UPDATE_REPO", "\"${System.getenv("REBOY_UPDATE_REPO") ?: "gabimarco23-beep/reboy"}\"")
        buildConfigField("String", "UPDATE_TAG", "\"${System.getenv("REBOY_UPDATE_TAG") ?: "dernier-apk"}\"")
        // Jeton GitHub en lecture seule, seulement nécessaire si le dépôt est privé (secret REBOY_UPDATE_TOKEN)
        buildConfigField("String", "UPDATE_TOKEN", "\"${System.getenv("REBOY_UPDATE_TOKEN").orEmpty()}\"")

        ndk {
            // Téléphones Android actuels (64 bits) et anciens (32 bits)
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
        externalNativeBuild {
            cmake { arguments += "-DANDROID_STL=c++_static" }
        }
    }

    // Frontal libretro en C (app/src/main/cpp) : charge les moteurs mGBA, SameBoy et melonDS.
    // Les moteurs eux-mêmes sont téléchargés par scripts/fetch-cores.sh dans src/main/jniLibs.
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
        }
    }

    packaging {
        // Les moteurs sont ouverts avec dlopen : ils doivent exister en vrais fichiers sur le téléphone.
        jniLibs { useLegacyPackaging = true }
    }

    // Clé de signature fixe : chaque APK a la même signature, donc une nouvelle version
    // s'installe par-dessus l'ancienne sans désinstaller (les données restent).
    // Sur GitHub, la clé vient des secrets REBOY_KEYSTORE_B64 et REBOY_KEYSTORE_PASSWORD
    // (voir .github/workflows/build.yml) ; sans elle, Android Studio garde sa clé de test habituelle.
    val keystoreFile = System.getenv("REBOY_KEYSTORE_FILE")?.let { file(it) }?.takeIf { it.exists() }
    val reboyKey = keystoreFile?.let {
        signingConfigs.create("reboy") {
            storeFile = it
            storePassword = System.getenv("REBOY_KEYSTORE_PASSWORD")
            keyAlias = System.getenv("REBOY_KEY_ALIAS") ?: "reboy"
            keyPassword = System.getenv("REBOY_KEYSTORE_PASSWORD")
        }
    }

    buildTypes {
        debug {
            if (reboyKey != null) signingConfig = reboyKey
        }
        release {
            if (reboyKey != null) signingConfig = reboyKey
            isMinifyEnabled = false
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
    buildFeatures {
        compose = true
        buildConfig = true
    }
    androidResources {
        // Génère la liste des langues (FR, EN, ES) pour le choix de langue par appli d'Android 13+
        generateLocaleConfig = true
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.navigation:navigation-compose:2.8.5")
    implementation("androidx.datastore:datastore-preferences:1.1.1")
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation("androidx.work:work-runtime-ktx:2.10.0")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    debugImplementation("androidx.compose.ui:ui-tooling")
}
