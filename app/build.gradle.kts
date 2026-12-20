plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("org.jetbrains.kotlin.kapt")
}

// Single source of truth for the version: gradle.properties `replaybox.version`
// (semver X.Y.Z, tagged vX.Y.Z by scripts/release.ps1). versionCode is derived
// so it always grows with the semver: X*10000 + Y*100 + Z.
val replayboxVersionName: String = providers.gradleProperty("replaybox.version").get()
val replayboxVersionCode: Int = replayboxVersionName.split(".").let { parts ->
    require(parts.size == 3 && parts.all { p -> p.toIntOrNull()?.let { it in 0..99 } == true }) {
        "replaybox.version must be X.Y.Z with each part in 0..99, got $replayboxVersionName"
    }
    parts[0].toInt() * 10000 + parts[1].toInt() * 100 + parts[2].toInt()
}

// Nightly health-check (SPEC §CI): real network, so its sources
// (src/healthCheck) are compiled and run only with -PhealthCheck, never as
// part of the unit test suite (AGENTS.md: zero network in unit tests).
val healthCheck: Boolean = providers.gradleProperty("healthCheck").isPresent

// Package of the build (SPEC « Transfert local »): io.github.ouro84.replaybox from 1.1.2 on.
// -Preplaybox.applicationId=com.replaybox still builds the old package, frozen at 1.1.1 on devices,
// with the handoff export side: for an emergency patch of the old app only. The namespace (R,
// BuildConfig, code) stays com.replaybox either way.
val legacyApplicationId = "com.replaybox"
val newApplicationId = "io.github.ouro84.replaybox"
val replayboxApplicationId: String = providers.gradleProperty("replaybox.applicationId").orNull ?: newApplicationId
require(replayboxApplicationId == newApplicationId || replayboxApplicationId == legacyApplicationId) {
    "replaybox.applicationId must be $newApplicationId (default) or $legacyApplicationId, got $replayboxApplicationId"
}

