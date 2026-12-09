import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeSimulatorTest

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.androidMultiplatformLibrary)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
    alias(libs.plugins.kotlinSerialization)
}

kotlin {
    applyDefaultHierarchyTemplate()

    listOf(
        iosArm64(),
        iosSimulatorArm64()
    ).forEach { iosTarget ->
        iosTarget.binaries.framework {
            baseName = "Shared"
            isStatic = true
        }
        // Inline Objective-C shim over Network.framework (no library); see the .def for why.
        iosTarget.compilations.getByName("main").cinterops.create("nwshim") {
            definitionFile.set(file("src/nativeInterop/cinterop/nwshim.def"))
        }
    }
    // The simulator only grants Keychain access to a test binary that embeds a
    // keychain-access-groups entitlement (__TEXT,__entitlements, as Xcode does for simulator
    // builds) AND carries a real ad-hoc signature (the linker's signature is not enough).
    // Without these, Keychain calls fail with -34018 / -25291.
    iosSimulatorArm64().binaries.getTest("debug").apply {
        val entitlements = file("iosTest.entitlements")
        linkerOpts("-sectcreate", "__TEXT", "__entitlements", entitlements.absolutePath)
        linkTaskProvider.configure {
            inputs.file(entitlements)
            val binary = outputFile
            doLast {
                val process = ProcessBuilder("codesign", "--force", "--sign", "-", binary.get().absolutePath)
                    .redirectErrorStream(true)
                    .start()
                val output = process.inputStream.bufferedReader().readText()
                check(process.waitFor() == 0) { "codesign failed for ${binary.get()}: $output" }
            }
        }
    }
    // `simctl spawn --standalone` (the default) gives the process no Keychain (-25291), so spawn
    // into the regular simulator instance instead, booting it first if needed.
    tasks.withType<KotlinNativeSimulatorTest>().configureEach {
        standalone.set(false)
        // Keychain tests fail when the Keychain is unavailable unless this opt-out is set; simctl
        // only forwards SIMCTL_CHILD_-prefixed variables to the test process. Tracked, so a run with
        // the opt-out is never reused (up-to-date / build cache) for a run without it.
        System.getenv("MERSAL_ALLOW_KEYCHAIN_SKIP")?.let {
            environment("SIMCTL_CHILD_MERSAL_ALLOW_KEYCHAIN_SKIP", it, tracked = true)
        }
        // Enables the iOS half of the iOS ⇄ JVM interop check (scripts/ios-jvm-interop.sh).
        System.getenv("MERSAL_INTEROP_DIR")?.let {
            environment("SIMCTL_CHILD_MERSAL_INTEROP_DIR", it, tracked = true)
        }
        val simulator = device
        doFirst {
            val process = ProcessBuilder("xcrun", "simctl", "bootstatus", simulator.get(), "-b")
                .redirectErrorStream(true)
                .start()
            val output = process.inputStream.bufferedReader().readText()
            check(process.waitFor() == 0) { "Could not boot simulator ${simulator.get()}: $output" }
        }
    }
    jvm()
    android {
        namespace = "com.aslan.mersal.shared"
        compileSdk {
            version = release(libs.versions.android.compileSdk.get().toInt()) {
                minorApiLevel = libs.versions.android.compileSdkMinor.get().toInt()
            }
        }
        minSdk = libs.versions.android.minSdk.get().toInt()
        compilerOptions {
            jvmTarget = JvmTarget.JVM_11
        }
        androidResources {
            enable = true
        }
        withHostTest {
            isIncludeAndroidResources = true
        }
        withDeviceTestBuilder {
            sourceSetTreeName = "test"
        }.configure {
            instrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        }
    }
    sourceSets {
        androidMain.dependencies {
            implementation(libs.compose.uiToolingPreview)
            implementation(libs.compose.uiTooling)
        }
        commonMain.dependencies {
            implementation(libs.compose.runtime)
            implementation(libs.compose.foundation)
            implementation(libs.compose.material3)
            implementation(libs.compose.ui)
            implementation(libs.compose.components.resources)
            implementation(libs.compose.uiToolingPreview)
            implementation(libs.androidx.lifecycle.viewmodelCompose)
            implementation(libs.androidx.lifecycle.runtimeCompose)
            implementation(libs.kotlinx.coroutinesCore)
            implementation(libs.kotlinx.serializationJson)
            implementation(libs.kotlinx.io.core)
            implementation(libs.kotlincrypto.sha2)
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.kotlinx.coroutinesTest)
        }
        jvmMain.dependencies {
            implementation(libs.jmdns)
        }
        val jvmSharedMain by creating {
            dependsOn(commonMain.get())
            dependencies {
                implementation(libs.bouncycastle.bcpkix)
                implementation(libs.bouncycastle.bcprov)
            }
        }
        jvmMain.get().dependsOn(jvmSharedMain)
        androidMain.get().dependsOn(jvmSharedMain)
        getByName("androidDeviceTest").dependencies {
            implementation(libs.androidx.testRunner)
        }
    }
}

// Enables the JVM half of the iOS ⇄ JVM interop check (scripts/ios-jvm-interop.sh); such a run is never up to date.
tasks.named<Test>("jvmTest") {
    System.getenv("MERSAL_INTEROP_DIR")?.let { dir ->
        environment("MERSAL_INTEROP_DIR", dir)
        System.getenv("MERSAL_INTEROP_HOLD_SECONDS")?.let { environment("MERSAL_INTEROP_HOLD_SECONDS", it) }
        outputs.upToDateWhen { false }
    }
    // Both test tasks load the machine's network/keychain; running them concurrently made TLS tests flaky.
    mustRunAfter(tasks.matching { it.name == "iosSimulatorArm64Test" })
}

dependencies {
    androidRuntimeClasspath(libs.compose.uiTooling)
}
