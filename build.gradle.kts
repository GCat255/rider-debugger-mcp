import org.jetbrains.changelog.Changelog
import org.jetbrains.changelog.markdownToHTML
import org.jetbrains.intellij.platform.gradle.TestFrameworkType
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("java")
    alias(libs.plugins.kotlin)
    alias(libs.plugins.kotlinSerialization)
    alias(libs.plugins.intelliJPlatform)
    alias(libs.plugins.changelog)
}

group = providers.gradleProperty("pluginGroup").get()
version = providers.gradleProperty("pluginVersion").get()

java {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_21)
    }
}

val generateServerVersionResource = tasks.register("generateServerVersionResource") {
    val pluginVersion = providers.gradleProperty("pluginVersion")
    val outputDir = layout.buildDirectory.dir("generated/server-version")
    inputs.property("pluginVersion", pluginVersion)
    outputs.dir(outputDir)
    doLast {
        outputDir.get().file("META-INF/mcp-server-version.txt").asFile.apply {
            parentFile.mkdirs()
            writeText(pluginVersion.get())
        }
    }
}
sourceSets.main {
    resources.srcDir(generateServerVersionResource)
}

repositories {
    mavenCentral()

    intellijPlatform {
        defaultRepositories()
    }
}

listOf(configurations.implementation, configurations.testImplementation).forEach { config ->
    config.configure {
        exclude(group = "org.jetbrains.kotlinx", module = "kotlinx-coroutines-core")
        exclude(group = "org.jetbrains.kotlinx", module = "kotlinx-coroutines-core-jvm")
        exclude(group = "org.jetbrains.kotlinx", module = "kotlinx-coroutines-jdk8")
        exclude(group = "org.jetbrains.kotlinx", module = "kotlinx-coroutines-slf4j")
        exclude(group = "org.jetbrains.kotlinx", module = "kotlinx-coroutines-bom")
        exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib")
        exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib-jdk7")
        exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib-jdk8")
        exclude(group = "org.slf4j", module = "slf4j-api")
    }
}

dependencies {
    compileOnly(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)
    testImplementation(libs.opentest4j)
    testImplementation(libs.kotlinx.serialization.json)

    intellijPlatform {
        val localIdePath = providers.gradleProperty("localIdePath").orNull
            ?.takeIf { it.isNotBlank() }
            ?: "C:/MyApp-Pero/JetBrains Rider 2026.1.2"
        if (file(localIdePath).isDirectory) {
            local(file(localIdePath))
        } else {
            rider(providers.gradleProperty("platformVersion").get())
        }

        val bundledPluginsList = providers.gradleProperty("platformBundledPlugins").orNull
            ?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        if (bundledPluginsList.isNotEmpty()) {
            bundledPlugins(bundledPluginsList)
        }

        val pluginsList = providers.gradleProperty("platformPlugins").orNull
            ?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        if (pluginsList.isNotEmpty()) {
            plugins(pluginsList)
        }

        val bundledModulesList = providers.gradleProperty("platformBundledModules").orNull
            ?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        if (bundledModulesList.isNotEmpty()) {
            bundledModules(bundledModulesList)
        }

        testFramework(TestFrameworkType.Platform)
    }
}

intellijPlatform {
    pluginConfiguration {
        name = providers.gradleProperty("pluginName")
        version = providers.gradleProperty("pluginVersion")

        description = providers.fileContents(layout.projectDirectory.file("README.md")).asText.map {
            val start = "<!-- Plugin description -->"
            val end = "<!-- Plugin description end -->"

            with(it.lines()) {
                if (!containsAll(listOf(start, end))) {
                    throw GradleException("Plugin description section not found in README.md:\n$start ... $end")
                }
                subList(indexOf(start) + 1, indexOf(end)).joinToString("\n").let(::markdownToHTML)
            }
        }

        val changelog = project.changelog
        changeNotes = providers.gradleProperty("pluginVersion").map { pluginVersion ->
            with(changelog) {
                renderItem(
                    (getOrNull(pluginVersion) ?: getUnreleased())
                        .withHeader(false)
                        .withEmptySections(false),
                    Changelog.OutputType.HTML,
                )
            }
        }

        ideaVersion {
            sinceBuild = providers.gradleProperty("pluginSinceBuild")
        }
    }

    signing {
        certificateChain = providers.environmentVariable("CERTIFICATE_CHAIN")
        privateKey = providers.environmentVariable("PRIVATE_KEY")
        password = providers.environmentVariable("PRIVATE_KEY_PASSWORD")
    }

    publishing {
        token = providers.environmentVariable("PUBLISH_TOKEN")
        channels = providers.gradleProperty("pluginVersion").map { version ->
            val label = version.substringAfter('-', "").substringBefore('.').trimEnd { it.isDigit() }
            listOf(
                when (label) {
                    "" -> "default"
                    "alpha", "beta", "rc", "eap" -> label
                    else -> throw GradleException(
                        "Unrecognised pre-release label '$label' in pluginVersion '$version'. " +
                            "Use alpha / beta / rc / eap, or no label for the stable channel."
                    )
                }
            )
        }
    }
}

changelog {
    versionPrefix.set("")
    groups.empty()
    repositoryUrl = providers.gradleProperty("pluginRepositoryUrl")
}

tasks {
    wrapper {
        gradleVersion = providers.gradleProperty("gradleVersion").get()
    }

    test {
        testLogging {
            events("skipped", "failed")
            exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        }

        // Rider (RD) platform tests throw "solution can't be null" under IDEA's BasePlatformTestCase
        // because RiderDefaultBackend requires an open .sln fixture. Skip them by default on RD.
        val includeIdeaPlatformTests = providers.gradleProperty("includeIdeaPlatformTests")
            .map { it.toBoolean() }
            .orElse(false)
            .get()
        val platformType = providers.gradleProperty("platformType").orNull ?: ""
        if (!includeIdeaPlatformTests && platformType == "RD") {
            exclude(
                "**/CommandHistoryServiceTest.class",
                "**/McpServerServiceLifecycleTest.class",
                "**/ExposedToolsConfigurableTest.class",
                "**/RunSessionServiceTest.class",
                "**/SessionRequirementTest.class",
                "**/ConsoleOutputReaderTest.class",
                "**/DefaultPlaceholderTextsTest.class",
                "**/ProcessTerminationTest.class",
                "**/SessionStatusCollectorTest.class",
                "**/VirtualFileResolverTest.class",
            )
        }
    }

    publishPlugin {
        dependsOn(patchChangelog)
    }

    check {
        dependsOn(named("verifyPluginProjectConfiguration"))
    }

    buildSearchableOptions {
        enabled = false
    }
}
