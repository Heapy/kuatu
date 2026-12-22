package io.heapy.kuatu

import io.heapy.kinetica.appkit.OutlineSort
import kotlinx.serialization.json.Json
import platform.CoreFoundation.*
import platform.Foundation.*
import platform.posix.link
import platform.posix.symlink
import kotlin.test.*

private class Fixture {
    val root = NSTemporaryDirectory().trimEnd('/') + "/kuatu-" + NSUUID().UUIDString
    val paths = caches(root, emptyMap<String, String>())
    val files = NSFileManager.defaultManager
    fun scan() = inventory(paths).installations
    fun make(relative: String, data: String = "") {
        val path = "$root/$relative"
        check(files.createDirectoryAtPath(path.substringBeforeLast('/'), true, null, null))
        check(files.createFileAtPath(path, NSString.create(string = data).dataUsingEncoding(NSUTF8StringEncoding), null))
    }
}

private fun fixture(check: Fixture.() -> Unit) {
    val fixture = Fixture()
    try {
        fixture.check()
    } finally {
        fixture.files.removeItemAtPath(fixture.root, null)
    }
}

class KuatuTest {
    @Test fun changingSelectionReusesRowsAndRefreshReplacesThem() {
        val item = Installation("Gradle", "9", "Gradle Wrapper", "/gradle")
        val current = Snapshot(Inventory(listOf(item), emptySet(), emptySet()))
        val state = TableState()
        val inputs = TableInputs(current, Cleanup(), null, Page.Tools, expanded = setOf("tool/Gradle"))
        val first = state.project(inputs) { toolsTable(current, false, "", null, inputs.expanded) }
        val revision = state.revision
        state.selection.value = setOf(item.path)
        val selected = state.project(inputs) { error("Selection must reuse the existing rows") }
        assertSame(first.rows, selected.rows)
        assertEquals(setOf(item.path), selected.selectedKeys)
        assertEquals(revision + 1, state.revision)
        assertSame(selected, state.project(inputs) { error("Unchanged inputs") })
        assertEquals(revision + 1, state.revision)
        val refreshed = current.copy(sizes = mapOf(item.path to 8192L))
        val updated = state.project(inputs.copy(snapshot = refreshed)) {
            toolsTable(refreshed, false, "", null, inputs.expanded)
        }
        assertEquals(formatSize(8192L), updated.rows.single().cells.getValue("size").text)
        assertEquals(setOf(item.path), updated.selectedKeys)
        val hidden = state.project(inputs.copy(expanded = emptySet())) {
            toolsTable(current, false, "", null, emptySet())
        }
        assertEquals(emptySet(), hidden.selectedKeys)
    }

    @Test fun filteredGroupSelectionIncludesOnlyMatchingVersionsOnce() {
        val items = listOf(
            Installation("Gradle", "8.9", "SDKMAN!", "/a"),
            Installation("Gradle", "9.2", "SDKMAN!", "/b"),
            Installation("Gradle", "9.3", "SDKMAN!", "/c"),
        )
        val current = Snapshot(Inventory(items, emptySet(), emptySet()))
        val table = toolsTable(current, false, "9.", null, null)
        val keys = setOf("tool/Gradle", "/a", "/b")
        assertEquals(setOf("tool/Gradle", "/b"), table.visibleSelection(keys))
        assertEquals(setOf("/b", "/c"), table.pathsFor(keys))
        val collapsed = table.copy(expandedKeys = emptySet())
        assertTrue(collapsed.pathsFor(setOf("/b")).isEmpty())
        assertEquals(setOf("/b", "/c"), collapsed.pathsFor(keys))
        assertTrue(statsTable(Cleanup(), current, null).pathsFor(setOf("stats/Gradle")).isEmpty())
    }

