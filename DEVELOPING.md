# Building Kuatu

Install Xcode with Icon Composer support and select it as the active developer directory. Run the following from the repository root. The first command builds the Kinetica dependencies locally. Repeat it when the framework patch or pinned revision changes.

```sh
./local-kinetica.sh
./package.sh
open build/Kuatu.app
```

## Development and testing

Kuatu uses Kotlin/Native 2.5.0 and Kinetica AppKit. [The bootstrap script](local-kinetica.sh) fetches a pinned public revision of [Kinetica](https://github.com/Heapy/kinetica), applies [Kuatu’s Kotlin 2.5 and AppKit changes](patches/kinetica.patch) in a fresh directory under `build/`, and publishes Kuatu-specific artifacts to Maven Local.

```sh
./kotlin test
./package.sh debug
build/Kuatu.app/Contents/MacOS/Kuatu --list
```

The bundle is ad hoc signed for local use. The bare `.kexe` can display the inventory, but macOS notifications require the app bundle.

## License

[Apache License 2.0](LICENSE). The Kinetica patch modifies Apache-2.0-licensed code from Heapy. The Kotlin toolchain wrapper is distributed under Apache 2.0 by JetBrains and contributors.
