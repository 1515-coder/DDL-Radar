#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/../.."
source .venv/bin/activate
mkdir -p build/mac-web
cp web/{index.html,app.js,styles.css} build/mac-web/
cp apple/ios/Assets.xcassets/AppIcon.appiconset/Radar.png build/mac-web/
cat apple/mac/mac.css >> build/mac-web/styles.css
sed -i '' -e 's/avatar.jpg/Radar.png/g' -e 's|image/jpeg|image/png|' \
    -e 's|<div class="account-icon" aria-hidden="true"><img src="Radar.png" alt="">|&DDL Radar|' build/mac-web/index.html
sed -i '' '/$("#unlockButton").textContent = security.configured/a\
  $("#accountTitle").textContent = !locked ? "选择账号" : security.configured ? "解锁本地数据" : "设置加密密码";\
  $(".account-note").textContent = locked ? "用软件密码保护本机的账号和登录状态。" : "登录状态已加密保存在本机。";
 /$("#masterPassword").value = "";/a\
  $("#accountTitle").textContent = "选择账号";\
  $(".account-note").textContent = "登录状态已加密保存在本机。";
' build/mac-web/app.js
pyinstaller -y apple/mac/Radar.spec
codesign --verify --deep --strict "dist/DDL Radar.app"
