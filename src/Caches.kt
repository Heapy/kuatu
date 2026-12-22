package io.heapy.kuatu

import kotlinx.serialization.Serializable
import platform.Foundation.*
import platform.posix.*

@Serializable
data class Installation(
    val tool: String, val version: String, val source: String, val path: String,
    val marker: String? = null,
    val identity: String? = null,
    val protection: String? = null,
) {
    val group get() = tool.substringBefore(" · ")
    // Mirrors and Gradle wrapper hashes can produce several copies of one release.
    val id get() = "$source\u001f$tool\u001f$version"
    val title get() = "$tool $version"
}

data class Cache(val label: String, val path: String, val scan: (String) -> List<Installation>)
data class Inventory(val installations: List<Installation>, val missing: Set<String>, val unreadable: Set<String>)

fun caches(home: String = NSHomeDirectory(), env: Map<*, *> = NSProcessInfo.processInfo.environment): List<Cache> {
    fun root(name: String, fallback: String) =
        (env[name] as? String)?.trimEnd('/')?.takeIf { it.startsWith('/') } ?: fallback

    val gradle = root("GRADLE_USER_HOME", "$home/.gradle")
    val konan = root("KONAN_DATA_DIR", "$home/.konan")
    val kotlin = "$home/Library/Caches/JetBrains/Kotlin"
    val shared = root("KOTLIN_SHARED_CACHE_DIR", kotlin)
    val sdk = root("SDKMAN_DIR", "$home/.sdkman")
    val compiler = "kotlin-compiler-embeddable"
    return listOf(
        Cache("Gradle Wrapper", "$gradle/wrapper/dists", ::wrappers),
        Cache("Gradle JDKs", "$gradle/jdks", ::gradleJdks),
        Cache("Gradle compiler", "$gradle/caches/modules-2/files-2.1/org.jetbrains.kotlin/$compiler") {
            compilers(it, gradle = true)
        },
        Cache("Gradle Node.js", "$gradle/nodejs", jsTool("Node.js", "node-v", "bin/node")),
        Cache("Gradle Yarn", "$gradle/yarn", jsTool("Yarn", "yarn-v", "bin/yarn")),
        Cache("Gradle Binaryen", "$gradle/binaryen", jsTool("Binaryen", "binaryen-version_", "bin/wasm-opt")),
        Cache("Gradle Wasmtime", "$gradle/wasmtime", jsTool("Wasmtime", "wasmtime-v", "wasmtime")),
        Cache("Konan", konan, ::nativeDistributions),
        Cache("Kotlin CLI", root("KOTLIN_CLI_BOOTSTRAP_CACHE_DIR", "$kotlin/cli"), ::cli),
        Cache("Kotlin extracts", "$shared/extract.cache", ::extracts),
        Cache("Kotlin compiler", "$shared/.m2.cache/org/jetbrains/kotlin/$compiler") { compilers(it, gradle = false) },
        Cache(sdkman, root("SDKMAN_CANDIDATES_DIR", "$sdk/candidates"), ::candidates),
    )
}

private const val sdkman = "SDKMAN!"

// SDKMAN local versions can point into another manager's installation, including a nested JDK home.
internal fun currentSdkTargets(caches: List<Cache>): Set<String> = buildSet {
    for (cache in caches) {
        if (cache.label != sdkman) continue
        for (tool in entries(cache.path)) {
            resolved("${cache.path}/$tool/current")?.let { add(it) }
        }
    }
}

fun inventory(caches: List<Cache>): Inventory {
    val active = currentSdkTargets(caches)
    val missing = mutableSetOf<String>()
    val unreadable = mutableSetOf<String>()
    val installations = buildList {
        for (cache in caches) {
            if (access(cache.path, R_OK or X_OK) == 0) {
                for (item in cache.scan(cache.path)) add(item.inspect(cache.path, active))
            } else if (errno == ENOENT) missing += cache.path
            else unreadable += cache.path
        }
    }
    return Inventory(installations.distinctBy { it.path }, missing, unreadable)
}

private val files get() = NSFileManager.defaultManager
private fun entries(path: String) = files.contentsOfDirectoryAtPath(path, null).orEmpty()
    .filterIsInstance<String>().filterNot { it.startsWith('.') }
private fun present(path: String) = files.fileExistsAtPath(path)
private fun read(path: String) = NSString.stringWithContentsOfFile(path, NSUTF8StringEncoding, null)
private val distribution = Regex("""gradle-([0-9][\w.+-]*)-(?:bin|all)""")
private val native = Regex("""kotlin-native-(?:prebuilt-)?macos-(?:aarch64|x86_64)-([0-9][\w.+-]*)""")

private fun wrappers(root: String) = buildList {
    for (name in entries(root)) {
        val version = distribution.matchEntire(name)?.groupValues?.get(1) ?: continue
        for (hash in entries("$root/$name")) {
            val dir = "$root/$name/$hash"
            val path = "$dir/gradle-$version"
            if (present("$dir/$name.zip.ok") && present("$path/bin/gradle")) {
                add(Installation("Gradle", version, "Gradle Wrapper", path, "$dir/$name.zip.ok"))
            }
        }
    }
}