    @Test fun dropsRejectChangedMissingProtectedAndAlreadyStagedInstallations() {
        val a = Installation("Gradle", "9.2", "SDKMAN!", "/a", identity = "1")
        val b = a.copy(path = "/b")
        val c = a.copy(path = "/c", protection = "Current version")
        val d = a.copy(path = "/d", identity = null)
        val e = a.copy(path = "/e")
        val current = listOf(a, b, c, d, e.copy(identity = "2"))
        val dragged = listOf(a, a, b, c, d, e, a.copy(path = "/gone"))
        assertEquals(listOf(a), eligibleDrop(dragged, current, setOf("/b")))
        val picked = selection(setOf("/a", "/b", "/c", "/d"), current, setOf("/b"))
        assertEquals(listOf(a), picked.available)
        assertEquals(setOf("/b"), picked.queued)
    }

    @Test fun completions() = fixture {
        val wrapper = ".gradle/wrapper/dists/gradle-9.2-rc-1-all/hash"
        val konan = ".konan/kotlin-native-prebuilt-macos-aarch64-2.5.0"
        val cli = "Library/Caches/JetBrains/Kotlin/cli/kotlin-cli-0.15.0"
        val extract = "Library/Caches/JetBrains/Kotlin/extract.cache/123-kotlin-native-prebuilt-2.4.10-macos-aarch64.tar.gz.678.d"
        make("$wrapper/gradle-9.2-rc-1/bin/gradle")
        make("$wrapper/gradle-9.2-rc-1-all.zip.lck")
        make("$konan/bin/konanc")
        make("$cli/bin/launcher.sh")
        make("$extract/bin/konanc")
        assertTrue(scan().isEmpty())
        make("$wrapper/gradle-9.2-rc-1-all.zip.ok")
        make("$konan/provisioned.ok")
        make("$cli/.flag")
        make("$extract.flag")
        assertEquals(setOf("Gradle 9.2-rc-1", "Kotlin/Native 2.5.0", "Kotlin Toolchain 0.15.0",
            "Kotlin/Native 2.4.10"), scan().map { it.title }.toSet())
    }

    @Test fun sdkman() = fixture {
        val sdk = ".sdkman/candidates"
        make("$sdk/kotlin/2.5.0/bin/kotlinc")
        make("$sdk/kotlintoolchain/0.15.0/bin/kotlin")
        make("$sdk/java/21-tem/bin/java")
        make("$sdk/gradle/9.9.4/NOTICE")
        assertEquals(0, symlink("2.5.0", "$root/$sdk/kotlin/current"))
        assertEquals(setOf("Kotlin 2.5.0", "Kotlin Toolchain 0.15.0", "JDK 21-tem"), scan().map { it.title }.toSet())
    }

    @Test fun secondaryTools() = fixture {
        val compiler = "kotlin-compiler-embeddable"
        val base = ".gradle/caches/modules-2/files-2.1/org.jetbrains.kotlin/$compiler"
        make("$base/2.4/hash/$compiler-2.4.pom")
        make("$base/2.5/hash/$compiler-2.5.jar")
        make(".gradle/jdks/tem/.ready")
        make(".gradle/jdks/tem/jdk/Contents/Home/bin/javac")
        make(".gradle/jdks/tem/jdk/Contents/Home/release", "JAVA_VERSION=\"21.0.5\"\n")
        make(".gradle/yarn/yarn-v1.2.hash")
        make(".gradle/yarn/yarn-v1.2/bin/yarn")
        make(".konan/dependencies/llvm-21/bin/clang")
        make(".konan/dependencies/.extracted", "llvm-21\nllvm-22")
        assertEquals(setOf("Kotlin compiler 2.5", "JDK 21.0.5", "Yarn 1.2", "LLVM 21"), scan().map { it.title }.toSet())
    }

    @Test fun newMeansPreviouslyUnseenEvenForOlderVersions() {
        val current = Installation("Gradle", "9", "Gradle Wrapper", "/9")
        val old = current.copy(version = "8", path = "/8")
        val first = reconcile(null, listOf(current))
        assertTrue(first.additions.isEmpty())
        val update = reconcile(first.history, listOf(current, old, old.copy(path = "/other")))
        assertEquals(listOf(old.id), update.additions.map { it.id })
        assertEquals(setOf(old.id), update.history.unread)
        val removed = reconcile(update.history, listOf(current))
        assertTrue(removed.history.unread.isEmpty())
        assertTrue(reconcile(removed.history, listOf(old)).additions.isEmpty())
        assertEquals(1, reconcile(removed.history, listOf(old.copy(source = "SDKMAN!"))).additions.size)
    }

