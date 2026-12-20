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

// In screen geometry: the TV cover-fits every photo (centre crop to 16:9, see Art.toScreen), so
// crop the mask the same way and write it at half the TV's 1920x1080 — the TV upsamples it.
let ci = CIImage(cvPixelBuffer: buffer)
let full = ci.extent
let target = CGSize(width: 960, height: 540)
let fit = max(target.width / full.width, target.height / full.height)
let cropW = target.width / fit, cropH = target.height / fit
let crop = CGRect(x: full.midX - cropW / 2, y: full.midY - cropH / 2, width: cropW, height: cropH)
let scaled = ci.cropped(to: crop)
    .transformed(by: CGAffineTransform(translationX: -crop.minX, y: -crop.minY))
    .transformed(by: CGAffineTransform(scaleX: fit, y: fit))
let ctx = CIContext()
guard let cg = ctx.createCGImage(scaled, from: CGRect(origin: .zero, size: target), format: .L8,
                                 colorSpace: CGColorSpaceCreateDeviceGray()),
      let dest = CGImageDestinationCreateWithURL(output as CFURL, UTType.png.identifier as CFString, 1, nil) else {
    exit(1)
}
CGImageDestinationAddImage(dest, cg, nil)
exit(CGImageDestinationFinalize(dest) ? 0 : 1)
