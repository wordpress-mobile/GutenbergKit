import com.android.build.api.variant.BuildConfigField

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.jetbrains.kotlin.compose)
    alias(libs.plugins.jetbrains.kotlin.parcelize)
    alias(libs.plugins.jetbrains.kotlin.serialization)
    id("com.automattic.android.publish-to-s3")
}

val configuredEditorUrl = rootProject.ext["gutenbergEditorUrl"] as String?

// Debug builds default to the Vite dev server, as the iOS demo app's scheme does.
// Release builds, which are published, and builds that include GutenbergKit from
// another project, e.g., a host app's local checkout, default to the bundled editor.
fun editorUrlFor(buildType: String?): String = configuredEditorUrl
    ?: if (buildType == "debug" && gradle.parent == null) "http://10.0.2.2:5173/" else ""

androidComponents.onVariants { variant ->
    val editorUrl = editorUrlFor(variant.buildType)
    variant.buildConfigFields?.put(
        "GUTENBERG_EDITOR_URL",
        BuildConfigField("String", "\"$editorUrl\"", "Vite dev server URL; empty loads the bundled editor.")
    )

    val generateSupportedLocales = tasks.register<GenerateSupportedLocales>(
        "generate${variant.name.replaceFirstChar { it.uppercase() }}SupportedLocales"
    ) {
        description = "Generates SupportedLocales.kt from the shipped translation manifest."
        group = "build"

        manifest.from(layout.projectDirectory.file("src/main/assets/supported-locales.json"))
        devServer.set(editorUrl.isNotEmpty())
        devServerTranslations.from(
            rootProject.fileTree("../src/translations") { include("*.json") }
        )
    }

    val kotlinSources = checkNotNull(variant.sources.kotlin) {
        "Variant ${variant.name} has no Kotlin sources to add SupportedLocales to"
    }
    kotlinSources.addGeneratedSourceDirectory(
        generateSupportedLocales,
        GenerateSupportedLocales::outputDirectory,
    )

    // Make shared test fixtures available as assets for instrumented tests.
    variant.androidTest?.sources?.assets?.addStaticSourceDirectory(
        rootProject.file("../test-fixtures").absolutePath
    )
}

android {
    namespace = "org.wordpress.gutenberg"
    compileSdk = 37
    resourcePrefix = "gbk_"

    // Declared here rather than left to `publish-to-s3`, which looks the
    // extension up as the legacy `com.android.build.gradle.LibraryExtension`.
    // AGP 9's new DSL no longer registers that type, so the plugin's own
    // `singleVariant` call silently no-ops and the `release` component is
    // never created. Remove this when upgrading to a plugin release that fixes
    // Automattic/publish-to-s3-gradle-plugin#42: AGP rejects declaring the
    // same variant twice, so keeping both breaks configuration.
    publishing {
        singleVariant("release") {
            withSourcesJar()
            withJavadocJar()
        }
    }

    buildFeatures {
        buildConfig = true
        compose = true
    }

    defaultConfig {
        minSdk = 24

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        configureBuildkiteTestCollector(
            testInstrumentationRunnerArguments,
            "BUILDKITE_ANALYTICS_TOKEN_ANDROID_LIBRARY_E2E",
        )

        consumerProguardFiles("consumer-rules.pro")
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.toVersion(libs.versions.java.get())
        targetCompatibility = JavaVersion.toVersion(libs.versions.java.get())
    }
    testOptions {
        unitTests {
            isReturnDefaultValues = true
            // Views the editor shows natively, such as the block inserter and its
            // error states, read their resources, so Robolectric needs the merged
            // resources.
            isIncludeAndroidResources = true
            all {
                // Make the shared test fixtures available to fixture-driven tests.
                val fixturesDir = rootProject.file("../test-fixtures/http")
                it.systemProperty("test.fixtures.dir", fixturesDir.absolutePath)
                // Track fixture files as task inputs so changes trigger re-runs.
                it.inputs.dir(fixturesDir)
            }
        }
    }
}

dependencies {

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation(libs.androidx.webkit)
    implementation(libs.gson)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.jsoup)
    implementation(libs.okhttp)
    implementation(libs.androidsvg)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.activity.compose)

    testImplementation(libs.json)
    testImplementation(libs.junit)
    testImplementation(kotlin("test"))
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.mockito.core)
    testImplementation(libs.mockito.kotlin)
    testImplementation(libs.robolectric)
    testImplementation(libs.okhttp.mockwebserver)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.buildkite.test.collector.instrumented)
    androidTestImplementation(kotlin("test"))
}

tasks.register<ReportRuntimeDependencies>("reportRuntimeDependencies") {
    description = "Writes the runtime dependencies and SDK levels the library imposes on host apps."
    group = "verification"

    modules.set(
        configurations.named("releaseRuntimeClasspath").flatMap { configuration ->
            configuration.incoming.resolutionResult.rootComponent
                .map(ReportRuntimeDependencies::collectModules)
        }
    )
    compileSdk.set(
        listOfNotNull(android.compileSdk, android.compileSdkMinor).joinToString(".")
    )
    minSdk.set(checkNotNull(android.defaultConfig.minSdk) { "minSdk is not set" })
    java.set(libs.versions.java)
    report.set(layout.buildDirectory.file("reports/runtime-dependencies.json"))
}

project.afterEvaluate {
    publishing {
        publications {
            create<MavenPublication>("maven") {
                from(components["release"])

                groupId = "org.wordpress.gutenbergkit"
                artifactId = "android"
                // version is set by 'publish-to-s3' plugin
            }
        }
    }
}
