import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.io.File

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.jetbrains.compose)
    alias(libs.plugins.kotlin.compose)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

sourceSets {
    main {
        kotlin.srcDir("../shared-ui/src/main/kotlin")
        resources.srcDir(layout.buildDirectory.dir("generated-native-resources"))
    }
}

val buildDesktopNative by tasks.registering {
    group = "build"
    description = "Compiles native desktop WASAPI/ASIO/PipeWire/ALSA audio library when CMake & C++ compiler are present."
    val nativeSrc = project.file("native")
    val cmakeBuildDir = layout.buildDirectory.dir("native-cmake").get().asFile
    val outResDir = layout.buildDirectory.dir("generated-native-resources/native").get().asFile

    inputs.dir(nativeSrc)
    inputs.dir(rootProject.file("core/dsp"))
    outputs.dir(outResDir)

    doLast {
        val osName = System.getProperty("os.name").lowercase()
        val archRaw = System.getProperty("os.arch").lowercase()
        val isWin = osName.contains("win")
        val archTag = if (archRaw.contains("aarch64") || archRaw.contains("arm64")) "arm64" else "x86_64"
        val osTag = if (isWin) "windows" else if (osName.contains("mac")) "macos" else "linux"
        val targetOut = File(outResDir, "$osTag-$archTag")
        targetOut.mkdirs()

        val localAppData = System.getenv("LOCALAPPDATA")
        val extraDirs = buildList {
            if (isWin && !localAppData.isNullOrBlank()) {
                val wingetPkgs = File(localAppData, "Microsoft/WinGet/Packages")
                if (wingetPkgs.isDirectory) {
                    wingetPkgs.listFiles()
                        ?.filter { it.isDirectory && it.name.startsWith("BrechtSanders.WinLibs.POSIX.UCRT") }
                        ?.sortedByDescending { it.name }
                        ?.forEach { pkg ->
                            val binDir = File(pkg, "mingw64/bin")
                            if (binDir.isDirectory) add(binDir)
                        }
                }
                val sdkCmake = File(localAppData, "Android/Sdk/cmake")
                if (sdkCmake.isDirectory) {
                    sdkCmake.listFiles()
                        ?.filter { it.isDirectory }
                        ?.sortedByDescending { it.name }
                        ?.forEach { ver ->
                            val binDir = File(ver, "bin")
                            if (binDir.isDirectory) add(binDir)
                        }
                }
            }
        }

        val currentPath = System.getenv("PATH").orEmpty()
        val combinedSearchDirs = buildList {
            addAll(extraDirs)
            currentPath.split(File.pathSeparator)
                .filter { it.isNotBlank() }
                .forEach { add(File(it)) }
        }
        val combinedPath = combinedSearchDirs.joinToString(File.pathSeparator) { it.absolutePath }

        fun findExecutable(name: String): File? {
            val exts = if (isWin) listOf("", ".exe", ".bat", ".cmd") else listOf("")
            for (dir in combinedSearchDirs) {
                for (ext in exts) {
                    val candidate = File(dir, "$name$ext")
                    if (candidate.isFile && candidate.canExecute()) return candidate
                }
            }
            return null
        }

        val cmakeExe = findExecutable("cmake")
        val clExe = if (isWin) findExecutable("cl") else null
        val gxxExe = findExecutable("g++")
        val clangxxExe = findExecutable("clang++")
        val cxxExe = if (!isWin) findExecutable("c++") else null
        val ninjaExe = findExecutable("ninja")
        val compilerExe = clExe ?: gxxExe ?: clangxxExe ?: cxxExe
        val requireNative = System.getenv("CI")?.equals("true", ignoreCase = true) == true ||
            project.findProperty("tabletalkRequireNative")?.toString()?.equals("true", ignoreCase = true) == true

        if (cmakeExe == null || compilerExe == null) {
            if (requireNative) {
                throw GradleException("[TableTalk] Required native desktop audio toolchain not found (cmake=$cmakeExe compiler=$compilerExe)")
            }
            logger.lifecycle("[TableTalk] Host C++ toolchain not found; packaging with JVM JavaSound fallback")
            return@doLast
        }

        val useNinja = ninjaExe != null && (isWin || clExe != null || gxxExe != null || clangxxExe != null)
        val desiredCxxCompiler = when {
            clExe != null -> clExe.absolutePath.replace('\\', '/')
            gxxExe != null -> gxxExe.absolutePath.replace('\\', '/')
            clangxxExe != null -> clangxxExe.absolutePath.replace('\\', '/')
            cxxExe != null -> cxxExe.absolutePath.replace('\\', '/')
            else -> null
        }
        val cacheFile = File(cmakeBuildDir, "CMakeCache.txt")
        if (cacheFile.exists()) {
            val cacheText = cacheFile.readText()
            val generatorMismatch = useNinja && !cacheText.contains("CMAKE_GENERATOR:INTERNAL=Ninja")
            val compilerMismatch = desiredCxxCompiler != null &&
                !cacheText.contains("CMAKE_CXX_COMPILER:FILEPATH=$desiredCxxCompiler")
            if (generatorMismatch || compilerMismatch) {
                cmakeBuildDir.deleteRecursively()
            }
        }
        cmakeBuildDir.mkdirs()

        val configureArgs = buildList {
            add(cmakeExe.absolutePath)
            add(nativeSrc.absolutePath)
            add("-DCMAKE_BUILD_TYPE=Release")
            if (useNinja) {
                add("-G")
                add("Ninja")
                add("-DCMAKE_MAKE_PROGRAM=${ninjaExe!!.absolutePath.replace('\\', '/')}")
            }
            if (desiredCxxCompiler != null && (isWin || useNinja)) {
                add("-DCMAKE_CXX_COMPILER=$desiredCxxCompiler")
            }
        }

        val javaHome = System.getenv("JAVA_HOME")?.takeIf { File(it, "include/jni.h").exists() }
            ?: System.getProperty("java.home")

        val cfgRes = project.exec {
            workingDir = cmakeBuildDir
            environment("PATH", combinedPath)
            if (!javaHome.isNullOrBlank()) environment("JAVA_HOME", javaHome)
            commandLine(configureArgs)
            isIgnoreExitValue = true
        }
        if (cfgRes.exitValue != 0) {
            if (requireNative) {
                throw GradleException("[TableTalk] Native CMake configure failed (exit=${cfgRes.exitValue})")
            }
            logger.warn("[TableTalk] Native CMake configure skipped (exit=${cfgRes.exitValue}); using JVM fallback")
            return@doLast
        }
        val buildRes = project.exec {
            workingDir = cmakeBuildDir
            environment("PATH", combinedPath)
            if (!javaHome.isNullOrBlank()) environment("JAVA_HOME", javaHome)
            commandLine(cmakeExe.absolutePath, "--build", ".", "--config", "Release")
            isIgnoreExitValue = true
        }
        if (buildRes.exitValue != 0) {
            if (requireNative) {
                throw GradleException("[TableTalk] Native CMake build failed (exit=${buildRes.exitValue})")
            }
            logger.warn("[TableTalk] Native CMake build failed (exit=${buildRes.exitValue}); using JVM fallback")
            return@doLast
        }

        val libNames = if (isWin) {
            listOf("tabletalk_desktop_audio.dll")
        } else {
            listOf("libtabletalk_desktop_audio.so")
        }
        var copiedNative = 0
        cmakeBuildDir.walkTopDown()
            .filter { it.isFile && it.name in libNames }
            .forEach { libFile ->
                val targetFile = File(targetOut, libFile.name)
                libFile.copyTo(targetFile, overwrite = true)
                copiedNative++
                logger.lifecycle("[TableTalk] Bundled native audio library: ${targetFile.absolutePath} (${targetFile.length()} bytes)")
            }
        if (requireNative && copiedNative == 0) {
            throw GradleException("[TableTalk] Required native desktop audio library was not produced in $cmakeBuildDir")
        }
    }
}

