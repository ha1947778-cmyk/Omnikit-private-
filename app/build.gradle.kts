import com.google.gms.googleservices.GoogleServicesPlugin.MissingGoogleServicesStrategy

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.google.devtools.ksp)
  alias(libs.plugins.secrets)
  alias(libs.plugins.google.services)
}

android {
  namespace = "com.example"
  compileSdk = 36

  defaultConfig {
    val propVersionCode = (project.findProperty("OMNIKIT_VERSION_CODE") as? String)?.trim()?.toIntOrNull()?.takeIf { it > 0 }
      ?: System.getenv("OMNIKIT_VERSION_CODE")?.trim()?.toIntOrNull()?.takeIf { it > 0 }
      ?: 11
    val propVersionName = (project.findProperty("OMNIKIT_VERSION_NAME") as? String)?.trim()?.takeIf { it.isNotEmpty() }
      ?: System.getenv("OMNIKIT_VERSION_NAME")?.trim()?.takeIf { it.isNotEmpty() }
      ?: "1.0.5"
    val manifestUrl = (project.findProperty("OMNIKIT_UPDATE_MANIFEST_URL") as? String)?.trim()
      ?: System.getenv("OMNIKIT_UPDATE_MANIFEST_URL")?.trim()
      ?: ""

    applicationId = "com.aistudio.omnikit.vqmzrt"
    minSdk = 26
    targetSdk = 36
    versionCode = propVersionCode
    versionName = propVersionName
    buildConfigField(
      "String",
      "OMNIKIT_UPDATE_MANIFEST_URL",
      "\"${manifestUrl.replace("\\", "\\\\").replace("\"", "\\\"")}\""
    )

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
  }

  // Do not remove or modify these signingConfigs. They are necessary for building, installing,
  // and updating Android apps in AI Studio.
  signingConfigs {
    create("release") {
      val keystorePath = System.getenv("KEYSTORE_PATH") ?: "${rootDir}/my-upload-key.jks"
      storeFile = file(keystorePath)
      storePassword = System.getenv("STORE_PASSWORD")
      keyAlias = "upload"
      keyPassword = System.getenv("KEY_PASSWORD")
    }
    create("debugConfig") {
      storeFile = file("${rootDir}/debug.keystore")
      storePassword = "android"
      keyAlias = "androiddebugkey"
      keyPassword = "android"
    }
  }

  buildTypes {
    release {
      isCrunchPngs = false
      isMinifyEnabled = false
      vcsInfo {
        include = false
      }
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      // Do not remove or modify this signingConfig assignment. It is necessary for Android apps in
      // AI Studio.
      signingConfig = signingConfigs.getByName("release")
    }
    debug {
      // Do not remove or modify this signingConfig assignment. It is necessary for Android apps in
      // AI Studio.
      signingConfig = signingConfigs.getByName("debugConfig")
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }
  buildFeatures {
    compose = true
    buildConfig = true
  }
  testOptions {
    unitTests {
      isIncludeAndroidResources = true
      all {
        val candidateDirs = listOf(
          file("/home/appuser/.m2/repository/org/robolectric/android-all-instrumented/16-robolectric-13921718-i7"),
          file("${System.getProperty("user.home")}/.m2/repository/org/robolectric/android-all-instrumented/16-robolectric-13921718-i7")
        )
        val cachedRobolectricDir = candidateDirs.firstOrNull {
          file("${it.absolutePath}/android-all-instrumented-16-robolectric-13921718-i7.jar").exists()
        }
        if (cachedRobolectricDir != null) {
          it.systemProperty("robolectric.offline", "true")
          it.systemProperty("robolectric.dependency.dir", cachedRobolectricDir.absolutePath)
        }
      }
    }
  }
  dependenciesInfo {
    includeInApk = false
    includeInBundle = true
  }
  val enableAbiSplits = (project.findProperty("OMNIKIT_ENABLE_ABI_SPLITS") as? String)?.equals("true", ignoreCase = true) == true ||
    System.getenv("OMNIKIT_ENABLE_ABI_SPLITS")?.equals("true", ignoreCase = true) == true
  splits {
    abi {
      isEnable = enableAbiSplits
      reset()
      include("arm64-v8a", "armeabi-v7a")
      isUniversalApk = true
    }
  }
  packaging {
    jniLibs {
      // Required by io.github.junkfood02.youtubedl-android so libpython/libffmpeg/libaria2c extract and execute cleanly.
      useLegacyPackaging = true
    }
    resources {
      excludes += listOf(
        "META-INF/*.version",
        "META-INF/LICENSE*",
        "META-INF/NOTICE*",
        "META-INF/AL2.0",
        "META-INF/LGPL2.1",
        "META-INF/androidx/**",
        "META-INF/version-control-info.textproto",
        "META-INF/com/android/build/gradle/app-metadata.properties"
      )
    }
  }
}

