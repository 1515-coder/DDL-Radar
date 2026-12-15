// Run from the repository root with swift apple/Icon.swift
import AppKit

func draw(_ size: Int, mac: Bool) throws -> Data {
    let bitmap = NSBitmapImageRep(
        bitmapDataPlanes: nil, pixelsWide: size, pixelsHigh: size, bitsPerSample: 8,
        samplesPerPixel: 4, hasAlpha: true, isPlanar: false, colorSpaceName: .deviceRGB, bytesPerRow: 0,
        bitsPerPixel: 0)!
    NSGraphicsContext.current = NSGraphicsContext(bitmapImageRep: bitmap)
    let c = NSGraphicsContext.current!.cgContext
    let scale = CGFloat(size) / 1024
    c.scaleBy(x: scale, y: scale)
    if mac {
        c.translateBy(x: 100, y: 100)
        c.scaleBy(x: 0.805, y: 0.805)
        c.addPath(
            CGPath(
                roundedRect: CGRect(x: 0, y: 0, width: 1024, height: 1024), cornerWidth: 224, cornerHeight: 224,
                transform: nil))
        c.clip()
    }
    let mint = NSColor(srgbRed: 0.32, green: 1, blue: 0.8, alpha: 1)
    let bg = NSGradient(
        starting: NSColor(srgbRed: 0.025, green: 0.08, blue: 0.18, alpha: 1),
        ending: NSColor(srgbRed: 0.045, green: 0.29, blue: 0.35, alpha: 1))!
    bg.draw(in: NSRect(x: 0, y: 0, width: 1024, height: 1024), angle: 60)
    c.translateBy(x: 512, y: 512)
    c.setLineCap(.round)
    func circle(_ x: CGFloat, _ y: CGFloat, _ r: CGFloat, _ color: NSColor) {
        c.setFillColor(color.cgColor)
        c.fillEllipse(in: CGRect(x: x - r, y: y - r, width: 2 * r, height: 2 * r))
    }
    for (r, w, a) in [(348.0, 42.0, 0.94), (208.0, 34.0, 0.52)] {
        c.setStrokeColor(mint.withAlphaComponent(a).cgColor)
        c.setLineWidth(w)
        c.addArc(center: .zero, radius: r, startAngle: 1.26, endAngle: 6.58, clockwise: false)
        c.strokePath()
    }
    c.setStrokeColor(NSColor.white.cgColor)
    c.setLineWidth(51)
    c.move(to: .zero)
    c.addLine(to: CGPoint(x: 281, y: 281))
    c.strokePath()
    circle(0, 0, 73, .white)
    circle(-146, 148, 46, .white)
    circle(278, -210, 54, mint)
    if !mac {
        let rgb = CGContext(
            data: nil, width: size, height: size, bitsPerComponent: 8, bytesPerRow: 0,
            space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)!
        rgb.draw(bitmap.cgImage!, in: CGRect(x: 0, y: 0, width: size, height: size))
        return NSBitmapImageRep(cgImage: rgb.makeImage()!).representation(using: .png, properties: [:])!
    }
    return bitmap.representation(using: .png, properties: [:])!
}
let dir = URL(filePath: "build/Radar.iconset")
try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
for size in [16, 32, 128, 256, 512] {
    for res in [1, 2] {
        let name = "icon_\(size)x\(size)" + (res == 2 ? "@2x" : "") + ".png"
        try draw(size * res, mac: true).write(to: dir.appending(path: name))
    }
}
try draw(1024, mac: false).write(to: URL(filePath: "apple/ios/Assets.xcassets/AppIcon.appiconset/Radar.png"))