android {
    namespace = "com.replaybox"
    compileSdk = 33

    defaultConfig {
        applicationId = replayboxApplicationId
        minSdk = 26
        targetSdk = 34
        versionCode = replayboxVersionCode
        versionName = replayboxVersionName
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Signed by the debug keystore of the machine (~/.android/debug.keystore),
            // then re-signed with the release key and its rotation lineage when the
            // signing kit is configured (see "Release signing" below).
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }
    kotlinOptions {
        jvmTarget = "1.8"
    }
    buildFeatures {
        compose = true
    }
    composeOptions {
        kotlinCompilerExtensionVersion = "1.4.3"
    }
    packagingOptions {
        resources.excludes.add("META-INF/{AL2.0,LGPL2.1}")
    }
    if (healthCheck) {
        sourceSets.getByName("test").java.srcDir("src/healthCheck/java")
    }
    // MigrationTestHelper reads the exported schemas from the assets. Robolectric unit tests only
    // see the tested variant's merged assets (AGP 7.4 merges no test assets), so the schemas ride
    // in the debug variant (a few kB of JSON); release stays without them.
    sourceSets.getByName("debug").assets.srcDir("$projectDir/schemas")
    // The handoff's export side (permission + provider) exists only in the com.replaybox build: only
    // the package that holds the data defines the signature permission, so its certificate is the
    // one a caller must match, and the new package claims no authority of its own.
    if (replayboxApplicationId == legacyApplicationId) {
        listOf("debug", "release").forEach { sourceSets.getByName(it).manifest.srcFile("src/handoffExport/AndroidManifest.xml") }
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

// The local handoff's manifest split, checked on every build of both packages: com.replaybox's
// merged manifest declares the signature permission and the provider behind it; the new package's
// declares neither (it only asks the permission). Both name their update FileProvider
// `<applicationId>.updates`, as UpdateInstaller.authority does.
androidComponents {
    onVariants { variant ->
        val manifest = variant.artifacts.get(com.android.build.api.artifact.SingleArtifact.MERGED_MANIFEST)
        val exportsHandoff = replayboxApplicationId == legacyApplicationId
        val updatesAuthority = "$replayboxApplicationId.updates"
        val check = tasks.register("check${variant.name.capitalize()}HandoffManifest") {
            inputs.file(manifest)
            doLast {
                val text = manifest.get().asFile.readText()
                val permission = Regex("""<permission\s[^>]*android:name="com\.replaybox\.permission\.HANDOFF"[^>]*>""").find(text)?.value
                val provider = text.contains("""android:authorities="com.replaybox.handoff"""")
                if (exportsHandoff) {
                    check(permission != null && permission.contains("""android:protectionLevel="signature"""")) { "com.replaybox must define HANDOFF with protectionLevel signature" }
                    check(provider) { "com.replaybox must declare the handoff provider" }
                } else {
                    check(permission == null) { "the new package must not define HANDOFF" }
                    check(!provider) { "the new package must not declare the handoff provider" }
                    check(text.contains("""<uses-permission android:name="com.replaybox.permission.HANDOFF"""")) { "the new package must ask HANDOFF" }
                }
                check(text.contains("""android:authorities="$updatesAuthority"""")) { "the update FileProvider must be $updatesAuthority" }
            }
        }
        val assemble = "assemble${variant.name.capitalize()}"
        tasks.matching { it.name == assemble }.configureEach { dependsOn(check) }
    }
}

// Room schema history (app/schemas), committed: MigrationTestHelper checks each migration against it.
kapt {
    arguments {
        arg("room.schemaLocation", "$projectDir/schemas")
    }
}

// Release signing (SPEC "Releases"). The kit lives outside the repo, in
// %USERPROFILE%\.replaybox\signing\ (created by scripts/create-signing-key.ps1),
// and is described by the replaybox.signing.* properties of
// %USERPROFILE%\.gradle\gradle.properties. When it is configured, the debug and
// release APKs are re-signed by apksigner: v2 by the legacy debug key (devices on
// API 26-27 and every build installed before the rotation), v3 by the release key
// for API 28+, linked by the lineage so installed builds update in place. Without
// the kit (CI, fresh clones) the APKs keep the plain debug signature.
// -Preplaybox.signing.required (scripts/release.ps1) turns a missing kit into an error.
val signingKitProperties = listOf("legacyKeystore", "legacyPassword", "releaseKeystore", "releasePassword", "lineage")
val signingKit: Map<String, String> = signingKitProperties
    .mapNotNull { name -> providers.gradleProperty("replaybox.signing.$name").orNull?.let { name to it } }
    .toMap()
if (signingKit.isNotEmpty() && signingKit.size < signingKitProperties.size) {
    val missing = (signingKitProperties - signingKit.keys).joinToString { "replaybox.signing.$it" }
    throw GradleException("Incomplete signing kit, missing: $missing")
}
if (signingKit.isEmpty() && providers.gradleProperty("replaybox.signing.required").isPresent) {
    throw GradleException(
        "Signing kit not configured (replaybox.signing.* properties absent): a public release is never " +
            "signed with the debug key. Run scripts/create-signing-key.ps1 first."
    )
}

if (signingKit.isNotEmpty()) {
    // Build-tools 33's apksigner defaults the rotation to API 33 (v3.1): pin it to 28 so
    // API 28-32 devices (the API 30 box) move to the release key too.
    val apksignerJar = android.sdkDirectory.resolve("build-tools/33.0.0/lib/apksigner.jar")
    val legacyKeystore = file(signingKit.getValue("legacyKeystore"))
    val releaseKeystore = file(signingKit.getValue("releaseKeystore"))
    val lineage = file(signingKit.getValue("lineage"))
    val minSdk = android.defaultConfig.minSdk.toString()
    listOf(apksignerJar, legacyKeystore, releaseKeystore, lineage).forEach {
        if (!it.isFile) throw GradleException("Signing kit file not found: $it")
    }

    tasks.withType<com.android.build.gradle.tasks.PackageAndroidArtifact>()
        .matching { it.name == "packageDebug" || it.name == "packageRelease" }
        .configureEach {
            // Kit files only: passwords never enter task inputs nor the build cache key.
            inputs.files(legacyKeystore, releaseKeystore, lineage).withPropertyName("signingKit")
            doLast {
                outputDirectory.get().asFile.listFiles { f -> f.extension == "apk" }.orEmpty().forEach { apk ->
                    val signed = File(temporaryDir, apk.name)
                    project.javaexec {
                        classpath(apksignerJar)
                        mainClass.set("com.android.apksigner.ApkSignerTool")
                        // Passwords reach apksigner through its environment, never its command line.
                        environment("REPLAYBOX_LEGACY_PASSWORD", signingKit.getValue("legacyPassword"))
                        environment("REPLAYBOX_RELEASE_PASSWORD", signingKit.getValue("releasePassword"))
                        args(
                            "sign",
                            "--ks", legacyKeystore, "--ks-key-alias", "androiddebugkey",
                            "--ks-pass", "env:REPLAYBOX_LEGACY_PASSWORD",
                            "--next-signer",
                            "--ks", releaseKeystore, "--ks-key-alias", "replaybox",
                            "--ks-pass", "env:REPLAYBOX_RELEASE_PASSWORD",
                            "--lineage", lineage,
                            "--min-sdk-version", minSdk,
                            "--rotation-min-sdk-version", "28",
                            "--v4-signing-enabled", "false",
                            "--out", signed, apk,
                        )
                    }
                    signed.copyTo(apk, overwrite = true)
                    signed.delete()
                    logger.lifecycle("Re-signed ${apk.name} with the release key and its lineage")
                }
            }
        }
}

tasks.withType<Test>().configureEach {
    if (healthCheck) {
        filter.includeTestsMatching("com.replaybox.healthcheck.*")
        // Real network: never up-to-date, never served from the build cache.
        outputs.upToDateWhen { false }
        outputs.cacheIf { false }
        systemProperty("healthcheck.out", layout.buildDirectory.dir("healthcheck").get().asFile.path)
        testLogging {
            events("passed", "failed")
            showStandardStreams = true
        }
    } else {
        // Classes compiled by an earlier -PhealthCheck run can linger in the
        // test output dir: never let the unit suite execute them.
        filter.excludeTestsMatching("com.replaybox.healthcheck.*")
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.10.1")
    implementation("androidx.activity:activity-compose:1.7.2")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.6.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.6.1")

    implementation(platform("androidx.compose:compose-bom:2023.03.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.tv:tv-foundation:1.0.0-alpha07")
    implementation("androidx.tv:tv-material:1.0.0-alpha07")

    implementation("io.coil-kt:coil-compose:2.3.0")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.6.4")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.5.0")
    implementation("com.squareup.okhttp3:okhttp:4.10.0")

    implementation("androidx.media3:media3-exoplayer:1.1.1")
    implementation("androidx.media3:media3-exoplayer-dash:1.1.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.1.1")
    implementation("androidx.media3:media3-ui:1.1.1")
    implementation("androidx.media3:media3-session:1.1.1")

    implementation("androidx.room:room-runtime:2.5.1")
    implementation("androidx.room:room-ktx:2.5.1")
    kapt("androidx.room:room-compiler:2.5.1")

    implementation("androidx.security:security-crypto:1.1.0-alpha06")

    // Google sign-in of the Synchro (AuthorizationClient, box and phone): 20.7.0 is the first release with it and the
    // last whose dependencies fit compileSdk 33 / Kotlin 1.8.10 / coroutines 1.6.4 (21.6.0+
    // pull coroutines 1.8.0). SPEC « Google (Synchro) ».
    implementation("com.google.android.gms:play-services-auth:20.7.0")
    // play-services pulls androidx.fragment 1.0.0, which predates the Activity Result API that
    // MainActivity's account picker launcher relies on (lint InvalidFragmentVersionForActivityResult,
    // fatal in release). 1.5.7 is the last release that builds with compileSdk 33.
    implementation("androidx.fragment:fragment:1.5.7")

    testImplementation("junit:junit:4.13.2")
    testImplementation("com.google.truth:truth:1.1.3")
    // GitHubUpdateSource against a local server (loopback only: no network leaves the machine).
    testImplementation("com.squareup.okhttp3:mockwebserver:4.10.0")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.6.4")
    // Room migrations and SharedPreferences under Robolectric (SDK 33, robolectric.properties).
    testImplementation("org.robolectric:robolectric:4.10.3")
    testImplementation("androidx.room:room-testing:2.5.1")
    testImplementation("androidx.test:core-ktx:1.5.0")
    testImplementation("androidx.test.ext:junit-ktx:1.1.5")
}
