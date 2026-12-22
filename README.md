# <img src="Artwork/Kuatu.png" alt="" width="48" height="48" align="absmiddle"> Kuatu

**See what your builds leave behind.**

Kuatu watches Gradle, Kotlin, Kotlin/Native and JDK installations from your Mac’s menu bar. Find out when a new version lands, see how much space it takes and choose which versions to keep.

**[Download Kuatu 0.3.2 for Mac](https://github.com/Heapy/kuatu/releases/download/v0.3.2/Kuatu-0.3.2-macos-arm64.zip)**\
Apple Silicon · macOS 12+ · Notarized

Prefer Homebrew? Run these commands in Terminal.

```sh
brew tap heapy/tap
brew install --cask kuatu
open -a Kuatu
```

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="Artwork/Kuatu-Installations-Dark.png">
  <img src="Artwork/Kuatu-Installations.png" width="100%" alt="Kuatu showing three Gradle versions, three Kotlin/Native versions and 1.22 GB of older installations queued for cleanup">
</picture>

## Catch unexpected downloads

Check out an old branch and your next build might pull in another Gradle distribution. Kuatu quietly records what’s already installed, then alerts you the first time a version appears from each source. Open **New** to catch up on installations you missed while Kuatu was closed.

## Find out where the space went

**Statistics** ranks tools by disk usage. Double-click a tool to compare versions, installation sources and sizes. Spot the same Gradle version in both the wrapper cache and SDKMAN!, then reveal either copy in Finder.

## Review before you remove

Drag old versions into the **Bucket** to see their combined size. Your picks stay there across launches. Kuatu moves files to Trash only after you confirm, and skips linked folders and active SDKMAN! versions.
