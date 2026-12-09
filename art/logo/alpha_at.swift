// Prints the alpha (0-255) of one pixel: alpha_at <png> <x> <y>   (origin top-left)
import AppKit
let a = CommandLine.arguments
let rep = NSBitmapImageRep(data: try! Data(contentsOf: URL(fileURLWithPath: a[1])))!
print(Int((rep.colorAt(x: Int(a[2])!, y: Int(a[3])!)?.alphaComponent ?? 0) * 255))
