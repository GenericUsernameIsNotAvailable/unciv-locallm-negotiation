
import com.unciv.build.AndroidImagePacker
import com.unciv.build.BuildConfig
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Properties

plugins {
    id("com.android.application")
}

android {
    compileSdk = 37
    sourceSets {
        getByName("main").apply {
            manifest.srcFile("AndroidManifest.xml")
            java.directories += "src"
            kotlin.directories += "src"
            aidl.directories += "src"
            res.directories += "res"
            assets.directories += "assets"
            jniLibs.directories += "libs"
        }
    }
    packaging {
        jniLibs {
            // Required so Android extracts libllama_tts.so to nativeLibraryDir with execute permission
            useLegacyPackaging = true
        }
        resources.excludes += "META-INF/robovm/ios/robovm.xml"
        // part of kotlinx-coroutines-android, should not go into the apk
        resources.excludes += "DebugProbesKt.bin"
    }
    defaultConfig {
        namespace = BuildConfig.identifier
        applicationId = BuildConfig.applicationId
        minSdk = 21
        targetSdk = 36
        versionCode = BuildConfig.appCodeNumber
        versionName = BuildConfig.appVersion

        base.archivesName.set(BuildConfig.appName)
    }

    // Had to add this crap for Travis to build, it wanted to sign the app
    // but couldn't create the debug keystore for some reason

    signingConfigs {
        getByName("debug") {
            storeFile = rootProject.file("android/debug.keystore")
            keyAlias = "androiddebugkey"
            keyPassword = "android"
            storePassword = "android"
        }
    }

    buildTypes {
        debug {
            isDebuggable = true
        }
        release {
            // If you make this true you get a version of the game that just flat-out doesn't run
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            isDebuggable = false
        }
    }

    lint {
        disable += "MissingTranslation"   // see res/values/strings.xml
    }
    compileOptions {
        targetCompatibility = JavaVersion.VERSION_1_8
        isCoreLibraryDesugaringEnabled = true
    }
    androidResources {
        // Don't add local save files and fonts to release, obviously
        ignoreAssetsPattern = "!SaveFiles:!fonts:!maps:!music:!mods:!llm-models"
    }
    buildFeatures {
        aidl = true
    }
}

// necessary for Android WorkManager lib, used in MultiplayerTurnCheckWorker
kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_1_8
    }
}

tasks.register("texturePacker") {
    doFirst {
        logger.info("Calling TexturePacker")
        AndroidImagePacker.packImages(projectDir.path)
    }
}

// called every time gradle gets executed, takes the native dependencies of
// the natives configuration, and extracts them to the proper libs/ folders
// so they get packed with the APK.
tasks.register("syncLeaderPortraits") {
    val srcDir = rootProject.file("leader-portraits")
    val dstDir = file("assets/leader-portraits")
    doLast {
        if (dstDir.exists()) {
            dstDir.deleteRecursively()
        }
        if (srcDir.exists() && srcDir.isDirectory) {
            dstDir.mkdirs()
            srcDir.copyRecursively(dstDir, overwrite = true)
            val indexLines = dstDir.walkTopDown()
                .filter { it.isFile && it.extension.lowercase() in setOf("png", "jpg", "jpeg") }
                .map { it.relativeTo(dstDir).invariantSeparatorsPath }
                .sorted()
                .toList()
            File(dstDir, "index.txt").writeText(indexLines.joinToString("\n"), Charsets.UTF_8)
            logger.info("Synced ${indexLines.size} leader portraits into ${dstDir.path}")
        }
        val scenesSrc = rootProject.file("diplomacy-scenes")
        val scenesDst = file("assets/diplomacy-scenes")
        if (scenesDst.exists()) {
            scenesDst.deleteRecursively()
        }
        if (scenesSrc.exists() && scenesSrc.isDirectory) {
            scenesDst.mkdirs()
            scenesSrc.copyRecursively(scenesDst, overwrite = true)
            val sceneIndex = scenesDst.walkTopDown()
                .filter { it.isFile && it.extension.lowercase() in setOf("png", "jpg", "jpeg") }
                .map { it.relativeTo(scenesDst).invariantSeparatorsPath }
                .sorted()
                .toList()
            File(scenesDst, "index.txt").writeText(sceneIndex.joinToString("\n"), Charsets.UTF_8)
            logger.info("Synced ${sceneIndex.size} diplomacy scenes into ${scenesDst.path}")
        }
    }
}

tasks.register("copyAndroidNatives") {
    dependsOn("syncLeaderPortraits")
    val natives: Configuration by configurations

    doFirst {
        val rx = Regex(""".*natives-([^.]+)\.jar$""")
        natives.forEach { jar ->
            if (rx.matches(jar.name)) {
                val outputDir = file(rx.replace(jar.name) { "libs/" + it.groups[1]!!.value })
                outputDir.mkdirs()
                copy {
                    from(zipTree(jar))
                    into(outputDir)
                    include("*.so")
                }
            }
        }
    }
    dependsOn("texturePacker")
}

tasks.whenTaskAdded {
    // See https://github.com/yairm210/Unciv/issues/4842
    if ("package" in name || "assemble" in name || "bundleRelease" in name) {
        dependsOn("copyAndroidNatives")
    }
}

private fun getSdkPath(): String? {
    val localProperties = project.file("../local.properties")
    return if (localProperties.exists()) {
        val properties = Properties()
        localProperties.inputStream().use { properties.load(it) }

        properties.getProperty("sdk.dir") ?: System.getenv("ANDROID_HOME")
    } else {
        System.getenv("ANDROID_HOME")
    }
}

tasks.register<Exec>("run") {
    standardOutput = System.out
    errorOutput = System.err
    isIgnoreExitValue = false

    val path = getSdkPath()
    val adb = "$path/platform-tools/adb"

    commandLine(adb, "shell", "am", "start", "-n", "com.unciv.app/AndroidLauncher")
}

dependencies {
    implementation(libs.android.ktx.core)
    implementation(libs.android.ktx.runtime)
    // Needed to convert e.g. Android 26 API calls to Android 21
    // If you remove this run `./gradlew :android:lintDebug` to ensure everything's okay.
    // If you want to upgrade this, check it's working by building an apk,
    //   or by running `./gradlew :android:assembleRelease` which does that
    coreLibraryDesugaring(libs.android.desugar)
}
