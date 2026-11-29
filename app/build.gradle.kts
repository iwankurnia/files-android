import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// Version lives in version.properties; tools/build-apk.sh bumps buildNumber before every build.
val versionPropsFile = rootProject.file("version.properties")
val versionProps = Properties().apply {
    if (versionPropsFile.exists()) versionPropsFile.inputStream().use { load(it) }
}
val buildNumber = (versionProps.getProperty("buildNumber") ?: "1").trim().toInt()
val marketingVersion = (versionProps.getProperty("marketingVersion") ?: "1.0").trim()

android {
    namespace = "com.iwankurnia.files"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.iwankurnia.files"
        // 31: Material You dynamic colour; all-files access and MediaStore trash need 30.
        minSdk = 31
        targetSdk = 37
        versionCode = buildNumber
        versionName = "$marketingVersion.$buildNumber"
    }

    buildTypes {
        release {
            // R8 shrinking: a debug build is debuggable and unshrunk, so Compose runs slowly
            // (cold start ~8-10 s on the emulator) and the APK is ~88 MB. Signed with the same
            // debug key as Gallery and Weather: installs over debug builds, and Gallery's
            // signature permission for the shared vault still matches.
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("debug")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        buildConfig = true
        compose = true
    }
    packaging {
        resources {
            excludes += setOf(
                "META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/*.kotlin_module",
                "META-INF/versions/9/OSGI-INF/MANIFEST.MF", "META-INF/INDEX.LIST", "META-INF/io.netty.versions.properties",
            )
        }
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.fragment)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.navigation.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.biometric)
    implementation(libs.androidx.documentfile)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.ui)
    implementation(libs.media3.datasource)
    implementation(libs.coil.compose)
    implementation(libs.coil.video)
    implementation(libs.commons.compress)
    implementation(libs.xz)
    implementation(libs.junrar)
    implementation(libs.zip4j)
    implementation(libs.smbj)
    implementation(libs.sshj)
    implementation(libs.okhttp)
    implementation(libs.nanohttpd)
    implementation(libs.bouncycastle.prov)
    implementation(libs.bouncycastle.pkix)
    implementation(libs.zxing.core)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.kxml2)
    testImplementation(libs.sshd.core)
    testImplementation(libs.sshd.sftp)
}

/**
 * Increments buildNumber in version.properties. Run it as its own Gradle invocation before
 * assembling: versionCode is read at configuration time. tools/build-apk.sh does both.
 */
tasks.register("bumpBuildNumber") {
    val propsFile = versionPropsFile
    val current = buildNumber
    val marketing = marketingVersion
    doLast {
        val next = current + 1
        propsFile.writeText(
            "# The app's version, the single source of truth.\n" +
                "# marketingVersion: edited by hand when a release earns it.\n" +
                "# buildNumber: bumped on EVERY build by tools/build-apk.sh (via :app:bumpBuildNumber); it is the\n" +
                "#   APK's versionCode, and versionName is \"<marketingVersion>.<buildNumber>\".\n" +
                "marketingVersion=$marketing\n" +
                "buildNumber=$next\n",
        )
        println("build number -> $next (version $marketing.$next)")
    }
}
