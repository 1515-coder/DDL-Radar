#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
sdk=${1:-iphonesimulator}
case "$sdk" in
    iphonesimulator) dest="generic/platform=iOS Simulator"; folder=Simulator; flags=CODE_SIGN_IDENTITY=-;;
    iphoneos) dest="generic/platform=iOS"; folder=Unsigned; flags=CODE_SIGNING_ALLOWED=NO;;
    *) exit 2;;
esac
xcodebuild -project apple/DDLRadar.xcodeproj -scheme DDLRadar -configuration Release -destination "$dest" -derivedDataPath build/ios "$flags" build
mkdir -p "dist/$folder"
ditto "build/ios/Build/Products/Release-$sdk/DDLRadar.app" "dist/$folder/DDLRadar.app"
