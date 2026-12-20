// Builds a depth mask for a wallpaper: white where something stands in front of the sky (the
// subject the iOS depth effect lifts), black elsewhere. Uses Apple's Vision subject lifting.
//
// Usage: swift tools/depth-mask.swift <image> <out.png>
// Exit 0: mask written. Exit 3: no subject found (no mask written).
import Foundation
import Vision
import CoreImage
import ImageIO
import UniformTypeIdentifiers

let args = CommandLine.arguments
guard args.count == 3 else {
    FileHandle.standardError.write("usage: depth-mask <image> <out.png>\n".data(using: .utf8)!)
    exit(1)
}
let input = URL(fileURLWithPath: args[1])
let output = URL(fileURLWithPath: args[2])

guard let src = CGImageSourceCreateWithURL(input as CFURL, nil),
      let image = CGImageSourceCreateImageAtIndex(src, 0, nil) else {
    FileHandle.standardError.write("cannot read \(input.path)\n".data(using: .utf8)!)
    exit(1)
}

let handler = VNImageRequestHandler(cgImage: image, options: [:])
let request = VNGenerateForegroundInstanceMaskRequest()
do {
    try handler.perform([request])
} catch {
    FileHandle.standardError.write("vision failed: \(error)\n".data(using: .utf8)!)
    exit(1)
}
guard let obs = request.results?.first, !obs.allInstances.isEmpty else { exit(3) }

let buffer: CVPixelBuffer
do {
    buffer = try obs.generateScaledMaskForImage(forInstances: obs.allInstances, from: handler)
} catch {
    FileHandle.standardError.write("mask failed: \(error)\n".data(using: .utf8)!)
    exit(1)
}

// Half the wallpaper's size is plenty: the TV upsamples it with filtering.
let ci = CIImage(cvPixelBuffer: buffer)
let scaled = ci.transformed(by: CGAffineTransform(scaleX: 0.5, y: 0.5))
let ctx = CIContext()
guard let cg = ctx.createCGImage(scaled, from: scaled.extent, format: .L8,
                                 colorSpace: CGColorSpaceCreateDeviceGray()),
      let dest = CGImageDestinationCreateWithURL(output as CFURL, UTType.png.identifier as CFString, 1, nil) else {
    exit(1)
}
CGImageDestinationAddImage(dest, cg, nil)
exit(CGImageDestinationFinalize(dest) ? 0 : 1)
