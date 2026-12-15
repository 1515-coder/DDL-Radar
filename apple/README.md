# DDL Radar · macOS 与 iOS

macOS 复用 Windows 桌面流程；iOS 使用 SwiftUI，按 Android 的移动端流程组织待办、日历和课程。请从源码[构建](#构建与检查)，首次使用时登录自己的教学平台。

## macOS · 桌面流程

- 已在 Apple Silicon 上验证构建。需要安装 Google Chrome。首次设置的是 DDL Radar 本地加密密码；教学平台密码只输入到对应的登录页。若重新构建后系统询问钥匙串访问，先核对应用来源。
- 选择本地账号及平台，在独立的 Chrome 配置中登录，回到程序点「我已完成认证」。延河和智园可能需要分别确认。
- 复用原桌面 Python 采集、资料、导出与 Web 界面。macOS 构建阶段单独应用样式，保留平台/学期选择、列表、日历、公告、课程内容、资料下载与 Excel、CSV、JSON 导出。
- 数据根目录为 `~/Library/Application Support/DDL Radar/`。账号表和浏览器归档由钥匙串设备密钥及软件密码保护。课程快照、下载及导出仍为普通本地文件。登录状态不从 Windows 迁移。
- [构建脚本](mac/build.sh) 生成本机临时签名的应用，未做 Developer ID 签名或公证。

## iOS · iPhone / iPad，最低 17.0

- [打开 Xcode 工程](DDLRadar.xcodeproj)，选择 DDLRadar scheme。模拟器可直接运行。真实设备需要在应用 target 的 Signing & Capabilities 选择自己的 Team；若标识冲突，替换 Bundle Identifier 后再运行。脚本生成的 `dist/Unsigned/DDLRadar.app` 没有设备签名，不能直接安装。
- 在「平台登录与同步」登录，进入课程或首页后点「我已完成认证」。轻点更新，长按完整检查。延河认证后若智园不可用，会继续显示智园登录页。任务和日历按北京时间显示。
- 待办按时间、平台或全部查看。任务详情保留备注、四级紧急程度、手动时间、忽略/恢复与本地完成。日历圆点显示当天最高优先级。课程可按名称、学校和学期搜索。
- 左上角进入个人资料、课程资料下载或平台设置。可从课程详情下载单门资料，批量下载可按课程或资料时间勾选。默认保存至「文件」中本机的 DDL Radar 目录，也可选文件夹。
- 登录页使用临时 WKWebView；验证后将会话和缓存加密存入 Application Support，密钥放入本机钥匙串。同步密码额外保护会话，启用时暂停启动自动更新。48 小时提醒仅在应用内显示。移动端沿用单个当前本地账户，不启用账户切换。

## 构建与检查

从仓库根目录运行。Xcode 工程已生成，只有改动 project.yml 或增减源文件后才需要在 apple 目录运行 xcodegen generate。图标源文件为 [Icon.swift](Icon.swift)。

```bash
# macOS：使用 Python 3.12、uv
uv venv --python 3.12
uv pip install -r apple/mac/requirements.txt pytest
PYTHONPATH=src .venv/bin/python apple/checks/desktop.py
apple/mac/build.sh
open "dist/DDL Radar.app"

# iOS：验证环境：Xcode 27.2 和 iOS 26.4 模拟器
apple/build-ios.sh iphonesimulator
apple/build-ios.sh iphoneos
xcodebuild test -project apple/DDLRadar.xcodeproj -scheme DDLRadar \
  -destination 'platform=iOS Simulator,name=iPhone 17 Pro' \
  -derivedDataPath build/ios -parallel-testing-enabled NO
```

桌面离线脚本使用临时用户目录和随机测试密钥，验证解锁、账号、三种导出、错钥恢复和同步失败状态。它不读写个人钥匙串。iOS 测试使用模拟响应覆盖 MOOC 离线、延河数据异常时回退、智园任务合并、零分提交及界面导航。测试目标请在空白模拟器中运行。

## 实机核对

在自己的网络环境登录平台，核对当前学期课程、已提交与未提交任务、截止时间及一份有下载权限的资料。模拟响应无法覆盖学校认证页或平台接口的实时变化。请勿将登录状态、课程快照、签名文件和构建产物提交到仓库。