private fun nativeDistributions(root: String) = buildList {
    for (name in entries(root)) {
        val version = native.matchEntire(name)?.groupValues?.get(1) ?: continue
        val path = "$root/$name"
        if (present("$path/provisioned.ok") && present("$path/bin/konanc")) {
            add(Installation("Kotlin/Native", version, "Konan", path))
        }
    }
    val deps = "$root/dependencies"
    for (name in read("$deps/.extracted").orEmpty().lines()) {
        if ('/' in name || '\u0000' in name || !present("$deps/$name/bin/clang")) continue
        when {
            name.startsWith("llvm-") -> add(Installation("LLVM", name.removePrefix("llvm-"), "Konan", "$deps/$name"))
            name.startsWith("apple-llvm-") -> add(Installation("Apple LLVM", name.removePrefix("apple-llvm-"), "Konan", "$deps/$name"))
        }
    }
}

private fun cli(root: String) = entries(root).mapNotNull { name ->
    val version = name.removePrefix("kotlin-cli-")
    val path = "$root/$name"
    if (version != name && version.firstOrNull()?.isDigit() == true &&
        present("$path/.flag") && present("$path/bin/launcher.sh")
    ) Installation("Kotlin Toolchain", version, "Kotlin CLI", path) else null
}

private fun compilers(root: String, gradle: Boolean) = entries(root).mapNotNull { version ->
    val dir = "$root/$version"
    val jar = "kotlin-compiler-embeddable-$version.jar"
    val found = if (gradle) entries(dir).any { present("$dir/$it/$jar") } else present("$dir/$jar")
    if (found) Installation("Kotlin compiler", version, if (gradle) "Gradle" else "Kotlin Toolchain", dir) else null
}

private fun jsTool(tool: String, prefix: String, binary: String): (String) -> List<Installation> = { root ->
    entries(root).mapNotNull { name ->
        val path = "$root/$name"
        if (name.startsWith(prefix) && present("$path.hash") && present("$path/$binary")) {
            Installation(tool, name.removePrefix(prefix).substringBefore('-'), "Gradle", path, "$path.hash")
        } else null
    }
}

private fun jdk(dir: String, source: String): Installation? {
    val homes = listOf(dir, "$dir/Contents/Home") + entries(dir).map { "$dir/$it/Contents/Home" }
    val home = homes.firstOrNull { present("$it/bin/javac") } ?: return null
    val release = read("$home/release").orEmpty().lines()
    fun field(key: String) = release.firstOrNull { it.startsWith("$key=") }?.substringAfter('=')?.trim('"')
    val version = field("JAVA_VERSION") ?: read("$home/version.txt")?.trim() ?: return null
    val tool = field("IMPLEMENTOR")?.let { "JDK · $it" } ?: "JDK"
    return Installation(tool, version, source, dir)
}

private fun gradleJdks(root: String) = entries(root).mapNotNull {
    val dir = "$root/$it"
    if (present("$dir/provisioned.ok") || present("$dir/.ready")) jdk(dir, "Gradle") else null
}

private val extractedNative = Regex("""kotlin-native-prebuilt-(.+)-macos-(?:aarch64|x86_64)""")

private fun extracts(root: String) = buildList {
    for (name in entries(root)) {
        val path = "$root/$name"
        if (!name.endsWith(".d") || !present("$path.flag")) continue
        val archive = name.substringAfter('-').substringBefore(".tar.gz").substringBefore(".zip")
        val version = extractedNative.matchEntire(archive)?.groupValues?.get(1)
            ?: native.matchEntire(archive)?.groupValues?.get(1)
        val gradle = distribution.matchEntire(archive)?.groupValues?.get(1)
        val source = "Kotlin Toolchain"
        val item = when {
            version != null && present("$path/bin/konanc") -> Installation("Kotlin/Native", version, source, path)
            gradle != null && present("$path/bin/gradle") -> Installation("Gradle", gradle, source, path)
            archive.startsWith("node-v") && present("$path/bin/node") ->
                Installation("Node.js", archive.removePrefix("node-v").substringBefore('-'), source, path)
            archive.contains("jdk", ignoreCase = true) -> jdk(path, source)
            else -> null
        }
        if (item != null) add(item.copy(marker = "$path.flag"))
    }
}

private val sdkNames = mapOf(
    "java" to "JDK", "gradle" to "Gradle", "kotlin" to "Kotlin", "kotlintoolchain" to "Kotlin Toolchain",
    "maven" to "Maven", "visualvm" to "VisualVM",
)
private val launchers = mapOf("kotlintoolchain" to "kotlin", "kotlin" to "kotlinc", "maven" to "mvn")

private fun candidates(root: String) = buildList {
    for (tool in entries(root)) {
        for (version in entries("$root/$tool")) {
            if (version == "current") continue
            val path = "$root/$tool/$version"
            val bin = "$path/bin"
            val launcher = launchers[tool] ?: tool
            if (present("$bin/$launcher") || (tool !in sdkNames && entries(bin).any { files.isExecutableFileAtPath("$bin/$it") })) {
                add(Installation(sdkNames[tool] ?: tool, version, sdkman, path))
            }
        }
    }
}
