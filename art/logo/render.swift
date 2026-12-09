// Renders an SVG to a square PNG with AppKit: render <in.svg> <out.png> <size> [opaque]
import AppKit
import UniformTypeIdentifiers
let a = CommandLine.arguments
let size = Int(a[3])!
let opaque = a.count > 4 && a[4] == "opaque"
guard let image = NSImage(contentsOf: URL(fileURLWithPath: a[1])) else { fatalError("cannot load \(a[1])") }
let ctx = CGContext(data: nil, width: size, height: size, bitsPerComponent: 8, bytesPerRow: 0,
                    space: CGColorSpace(name: CGColorSpace.sRGB)!,
                    bitmapInfo: (opaque ? CGImageAlphaInfo.noneSkipLast : .premultipliedLast).rawValue)!
ctx.interpolationQuality = .high
NSGraphicsContext.current = NSGraphicsContext(cgContext: ctx, flipped: false)
image.draw(in: NSRect(x: 0, y: 0, width: size, height: size))
NSGraphicsContext.current = nil
let dest = CGImageDestinationCreateWithURL(URL(fileURLWithPath: a[2]) as CFURL, UTType.png.identifier as CFString, 1, nil)!
CGImageDestinationAddImage(dest, ctx.makeImage()!, nil)
guard CGImageDestinationFinalize(dest) else { fatalError("cannot write \(a[2])") }
