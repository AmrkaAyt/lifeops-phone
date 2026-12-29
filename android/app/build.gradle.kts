plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "kz.lifeops.phone"
    compileSdk = 35

    defaultConfig {
        applicationId = "kz.lifeops.phone"
        minSdk = 29
        targetSdk = 35
        versionCode = 23
        versionName = "0.13.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Built unsigned: scripts/dev/android-release.ps1 signs it with the
            // release key and the rotation lineage from the old debug key.
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }

    // scripts/dev/ai-eval.ps1: -PaiEval=true runs AiEvalLive against the real
    // API (key from the environment); otherwise that test skips itself.
    testOptions {
        unitTests.all { test ->
            project.findProperty("aiEval")?.let { test.systemProperty("lifeops.aiEval", it.toString()) }
            project.findProperty("aiEvalCount")?.let { test.systemProperty("lifeops.aiEvalCount", it.toString()) }
            if (project.hasProperty("aiEval")) test.outputs.upToDateWhen { false }
        }
    }
}

// The standard categories are shared data (ADR-0010, amended): Go embeds
// categories/standard_keywords.json, the phone generates StandardCategories.kt
// from it at build time.
val standardCategories = rootProject.file("../categories/standard_keywords.json")
val generatedStandard = layout.buildDirectory.dir("generated/source/standard")

val generateStandardCategories by tasks.registering {
    inputs.file(standardCategories)
    outputs.dir(generatedStandard)
    doLast {
        @Suppress("UNCHECKED_CAST")
        val catalogue = groovy.json.JsonSlurper().parse(standardCategories) as Map<String, Any>
        @Suppress("UNCHECKED_CAST")
        val categories = catalogue["categories"] as List<Map<String, Any>>
        fun quote(value: String) = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("$", "\\$") + "\""
        val code = buildString {
            appendLine("// Generated from categories/standard_keywords.json by app/build.gradle.kts. Do not edit.")
            appendLine("package kz.lifeops.phone")
            appendLine()
            appendLine("object StandardCategories {")
            appendLine("    val ALL: List<Category> = listOf(")
            categories.forEach { category ->
                @Suppress("UNCHECKED_CAST")
                val keywords = (category["keywords"] as List<String>).joinToString(", ") { quote(it) }
                appendLine("        Category(${quote(category["id"] as String)}, ${quote(category["label"] as String)}, CategoryDirection.${category["direction"]}, listOf($keywords)),")
            }
            appendLine("    )")
            appendLine("}")
        }
        val out = generatedStandard.get().file("kz/lifeops/phone/StandardCategories.kt").asFile
        out.parentFile.mkdirs()
        out.writeText(code)
    }
}

// The standard app groups are shared data the same way (stage 6 §5): Go
// embeds categories/app_groups.json, the phone generates StandardAppGroups.kt.
val standardAppGroups = rootProject.file("../categories/app_groups.json")
val generatedAppGroups = layout.buildDirectory.dir("generated/source/appgroups")

val generateStandardAppGroups by tasks.registering {
    inputs.file(standardAppGroups)
    outputs.dir(generatedAppGroups)
    doLast {
        @Suppress("UNCHECKED_CAST")
        val catalogue = groovy.json.JsonSlurper().parse(standardAppGroups) as Map<String, Any>
        @Suppress("UNCHECKED_CAST")
        val groups = catalogue["groups"] as List<Map<String, Any>>
        fun quote(value: String) = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("$", "\\$") + "\""
        val code = buildString {
            appendLine("// Generated from categories/app_groups.json by app/build.gradle.kts. Do not edit.")
            appendLine("package kz.lifeops.phone")
            appendLine()
            appendLine("object StandardAppGroups {")
            appendLine("    val ALL: List<AppGroup> = listOf(")
            groups.forEach { group ->
                @Suppress("UNCHECKED_CAST")
                val packages = (group["packages"] as List<String>).joinToString(", ") { quote(it) }
                appendLine("        AppGroup(${quote(group["id"] as String)}, ${quote(group["label"] as String)}, counted = ${group["counted"] == true}, packages = setOf($packages)),")
            }
            appendLine("    )")
            appendLine("}")
        }
        val out = generatedAppGroups.get().file("kz/lifeops/phone/StandardAppGroups.kt").asFile
        out.parentFile.mkdirs()
        out.writeText(code)
    }
}

android.sourceSets.getByName("main").java.srcDir(generatedStandard)
android.sourceSets.getByName("main").java.srcDir(generatedAppGroups)
tasks.named("preBuild") { dependsOn(generateStandardCategories, generateStandardAppGroups) }

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    // Health Connect (stage 6, ADR-0009): sleep, steps, weight, heart rate, exercise.
    implementation("androidx.health.connect:connect-client:1.1.0-alpha07")
    testImplementation("junit:junit:4.13.2")
    // The platform's org.json is a stub in local unit tests; the real one, for tests only.
    testImplementation("org.json:json:20240303")
}
