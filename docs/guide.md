# Using Kuatu

## Watching for new installations

Choose **Enable Notifications** for macOS banners. Closing the window keeps the watcher running. Click the eye in the menu bar to reopen it. ⌘Q stops watching.

The first scan silently records installed versions. A new combination of tool, version and source triggers one alert, even for an older version. Repeat downloads into the same cache stay quiet. Kuatu checks for changes made while it was closed on the next launch. **New** lists unacknowledged installations that are still present. History stays in the app's local preferences.

Expand a tool to inspect versions and reveal a selected installation in Finder. Search expands matching groups. **Size** reports allocated bytes under each installation directory, skipping symlinks. Group totals sum the displayed installations. Shared APFS blocks can make totals larger than the space recoverable by deleting files. **Scan Now** (⌘R) remeasures existing directories.

## Cleanup

Drag versions or whole tools from **Installations** or **New** into the bucket below the table. Group actions include only matching rows in the current view. The bucket persists across launches.

| Action | Shortcut |
| --- | --- |
| Select multiple rows | Shift-click a range or ⌘-click individual rows |
| Add to the bucket | Delete or ⌘Delete in the inventory |
| Remove from the bucket without changing files | Delete or ⌘Delete in the bucket |
| Expand a group, reveal an installation in Finder or inspect a statistics row | Return or double-click |
| Copy paths or statistics rows | ⌘C |
| Filter tools or watched folders | ⌘F |

Right-click a row for available actions. Click a column header to sort. **Statistics** opens with the largest **On disk** totals first. Double-click a tool to see just its installations, or type an exact filter such as `tool:Kotlin`.

Review paths and estimated sizes in **Bucket**. Stop builds using the selected tools before confirming **Move to Trash**. Kuatu rechecks folder identities, skips linked folders and current SDKMAN versions, and leaves failed moves queued with a reason. It also moves matching external download markers when present. To restore an installation, restore its marker too. Kuatu never empties Trash.

**Statistics** shows current disk usage and locally recorded totals per tool. Each newly detected version counts once per source. Cleanup tracks successful moves, allocated bytes moved, issues and the last successful cleanup date. Moving files to Trash alone does not reclaim the reported space.

## Coverage

**Watched folders** shows the resolved paths and access status. Kuatu coalesces macOS filesystem events and reconciles every five minutes, or every 15 seconds if FSEvents cannot start. It never runs cached binaries.

| Default location | Detection |
| --- | --- |
| `~/.gradle/wrapper/dists` | Gradle bin and all distributions with a matching ZIP completion marker and launcher |
| `~/.gradle/jdks` | Provisioned JDKs with javac and version metadata |
| `~/.gradle/{nodejs,yarn,binaryen,wasmtime}` | Kotlin JS and Wasm tools with a hash marker and launcher |
| `~/.konan` | Provisioned Kotlin/Native distributions and LLVM entries in `dependencies/.extracted` |
| `~/Library/Caches/JetBrains/Kotlin/{cli,extract.cache}` | Completed Kotlin CLI, Native, Gradle, JDK and Node.js extracts |
| Gradle modules and Kotlin Toolchain Maven caches | Versioned `kotlin-compiler-embeddable` JARs |
| `~/.sdkman/candidates` | Installed candidates with launchers, excluding `current` |

For nonstandard paths, launch `/Applications/Kuatu.app/Contents/MacOS/Kuatu` with the relevant absolute paths in its environment. Kuatu reads `GRADLE_USER_HOME`, `KONAN_DATA_DIR`, `KOTLIN_CLI_BOOTSTRAP_CACHE_DIR`, `KOTLIN_SHARED_CACHE_DIR`, `SDKMAN_DIR` and `SDKMAN_CANDIDATES_DIR`. Finder launches generally lack shell overrides.
