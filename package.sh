#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"
variant=${1:-release}
case "$variant" in
  release) task=Release ;;
  debug) task=Debug ;;
  *) echo "Usage: $0 [release|debug]" >&2; exit 2 ;;
esac
./kotlin build -v "$variant"
app=build/Kuatu.app
mkdir -p "$app/Contents/MacOS" "$app/Contents/Resources" build/icon
cp "build/tasks/_kuatu_linkMacosArm64$task/kuatu.kexe" "$app/Contents/MacOS/Kuatu.new"
mv -f "$app/Contents/MacOS/Kuatu.new" "$app/Contents/MacOS/Kuatu"
xcrun actool Kuatu.icon --compile build/icon --app-icon Kuatu --platform macosx \
    --target-device mac --minimum-deployment-target 12.0 --output-partial-info-plist build/icon/info.plist
cp build/icon/Assets.car build/icon/Kuatu.icns "$app/Contents/Resources/"
cat > "$app/Contents/Info.plist" <<'PLIST'
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
  <key>CFBundleExecutable</key><string>Kuatu</string>
  <key>CFBundleIdentifier</key><string>io.heapy.kuatu</string>
  <key>CFBundleName</key><string>Kuatu</string>
  <key>CFBundlePackageType</key><string>APPL</string>
  <key>CFBundleVersion</key><string>5</string>
  <key>CFBundleShortVersionString</key><string>0.3.2</string>
  <key>NSPrincipalClass</key><string>NSApplication</string>
  <key>NSHighResolutionCapable</key><true/>
</dict></plist>
PLIST
/usr/libexec/PlistBuddy -c 'Merge build/icon/info.plist' "$app/Contents/Info.plist"
plutil -lint "$app/Contents/Info.plist"
codesign --force --sign - "$app"
codesign --verify --strict "$app"
echo "$PWD/$app"