    @Test fun switchingToFoldersNeverUsesToolColumns() {
        val locations = caches("/tmp/test", emptyMap<String, String>())
        for (sort in listOf(null, OutlineSort("tool"), OutlineSort("size"), OutlineSort("status"))) {
            val table = foldersTable(locations, null, "", sort)
            table.validate()
            assertEquals(locations.size, table.rows.size)
        }
    }

    @Test fun sharedRootsHaveOneFolderRowAndRootOnlyOverridesFallBack() = fixture {
        val locations = caches(root, mapOf(
            "KONAN_DATA_DIR" to "$root/shared/",
            "SDKMAN_CANDIDATES_DIR" to "$root/shared",
            "KOTLIN_CLI_BOOTSTRAP_CACHE_DIR" to "///",
        ))
        make("shared/kotlin/2.5/bin/kotlinc")
        val scan = inventory(locations)
        assertEquals("Kotlin", scan.installations.single().tool)
        val table = foldersTable(locations, scan, "", null)
        table.validate()
        val shared = table.rows.single { it.key == "$root/shared" }
        assertEquals("Konan, SDKMAN!", shared.cells.getValue("source").text)
        assertTrue(table.rows.any { it.key == "$root/Library/Caches/JetBrains/Kotlin/cli" })
    }

    @Test fun groupedSizesAndNaturalVersionOrder() {
        val items = listOf(Installation("Gradle", "8.9", "Gradle Wrapper", "/a"),
            Installation("Gradle", "8.10", "SDKMAN!", "/b"), Installation("Kotlin", "2", "SDKMAN!", "/c"))
        val snapshot = Snapshot(Inventory(items, emptySet(), emptySet()), sizes = mapOf("/a" to 200L, "/b" to 5L, "/c" to 45L))
        val table = toolsTable(snapshot, false, "", null, null)
        table.validate()
        assertEquals(2, table.rows.size)
        assertEquals(listOf("/b", "/a"), table.rows.first().children.map { it.key })
        assertEquals(formatSize(205), table.rows.first().cells["size"]?.text)
        val sorted = toolsTable(snapshot, false, "", OutlineSort("size", true), null)
        assertEquals("tool/Kotlin", sorted.rows.first().key)
        val filtered = toolsTable(snapshot, false, "sdkman", OutlineSort("status"), null)
        filtered.validate()
        assertEquals(2, filtered.expandedKeys.size)
        assertEquals(formatSize(5), filtered.rows.first().cells["size"]?.text)
    }

    @Test fun sizesExpireOnReplacementOrFailedMeasurement() {
        val item = Installation("Gradle", "8.9", "SDKMAN!", "/a", identity = "original")
        val retry = item.copy(path = "/b")
        val original = Inventory(listOf(item, retry), emptySet(), emptySet())
        val state = Snapshot(original, sizes = mapOf("/a" to 10L, "/b" to null))
        assertEquals(mapOf<String, Long?>("/a" to 10L), state.retainedSizes(original))
        val replaced = original.copy(installations = listOf(item.copy(identity = "replacement"), retry))
        assertTrue(state.retainedSizes(replaced).isEmpty())
    }

    @Test fun statisticsFilterMatchesOnlyOneTool() {
        val items = listOf(
            Installation("Kotlin", "2.5", "SDKMAN!", "/a"),
            Installation("Kotlin/Native", "2.5", "Konan", "/b"),
            Installation("Gradle", "9", "Kotlin Toolchain", "/c"),
        )
        val state = Snapshot(Inventory(items, emptySet(), emptySet()))
        assertEquals(3, toolsTable(state, false, "Kotlin", null, null).rows.size)
        val table = toolsTable(state, false, "tool:Kotlin", null, null)
        assertEquals("tool/Kotlin", table.rows.single().key)
        assertEquals(setOf("tool/Kotlin"), table.expandedKeys)
    }