tasks.named("processResources") {
    dependsOn(buildDesktopNative)
}

dependencies {
    implementation(project(":shared"))
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(compose.materialIconsExtended)
    implementation(libs.kotlinx.coroutines.swing)

    val webrtcJavaVersion = "1.0.2"
    implementation("dev.onvoid.webrtc:webrtc-java:$webrtcJavaVersion")
    implementation("org.apache.pdfbox:pdfbox:3.0.3")
    val hostOs = System.getProperty("os.name").lowercase()
    val hostArch = System.getProperty("os.arch").lowercase()
    val webrtcClassifier = when {
        hostOs.contains("win") -> "windows-x86_64"
        hostOs.contains("mac") && (hostArch.contains("aarch64") || hostArch.contains("arm")) -> "macos-aarch64"
        hostOs.contains("mac") -> "macos-x86_64"
        hostOs.contains("linux") && (hostArch.contains("aarch64") || hostArch.contains("arm")) -> "linux-aarch64"
        else -> "linux-x86_64"
    }
    runtimeOnly("dev.onvoid.webrtc:webrtc-java:$webrtcJavaVersion:$webrtcClassifier")

    testImplementation(libs.junit)
}

compose.desktop {
    application {
        mainClass = "com.tabletalk.desktop.MainKt"
        nativeDistributions {
            targetFormats(TargetFormat.Msi, TargetFormat.Deb, TargetFormat.Rpm, TargetFormat.AppImage)
            packageName = "TableTalk"
            packageVersion = providers.gradleProperty("tabletalkVersion").get()
            description = "TableTalk Real-Time Tabletop Voice Amplifier, VoIP & Battlemap Console"
            vendor = "TableTalk"
            modules("java.prefs", "java.desktop", "java.logging", "java.naming", "java.xml", "jdk.crypto.ec", "jdk.unsupported")
            windows {
                menuGroup = "TableTalk"
                upgradeUuid = "8f4b2c19-6c4e-4b3a-9d21-77e81a402120"
                perUserInstall = true
                shortcut = true
                menu = true
                dirChooser = true
            }
            linux {
                packageName = "tabletalk"
                debMaintainer = "maintainers@tabletalk.app"
                menuGroup = "AudioVideo"
            }
        }
    }
}
