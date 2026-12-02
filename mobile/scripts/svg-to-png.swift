// Rasterize an SVG to a square PNG with macOS's own SVG support (no extra tools).
// Usage: swift svg-to-png.swift <in.svg> <out.png> <pixels>
import AppKit

let args = CommandLine.arguments
guard args.count == 4, let size = Int(args[3]), let image = NSImage(contentsOfFile: args[1]) else {
    FileHandle.standardError.write("usage: svg-to-png.swift in.svg out.png pixels\n".data(using: .utf8)!)
    exit(1)
}
let rep = NSBitmapImageRep(
    bitmapDataPlanes: nil, pixelsWide: size, pixelsHigh: size, bitsPerSample: 8, samplesPerPixel: 4,
    hasAlpha: true, isPlanar: false, colorSpaceName: .deviceRGB, bytesPerRow: 0, bitsPerPixel: 0)!
NSGraphicsContext.saveGraphicsState()
NSGraphicsContext.current = NSGraphicsContext(bitmapImageRep: rep)
let source = image.size
let scale = min(CGFloat(size) / max(source.width, 1), CGFloat(size) / max(source.height, 1))
let drawn = NSSize(width: source.width * scale, height: source.height * scale)
image.draw(in: NSRect(x: (CGFloat(size) - drawn.width) / 2, y: (CGFloat(size) - drawn.height) / 2,
                      width: drawn.width, height: drawn.height))
NSGraphicsContext.restoreGraphicsState()
try! rep.representation(using: .png, properties: [:])!.write(to: URL(fileURLWithPath: args[2]))
