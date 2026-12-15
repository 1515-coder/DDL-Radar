from pathlib import Path

root = Path(SPECPATH).parents[1]
icon = str(root / "apple/mac/Radar.icns")
name = "DDL Radar"
a = Analysis(
    [str(root / "launcher.py")],
    pathex=[str(root / "src")],
    datas=[(str(root / "build/mac-web"), "web")],
    hiddenimports=["webview.platforms.cocoa", "Security"],
)
pyz = PYZ(a.pure)
exe = EXE(pyz, a.scripts, [], name=name, exclude_binaries=True, console=False, icon=icon)
coll = COLLECT(exe, a.binaries, a.datas, name=name)
app = BUNDLE(
    coll,
    name=name + ".app",
    icon=icon,
    bundle_identifier="cn.ddlradar.desktop",
    version="1.0.5",
    info_plist={"CFBundleVersion": "1", "CFBundleDevelopmentRegion": "zh_CN"},
)