    @Test fun sizesIgnoreLinks() = fixture {
        make("tool/file", "x".repeat(8192))
        val size = assertNotNull(allocatedBytes("$root/tool"))
        assertTrue(size >= 8192)
        assertEquals(0, link("$root/tool/file", "$root/tool/file2"))
        assertEquals(0, symlink("..", "$root/tool/loop"))
        assertEquals(size, allocatedBytes("$root/tool"))
        assertNull(allocatedBytes("$root/gone"))
    }

    @Test fun observesRealFilesystemEvents() = fixture {
        make(".sdkman/candidates/gradle/current/NOTICE")
        var observed = false
        val stream = assertNotNull(watch(paths.map { it.path }) { observed = scan().any { it.title == "Gradle 8.12" } })
        try {
            make(".sdkman/candidates/gradle/8.12/bin/gradle")
            val deadline = CFAbsoluteTimeGetCurrent() + 8.0
            while (!observed && CFAbsoluteTimeGetCurrent() < deadline) {
                CFRunLoopRunInMode(kCFRunLoopDefaultMode, 0.05, false)
            }
            assertTrue(observed, "FSEvents did not report the new candidate")
        } finally {
            stream.close()
        }
    }
    @Test fun bucketIsPersistentReversibleAndSkipsCurrentSdk() = fixture {
        val sdk = ".sdkman/candidates/java"
        make("$sdk/21/bin/java")
        make("$sdk/17/bin/java")
        assertEquals(0, symlink("21", "$root/$sdk/current"))
        val items = scan()
        val state = Cleanup().add(items).add(items)
        assertEquals("17", state.bucket.values.single().version)
        val restored = Json.decodeFromString<Cleanup>(Json.encodeToString(state))
        assertEquals(state, restored)
        assertEquals(Cleanup(), restored.unstage(restored.bucket.keys))
        assertEquals(items.toSet(), scan().toSet())
    }

    @Test fun refusesNewCurrentAndReplacedInstallations() = fixture {
        val sdk = ".sdkman/candidates/java"
        make("$sdk/17/bin/java")
        make("$sdk/21/bin/java")
        val staged = scan()
        assertEquals(0, symlink("$root/$sdk/17", "$root/$sdk/current"))
        assertTrue(files.moveItemAtPath("$root/$sdk/21", "$root/old", null))
        make("$sdk/21/bin/java")
        for (item in staged) {
            val result = trashInstallation(item, paths) { error("Unexpected move of $it") }
            assertFalse(result.moved)
            assertNotNull(result.error)
        }
    }

    @Test fun currentLocalAliasesProtectPhysicalInstallationsAcrossManagers() = fixture {
        val wrapper = ".gradle/wrapper/dists/gradle-8.10-bin/hash"
        make("$wrapper/gradle-8.10/bin/gradle")
        make("$wrapper/gradle-8.10-bin.zip.ok")
        val home = ".gradle/jdks/tem/jdk/Contents/Home"
        make(".gradle/jdks/tem/.ready")
        make("$home/bin/javac")
        make("$home/bin/java")
        make("$home/release", "JAVA_VERSION=\"21\"")
        val staged = Cleanup().add(scan()).bucket
        assertEquals(2, staged.size)
        for ((tool, target) in mapOf("gradle" to "$wrapper/gradle-8.10", "java" to home)) {
            val sdk = ".sdkman/candidates/$tool"
            make("$sdk/.placeholder")
            assertEquals(0, symlink("$root/$target", "$root/$sdk/local"))
            assertEquals(0, symlink("local", "$root/$sdk/current"))
        }
        val items = scan()
        assertTrue(Cleanup().add(items).bucket.isEmpty())
        for (item in staged.values) {
            assertEquals("Current SDKMAN! version", items.single { it.path == item.path }.protection)
            assertFalse(trashInstallation(item, paths) { error("Unexpected move of $it") }.moved)
        }
    }