val releaseSdkDirProvider = androidComponents.sdkComponents.sdkDirectory
val releaseApkPath = layout.buildDirectory.file("outputs/apk/release/app-release.apk")
val rootProjectDir = rootDir
val defaultReleaseKeystorePath = "${rootDir}/my-upload-key.jks"
val envReleaseKeystorePath = providers.environmentVariable("KEYSTORE_PATH")
val envReleaseStorePass = providers.environmentVariable("STORE_PASSWORD")
val envReleaseKeyPass = providers.environmentVariable("KEY_PASSWORD")
val envSkipGradleResign = providers.environmentVariable("OMNIKIT_SKIP_GRADLE_RESIGN")

tasks.matching { it.name == "assembleRelease" }.configureEach {
  val apkProvider = releaseApkPath
  val sdkDirProvider = releaseSdkDirProvider
  val projectRootDir = rootProjectDir
  val fallbackKs = defaultReleaseKeystorePath
  val ksProvider = envReleaseKeystorePath
  val storePassProvider = envReleaseStorePass
  val keyPassProvider = envReleaseKeyPass
  val skipGradleResignProvider = envSkipGradleResign

  doLast {
    if (skipGradleResignProvider.orNull == "true") {
      return@doLast
    }
    val apkFile = apkProvider.get().asFile
    val ksPath = ksProvider.orNull?.takeIf { it.isNotBlank() } ?: fallbackKs
    val rawKsFile = File(ksPath)
    val ksFile = if (rawKsFile.isAbsolute) rawKsFile else File(projectRootDir, ksPath)
    val storePass = storePassProvider.orNull.orEmpty()
    val keyPass = keyPassProvider.orNull.orEmpty()
    if (!apkFile.exists() || !ksFile.exists() || storePass.isBlank() || keyPass.isBlank()) {
      return@doLast
    }

    val sdkDir = sdkDirProvider.orNull?.asFile
      ?: (System.getenv("ANDROID_SDK_ROOT") ?: System.getenv("ANDROID_HOME"))?.let { File(it) }
      ?: error("Android SDK directory not found")
    val buildToolsRoot = File(sdkDir, "build-tools")
    val latestBuildTools = buildToolsRoot.listFiles()
      ?.filter { it.isDirectory }
      ?.maxWithOrNull(compareBy { dir ->
        val parts = dir.name.split('.').map { it.toIntOrNull() ?: 0 }
        (parts.getOrElse(0) { 0 } * 1_000_000L) +
          (parts.getOrElse(1) { 0 } * 1_000L) +
          parts.getOrElse(2) { 0 }
      })
      ?: error("No Android build-tools directory found under $buildToolsRoot")
    val zipalignBin = File(latestBuildTools, "zipalign")
    val apksignerBin = File(latestBuildTools, "apksigner")
    if (!zipalignBin.exists() || !apksignerBin.exists()) {
      error("zipalign or apksigner not found in $latestBuildTools")
    }

    val alignedTmp = File(apkFile.parentFile, "app-release-aligned-tmp.apk")
    val signedTmp = File(apkFile.parentFile, "app-release-signed-tmp.apk")
    alignedTmp.delete()
    signedTmp.delete()

    fun runTool(vararg args: String, extraEnv: Map<String, String> = emptyMap()) {
      val pb = ProcessBuilder(*args)
        .redirectErrorStream(true)
      if (extraEnv.isNotEmpty()) {
        pb.environment().putAll(extraEnv)
      }
      val proc = pb.start()
      val out = proc.inputStream.bufferedReader().readText()
      val exit = proc.waitFor()
      if (exit != 0) {
        error("Command failed ($exit): ${args.joinToString(" ")}\n$out")
      }
    }

    runTool(
      zipalignBin.absolutePath,
      "-P", "16", "-f", "4",
      apkFile.absolutePath,
      alignedTmp.absolutePath
    )
    runTool(
      apksignerBin.absolutePath,
      "sign",
      "--ks", ksFile.absolutePath,
      "--ks-key-alias", "upload",
      "--ks-pass", "env:OMNIKIT_KS_PASS",
      "--key-pass", "env:OMNIKIT_KEY_PASS",
      "--v1-signing-enabled", "true",
      "--v2-signing-enabled", "true",
      "--v3-signing-enabled", "true",
      "--v4-signing-enabled", "false",
      "--out", signedTmp.absolutePath,
      alignedTmp.absolutePath,
      extraEnv = mapOf(
        "OMNIKIT_KS_PASS" to storePass,
        "OMNIKIT_KEY_PASS" to keyPass
      )
    )
    runTool(
      apksignerBin.absolutePath,
      "verify",
      "--min-sdk-version", "21",
      signedTmp.absolutePath
    )
    runTool(
      zipalignBin.absolutePath,
      "-c", "-P", "16", "4",
      signedTmp.absolutePath
    )

    apkFile.delete()
    if (!signedTmp.renameTo(apkFile)) {
      signedTmp.copyTo(apkFile, overwrite = true)
      signedTmp.delete()
    }
    File("${signedTmp.absolutePath}.idsig").delete()
    alignedTmp.delete()
  }
}

