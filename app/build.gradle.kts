plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.kotlin.serialization)
  alias(libs.plugins.google.devtools.ksp)
  alias(libs.plugins.secrets)
}

android {
  namespace = "com.laughing.musicplayer"
  compileSdk { version = release(36) { minorApiLevel = 1 } }

  defaultConfig {
    applicationId = "com.laughing.musicplayer"
    minSdk = 24
    targetSdk = 36
    versionCode = 1
    versionName = "1.0.0"

    ndk {
      abiFilters += "arm64-v8a"
    }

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

  val verifyR8 = providers.gradleProperty("verifyR8").map { it.toBoolean() }.orElse(false).get()
  val verifyShrinkResources = providers.gradleProperty("verifyShrinkResources").map { it.toBoolean() }.orElse(false).get()

  buildTypes {
    release {
      isCrunchPngs = false
      // Default production stays false; opt-in via -PverifyR8=true / -PverifyShrinkResources=true only.
      isMinifyEnabled = verifyR8
      isShrinkResources = verifyR8 && verifyShrinkResources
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
    isCoreLibraryDesugaringEnabled = true
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }
  buildFeatures {
    compose = true
    buildConfig = true
  }
  testOptions { unitTests { isIncludeAndroidResources = true } }
  dependenciesInfo {
    includeInApk = false
    includeInBundle = true
  }
}

abstract class BuildRustCoreArm64Task : DefaultTask() {
  @get:InputDirectory
  @get:PathSensitive(PathSensitivity.RELATIVE)
  abstract val rustSrcDir: DirectoryProperty

  @get:InputFile
  @get:PathSensitive(PathSensitivity.RELATIVE)
  abstract val cargoToml: RegularFileProperty

  @get:Internal
  abstract val rustProjectDir: DirectoryProperty

  @get:Input
  abstract val requireNative: Property<Boolean>

  @get:OutputDirectory
  abstract val outputJniDir: DirectoryProperty

  @get:javax.inject.Inject
  abstract val execOperations: ExecOperations

  @TaskAction
  fun runBuild() {
    val outDir = outputJniDir.get().asFile
    outDir.mkdirs()

    val cargoHomeBin = File(System.getProperty("user.home"), ".cargo/bin")
    val pathDirs = (System.getenv("PATH")?.split(File.pathSeparator) ?: emptyList()) +
      listOf(cargoHomeBin.absolutePath)
    val cargoExe = pathDirs
      .map { File(it, "cargo") }
      .firstOrNull { it.isFile && it.canExecute() }

    val sdkRoot = System.getenv("ANDROID_SDK_ROOT")
      ?: System.getenv("ANDROID_HOME")
      ?: "/opt/android/sdk"
    val ndkDir = sequenceOf(
      System.getenv("ANDROID_NDK_HOME"),
      System.getenv("ANDROID_NDK_ROOT")
    )
      .filterNotNull()
      .map { File(it) }
      .firstOrNull { it.isDirectory }
      ?: File(sdkRoot, "ndk").listFiles()?.filter { it.isDirectory }?.maxByOrNull { it.name }

    if (cargoExe == null || ndkDir == null) {
      val msg = "[RustCore] Rust/NDK toolchain unavailable (cargo=${cargoExe != null}, ndk=${ndkDir != null}); skipping native build (Kotlin runtime fallback active)."
      if (requireNative.get()) {
        throw GradleException(msg)
      }
      logger.lifecycle(msg)
      return
    }

    val ndkCheck = execOperations.exec {
      workingDir = rustProjectDir.get().asFile
      isIgnoreExitValue = true
      executable = cargoExe.absolutePath
      args("ndk", "--version")
      environment("PATH", pathDirs.joinToString(File.pathSeparator))
    }
    if (ndkCheck.exitValue != 0) {
      val msg = "[RustCore] cargo-ndk subcommand not installed; skipping native build (Kotlin runtime fallback active)."
      if (requireNative.get()) {
        throw GradleException(msg)
      }
      logger.lifecycle(msg)
      return
    }

    val cargoArgs = mutableListOf(
      "ndk",
      "-t", "arm64-v8a",
      "-p", "24",
      "-o", outDir.absolutePath,
      "build", "--release"
    )
    if (File(rustProjectDir.get().asFile, "Cargo.lock").isFile) {
      cargoArgs += "--locked"
    }

    execOperations.exec {
      workingDir = rustProjectDir.get().asFile
      executable = cargoExe.absolutePath
      args(cargoArgs)
      environment("ANDROID_NDK_HOME", ndkDir.absolutePath)
      environment("PATH", pathDirs.joinToString(File.pathSeparator))
    }
  }
}

val buildRustCoreArm64 = tasks.register<BuildRustCoreArm64Task>("buildRustCoreArm64") {
  val rootRustDir = rootProject.layout.projectDirectory.dir("rust-core")
  rustProjectDir.set(rootRustDir)
  rustSrcDir.set(rootRustDir.dir("src"))
  cargoToml.set(rootRustDir.file("Cargo.toml"))
  requireNative.set(providers.gradleProperty("requireRustNative").map { it.toBoolean() }.orElse(false))
  outputJniDir.set(layout.buildDirectory.dir("generated/rustJniLibs"))
}

androidComponents {
  onVariants { variant ->
    variant.sources.jniLibs?.addGeneratedSourceDirectory(
      buildRustCoreArm64,
      BuildRustCoreArm64Task::outputJniDir
    )
  }
}

// Configure the Secrets Gradle Plugin to use .env and .env.example files
// to match the convention used in Web projects.
secrets {
  propertiesFileName = ".env"
  defaultPropertiesFileName = ".env.example"
}

// Some unused dependencies are commented out below instead of being removed.
// This makes it easy to add them back in the future if needed.
dependencies {
  coreLibraryDesugaring(libs.desugar.jdk.libs.nio)
  implementation(platform(libs.androidx.compose.bom))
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
  implementation(libs.androidx.glance.appwidget)
  implementation(libs.androidx.glance.material3)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.androidx.navigation.compose)
  implementation(libs.androidx.palette.ktx)
  implementation(libs.androidx.profileinstaller)
  implementation(libs.androidx.room.ktx)
  implementation(libs.androidx.room.runtime)
  implementation(libs.androidx.work.runtime.ktx)
  implementation(libs.coil.compose)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.coroutines.core)
  implementation(libs.kotlinx.serialization.json)
  implementation(libs.androidx.media3.exoplayer)
  implementation(libs.androidx.media3.session)
  implementation(libs.androidx.media3.ui)
  implementation(libs.androidx.media3.datasource)
  implementation(libs.androidx.media3.datasource.okhttp)
  implementation(libs.androidx.media3.extractor)
  implementation(libs.androidx.media3.cast)
  implementation(libs.androidx.mediarouter)
  implementation(libs.newpipe.extractor)
  implementation(libs.okhttp)
  implementation(libs.tdlib.android)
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
}