    @Test fun linkedCandidatesAreNeverTargets() = fixture {
        make("external/3/bin/gradle")
        make(".sdkman/candidates/NOTICE")
        assertEquals(0, symlink("$root/external", "$root/.sdkman/candidates/gradle"))
        val item = scan().single()
        assertNotNull(item.protection)
        assertTrue(Cleanup().add(listOf(item)).bucket.isEmpty())
        assertFalse(trashInstallation(item, paths) { error("Unexpected move of $it") }.moved)
    }

    @Test fun completedMoveIncludesOnlyMatchingMarker() = fixture {
        val wrapper = ".gradle/wrapper/dists/gradle-8.10-bin/hash"
        make("$wrapper/gradle-8.10/bin/gradle", "launcher")
        make("$wrapper/gradle-8.10-bin.zip.ok")
        make("$wrapper/gradle-8.10-bin.zip.lck")
        val item = scan().single()
        val moved = mutableListOf<String>()
        val result = trashInstallation(item, paths) {
            moved += it
            assertTrue(files.moveItemAtPath(it, "$root/moved-${moved.size}", null))
            null
        }
        assertTrue(result.moved)
        assertNull(result.error)
        assertTrue(result.bytes > 0L)
        assertEquals(listOf(item.path, item.marker), moved)
        assertTrue(files.fileExistsAtPath("$root/$wrapper/gradle-8.10-bin.zip.lck"))
        assertTrue(scan().isEmpty())
    }

    @Test fun failedItemsStayQueuedAndStatisticsCountOnlyMovedBytes() = fixture {
        make(".sdkman/candidates/kotlin/2.5/bin/kotlinc")
        make(".sdkman/candidates/kotlin/2.4/bin/kotlinc")
        val items = scan()
        val failed = trashInstallation(items[0], paths) { "Could not move" }
        val state = Cleanup().add(items).detected(items)
            .record(items[0], failed, "2026-01-01")
            .record(items[1], TrashResult(true, 8192), "2026-01-02")
        assertEquals(items[0], state.bucket.values.single())
        assertEquals("Could not move", state.failures[items[0].path])
        assertEquals(ToolStats(2, 1, 8192L, 1, "2026-01-02"), state.stats.getValue("Kotlin"))
        val snapshot = Snapshot(inventory(paths))
        for (sort in listOf(null, OutlineSort("tool"), OutlineSort("bytes"), OutlineSort("size"))) {
            bucketTable(state, snapshot, sort).validate()
            statsTable(state, snapshot, sort).validate()
        }
        assertEquals(state, Json.decodeFromString<Cleanup>(Json.encodeToString(state)))
    }

    @Test fun statisticsDefaultToLargestToolTotalAndRespectManualSort() {
        val items = listOf(
            Installation("Gradle", "9", "Gradle Wrapper", "/gradle"),
            Installation("Kotlin", "2.4", "SDKMAN!", "/k1"),
            Installation("Kotlin", "2.5", "SDKMAN!", "/k2"),
        )
        val snapshot = Snapshot(Inventory(items, emptySet(), emptySet()),
            sizes = mapOf("/gradle" to 900L, "/k1" to 600L, "/k2" to 500L))
        val table = statsTable(Cleanup(), snapshot, null)
        assertEquals(OutlineSort("current", ascending = false), table.sort)
        assertEquals(listOf("stats/Kotlin", "stats/Gradle"), table.rows.map { it.key })
        val ascending = statsTable(Cleanup(), snapshot, OutlineSort("current", ascending = true))
        assertEquals("stats/Gradle", ascending.rows.first().key)
    }

    @Test fun jdkSelectionCoversWholeInstall() = fixture {
        val dir = ".gradle/jdks/tem"
        make("$dir/.ready")
        make("$dir/jdk/Contents/Home/bin/javac")
        make("$dir/jdk/Contents/Home/release", "JAVA_VERSION=\"21\"")
        assertEquals("$root/$dir", scan().single().path)
    }
}
