// ---------------------------------------------------------------------------------------------
// 1. Every LIBRARY module that emits a trace section (build.gradle.kts of that module)
// ---------------------------------------------------------------------------------------------
android {
    // `benchmarkRelease` is the app's profiling build type (the androidx.baselineprofile plugin
    // creates it in the app). A library gets it only by declaring it. Without this, the app's
    // `benchmarkRelease` consumes the library's plain `release`, and every section in this module
    // is the no-op in the very build you profile. Nothing warns you.
    buildTypes {
        create("benchmarkRelease") {
            initWith(getByName("release"))
            matchingFallbacks += listOf("release")
        }
    }

    // One no-op source for every variant that is NOT profiling. `main` does NOT declare
    // `traceSection`: a variant source set is ADDITIVE, so a declaration in `main` plus one in a
    // variant is a duplicate, not an override.
    sourceSets {
        getByName("debug").kotlin.srcDir("src/tracingOff/kotlin")
        getByName("release").kotlin.srcDir("src/tracingOff/kotlin")
    }
}

dependencies {
    // Profiling variant ONLY. A plain `implementation` here ships tracing in the store build.
    "benchmarkReleaseImplementation"(libs.androidx.tracing.ktx)
}

// ---------------------------------------------------------------------------------------------
// 2. The APP module: composition tracing (composable names as slices) in the profiling variant
// ---------------------------------------------------------------------------------------------
// Wired through the variant API because the baselineprofile plugin creates `benchmarkRelease`
// after the `dependencies` block is evaluated, so its configuration does not exist there yet.
androidComponents {
    onVariants(selector().withBuildType("benchmarkRelease")) { variant ->
        // Put the Perfetto SDK binary in the APP, not only in the benchmark module as the docs say.
        // The documented setup has the test APK copy `libtracing_perfetto.so` into the target's
        // `code_cache` and dlopen it from there. Android 15+ refuses that ("Attempt to load
        // writable file"). Inside the app APK the .so is in a read-only lib folder: nothing to copy.
        val tracing = listOf(
            project.dependencies.create(libs.androidx.compose.runtime.tracing.get()),
            project.dependencies.create(libs.androidx.tracing.perfetto.api.get()),
            project.dependencies.create(libs.androidx.tracing.perfetto.binary.get()),
        )
        tracing.forEach {
            variant.compileConfiguration.dependencies.add(it)
            variant.runtimeConfiguration.dependencies.add(it)
        }
    }
}

// gradle/libs.versions.toml — note the `-api` alias. A catalog cannot hold both
// `androidx-tracing-perfetto` and `androidx-tracing-perfetto-binary`: the accessor
// `libs.androidx.tracing.perfetto` cannot be a library and a group at the same time.
//
// androidx-tracing-perfetto-api    = { group = "androidx.tracing", name = "tracing-perfetto",        version.ref = "tracingPerfetto" }
// androidx-tracing-perfetto-binary = { group = "androidx.tracing", name = "tracing-perfetto-binary", version.ref = "tracingPerfetto" }
// androidx-compose-runtime-tracing = { group = "androidx.compose.runtime", name = "runtime-tracing", version.ref = "composeRuntimeTracing" }
// (runtime-tracing pins the compose `runtime` version exactly; keep it equal to what your BOM resolves.)

// ---------------------------------------------------------------------------------------------
// 3. The BENCHMARK module (com.android.test + androidx.baselineprofile)
// ---------------------------------------------------------------------------------------------
dependencies {
    implementation(project(":core"))                       // for the shared TraceSections names
    implementation(libs.androidx.benchmark.macro.junit4)
    implementation(libs.androidx.uiautomator)
    implementation(libs.androidx.tracing.perfetto.binary)  // composition tracing from the test side
}

// Give the test the applicationId of the app variant under test (`targetAppId` argument).
androidComponents {
    onVariants { variant ->
        val loader = variant.artifacts.getBuiltArtifactsLoader()
        variant.instrumentationRunnerArguments.put(
            "targetAppId",
            variant.testedApks.map {
                loader.load(it)?.applicationId ?: error("Couldn't read the tested APK's applicationId")
            },
        )
    }
}
