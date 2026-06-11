plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace  = "com.example.simpleyolo"
    compileSdk {
        version = release(36) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId         = "com.example.simpleyolo"
        minSdk                = 24
        targetSdk             = 34
        versionCode           = 1
        versionName           = "1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    // AndroidX
    implementation(libs.core.ktx)
    implementation(libs.appcompat)
    implementation(libs.material)
    implementation(libs.activity)

    // CameraX : preview live + analyse frame par frame
    implementation(libs.camera.core)
    implementation(libs.camera.camera2)
    implementation(libs.camera.lifecycle)
    implementation(libs.camera.view)

    // Media3 / ExoPlayer : lecture flux RTSP jumelles
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.exoplayer.rtsp)

    // TFLite : on exclut le module tensorflow-lite-api de la résolution Maven
    // car il a le même namespace AGP (org.tensorflow.lite) que tensorflow-lite → conflit AGP 9.x.
    // On le remplace par un AAR local identique mais avec un namespace patché
    // (org.tensorflow.lite.api) dans son AndroidManifest.xml.
    // Les classes (InterpreterApi, Tensor…) restent disponibles à la compilation ET au runtime.
    implementation("org.tensorflow:tensorflow-lite:2.9.0") {
        exclude(group = "org.tensorflow", module = "tensorflow-lite-api")
    }
    implementation(files("libs/tensorflow-lite-api-patched.aar"))

    // Tests
    testImplementation(libs.junit)
    androidTestImplementation(libs.junit.ext)
    androidTestImplementation(libs.espresso)
}
