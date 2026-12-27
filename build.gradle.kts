import java.security.MessageDigest
import java.util.zip.ZipFile

plugins {
    java
}

val lcVersion: String by project
val paperVersion: String by project
val javaRelease = providers.gradleProperty("javaRelease").get().toInt()
val releaseRepository: String by project
val minecraftVersion = paperVersion.substringBefore(".build.")
val nativeJarName = "paper-$minecraftVersion.jar"
require(releaseRepository.matches(Regex("""[\w.-]+/[\w.-]+"""))) { "Expected releaseRepository=owner/repository" }
listOf("MITNC-1.0", "LICENSE-GPL-3.0", "docs/zh-CN/LICENSE-MIGRATION.md").forEach {
    require(file(it).isFile) { "Missing release license input: $it" }
}
extra["minecraftVersion"] = minecraftVersion
extra["paperDevBundle"] = "io.papermc.paper:dev-bundle:$paperVersion@zip"

extra["paperApi"] = "io.papermc.paper:paper-api:$paperVersion"
extra["vaultApi"] = "com.github.MilkBowl:VaultAPI:1.7.1"
extra["javalin"] = "io.javalin:javalin:6.7.0"
extra["hikari"] = "com.zaxxer:HikariCP:7.1.0"
extra["sqlite"] = "org.xerial:sqlite-jdbc:3.53.4.0"
extra["mysql"] = "com.mysql:mysql-connector-j:26.7.0"
extra["jwt"] = "com.auth0:java-jwt:4.6.2"
extra["bcrypt"] = "at.favre.lib:bcrypt:0.10.2"

// A server directory may retain libraries from several Paper builds. Resolve only
// the bundle matching the patched server hash, rather than mixing all cached JARs.
val localPaperHome = providers.gradleProperty("lc.paperServerHome").orNull
if (localPaperHome != null) {
    val home = file(localPaperHome)
    val nativeJar = home.resolve("versions/$minecraftVersion/$nativeJarName")
    require(nativeJar.isFile) { "Expected bootstrapped Paper $minecraftVersion at $nativeJar" }
    val hash = MessageDigest.getInstance("SHA-256").digest(nativeJar.readBytes())
        .joinToString("") { "%02x".format(it) }
    val entries = home.listFiles().orEmpty().filter { it.isFile && it.extension == "jar" }.firstNotNullOfOrNull { jar ->
        runCatching {
            ZipFile(jar).use { zip ->
                val versions = zip.getEntry("META-INF/versions.list") ?: return@use null
                val matches = zip.getInputStream(versions).bufferedReader().use { reader ->
                    reader.readLines().any { it.substringBefore('\t') == hash }
                }
                if (!matches) return@use null
                zip.getInputStream(zip.getEntry("META-INF/libraries.list")).bufferedReader().use { it.readLines() }
            }
        }.getOrNull()
    } ?: error("Keep the matching Paper server bundle JAR in $home for local native builds")
    val libraries = entries.filter { it.isNotBlank() }.map { home.resolve("libraries/" + it.substringAfterLast('\t')) }
    require(libraries.all { it.isFile }) { "Bootstrap the matching Paper bundle to extract all native dependencies" }
    extra["lcLocalNativeClasspath"] = files(nativeJar, libraries)
}

allprojects {
    group = "com.lunarboreal"
    version = lcVersion

    repositories {
        // Hosted runners share outbound IPs and can hit Maven Central's rate limit.
        if (providers.environmentVariable("GITHUB_ACTIONS").orNull == "true") {
            maven("https://maven-central.storage-download.googleapis.com/maven2/")
        }
        mavenCentral()
        // Paperweight also registers repositories; keep Paper's artifacts on its public Maven repository.
        exclusiveContent {
            forRepository { maven("https://repo.papermc.io/repository/maven-public/") }
            filter {
                includeGroupAndSubgroups("io.papermc")
                includeGroup("ca.spottedleaf.leafpile")
                includeGroup("com.mojang")
                includeModule("com.velocitypowered", "velocity-native")
                includeModule("me.lucko", "spark-api")
                includeModule("me.lucko", "spark-paper")
                includeModule("net.md-5", "bungeecord-chat")
            }
        }
        exclusiveContent {
            forRepository { maven("https://jitpack.io") }
            filter { includeModule("com.github.MilkBowl", "VaultAPI") }
        }
    }
}

subprojects {
    apply(plugin = "java")

    java {
        toolchain.languageVersion.set(JavaLanguageVersion.of(javaRelease))
    }

    tasks.withType<JavaCompile>().configureEach {
        options.encoding = "UTF-8"
        options.release.set(javaRelease)
        options.compilerArgs.add("-parameters")
    }

    tasks.withType<ProcessResources>().configureEach {
        filteringCharset = "UTF-8"
        val props = mapOf("version" to project.version.toString(),
            "minecraftVersion" to minecraftVersion, "releaseRepository" to releaseRepository)
        inputs.properties(props)
        filesMatching(listOf("plugin.yml", "paper-plugin.yml", "module.yml")) {
            expand(props)
        }
    }

    dependencies {
        if (localPaperHome != null) {
            val native = rootProject.extra["lcLocalNativeClasspath"] as FileCollection
            val localApi = if (project.name in setOf("lc-terrain", "terrain-agent", "lc-performance"))
                native else native.filter { it.name != nativeJarName }
            "compileOnly"(localApi)
            "testImplementation"(localApi)
            "compileOnly"("org.jetbrains:annotations:26.0.2")
            "testImplementation"("org.jetbrains:annotations:26.0.2")
        } else {
            "compileOnly"(rootProject.extra["paperApi"] as String)
            "testImplementation"(rootProject.extra["paperApi"] as String)
        }
        "testImplementation"("org.junit.jupiter:junit-jupiter:5.11.4")
        "testRuntimeOnly"("org.junit.platform:junit-platform-launcher")
    }
    // Preserve GPL-covered combined artifacts and unapproved external contributions.
    val licenseFile = when (project.name) {
        "lc-api", "lc-core", "lc-terrain",
        "lc-performance", "lc-qqauth", "lc-structures-web" -> "LICENSE-GPL-3.0"
        else -> "MITNC-1.0"
    }
    tasks.withType<Jar>().configureEach {
        from(rootProject.file(licenseFile)) {
            into("META-INF")
            rename { "LICENSE" }
        }
        from(rootProject.file("MITNC-1.0")) {
            into("META-INF")
            rename { "LICENSE-PROJECT" }
        }
        from(rootProject.file("LICENSE-GPL-3.0")) {
            into("META-INF")
            rename { "LICENSE-GPL-3.0" }
        }
        from(rootProject.file("docs/zh-CN/LICENSE-MIGRATION.md")) {
            into("META-INF")
            rename { "LICENSE-SCOPE.md" }
        }
    }
    tasks.withType<Test>().configureEach {
        useJUnitPlatform()
        val testTemp = layout.buildDirectory.dir("test-tmp")
        systemProperty("java.io.tmpdir", testTemp.get().asFile.absolutePath)
        doFirst { testTemp.get().asFile.mkdirs() }
    }
}

// 功能模块单独构建，核心仅内置基础模块。
configure(subprojects.filter { it.path != ":lc-api" && it.path != ":lc-core" }) {
    dependencies {
        "compileOnly"(project(":lc-api"))
        "testImplementation"(project(":lc-api"))
    }
    tasks.named<Jar>("jar") {
        archiveBaseName.set(project.name)
        archiveVersion.set("")
    }
}