// Configure the Secrets Gradle Plugin to use .env and .env.example files
// to match the convention used in Web projects.
secrets {
  propertiesFileName = ".env"
  defaultPropertiesFileName = ".env.example"
  ignoreList.add("FIREBASE_APPCHECK_DEBUG_TOKEN")
}

googleServices { missingGoogleServicesStrategy = MissingGoogleServicesStrategy.WARN }

// Some unused dependencies are commented out below instead of being removed.
// This makes it easy to add them back in the future if needed.
dependencies {
  implementation(platform(libs.androidx.compose.bom))
  implementation(platform(libs.firebase.bom))
  // implementation(libs.accompanist.permissions)
  implementation(libs.androidx.activity.compose)
  // implementation(libs.androidx.camera.camera2)
  // implementation(libs.androidx.camera.core)
  // implementation(libs.androidx.camera.lifecycle)
  // implementation(libs.androidx.camera.view)
  implementation(libs.androidx.compose.material.icons.core)
  implementation(libs.androidx.compose.material.icons.extended)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.graphics)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.datastore.preferences)
  // implementation(libs.androidx.exifinterface)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  // implementation(libs.androidx.media3.common)
  // implementation(libs.androidx.media3.exoplayer)
  // implementation(libs.androidx.media3.transformer)
  implementation(libs.androidx.navigation.compose)
  implementation(libs.androidx.room.ktx)
  implementation(libs.androidx.room.runtime)
  implementation(libs.androidx.work.runtime.ktx)
  implementation(libs.coil.compose)
  implementation(libs.converter.moshi)
  // implementation(libs.firebase.ai)
  implementation(libs.firebase.firestore)
  // implementation(libs.firebase.auth)
  // implementation(libs.androidx.credentials)
  // implementation(libs.androidx.credentials.play.services)
  // implementation(libs.googleid)
  implementation(libs.firebase.appcheck.recaptcha)
  implementation(libs.firebase.appcheck.debug)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.coroutines.core)
  implementation(libs.logging.interceptor)
  implementation(libs.moshi.kotlin)
  implementation(libs.okhttp)
  implementation(libs.retrofit)
  implementation(libs.youtubedl.library)
  implementation(libs.youtubedl.ffmpeg)
  implementation(libs.youtubedl.aria2c)
  // implementation(libs.zxing.core)
  testImplementation(libs.androidx.compose.ui.test.junit4)
  testImplementation(libs.androidx.core)
  testImplementation(libs.androidx.junit)
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.robolectric)
  androidTestImplementation(platform(libs.androidx.compose.bom))
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  androidTestImplementation(libs.androidx.espresso.core)
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.androidx.runner)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
  debugImplementation(libs.androidx.compose.ui.tooling)
  "ksp"(libs.androidx.room.compiler)
  "ksp"(libs.moshi.kotlin.codegen)
}
