// swift-tools-version: 5.9
import PackageDescription

let package = Package(
    name: "ADMHInference",
    platforms: [.iOS("26.0")],
    products: [.library(name: "ADMHInference", targets: ["ADMHInference"])],
    targets: [
        .binaryTarget(name: "SherpaOnnxC", path: "Vendor/inference-headers-v2/SherpaOnnxC.xcframework.zip"),
        .binaryTarget(name: "onnxruntime", path: "Vendor/inference-headers-v2/onnxruntime.xcframework.zip"),
        .binaryTarget(name: "SentencePiece", path: "Vendor/SentencePiece.xcframework"),
        .target(name: "MiniLMNative", dependencies: ["SentencePiece", "onnxruntime"]),
        .target(name: "ADMHInference", dependencies: ["SherpaOnnxC", "onnxruntime", "MiniLMNative"], linkerSettings: [.linkedLibrary("c++")])
    ],
    cxxLanguageStandard: .cxx17
)
