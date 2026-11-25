import SwiftUI

struct AboutView: View {
    private let libraries: [(name: String, summary: LocalizedStringKey, license: String, url: String)] = [
        ("GRDB.swift", "管理本地 SQLite 数据库。", "MIT", "https://github.com/groue/GRDB.swift/blob/v7.12.0/LICENSE"),
        ("EventSource", "解析模型服务的流式回复。", "MIT", "https://github.com/mattt/EventSource/blob/1.3.0/LICENSE.md"),
        ("sherpa-onnx", "在设备上区分说话人并比对声纹。", "Apache 2.0", "https://github.com/k2-fsa/sherpa-onnx/blob/master/LICENSE"),
        ("ONNX Runtime", "在设备上运行模型，将文本转换为语义向量。", "MIT", "https://github.com/microsoft/onnxruntime/blob/main/LICENSE"),
        ("SentencePiece", "将文本拆分为语义模型可读取的词元。", "Apache 2.0", "https://github.com/google/sentencepiece/blob/master/LICENSE")
    ]

    var body: some View {
        List {
            Section {
                VStack(spacing: 10) {
                    Image("AboutIcon")
                        .resizable().scaledToFit().frame(width: 88, height: 88)
                        .clipShape(.rect(cornerRadius: 20))
                        .overlay { RoundedRectangle(cornerRadius: 20).strokeBorder(.primary.opacity(0.08)) }
                        .accessibilityHidden(true)
                    Text(verbatim: "ADMH").font(.title2.bold())
                }
                .frame(maxWidth: .infinity).padding(.vertical, 8)
                .listRowBackground(Color.clear)
            }
            Section {
                LabeledContent("版本", value: Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "—")
                LabeledContent("构建号", value: Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? "—")
                LabeledContent("iOS", value: UIDevice.current.systemVersion)
            }
            Section {
                Link("产品网站", destination: URL(string: "https://locusable.com/admh/")!)
                Link("隐私政策", destination: URL(string: "https://locusable.com/admh/privacy/")!)
                NavigationLink {
                    List(libraries, id: \.name) { library in
                        Link(destination: URL(string: library.url)!) {
                            VStack(alignment: .leading, spacing: 3) {
                                HStack(alignment: .firstTextBaseline) {
                                    Text(verbatim: library.name).font(.body.weight(.semibold))
                                    Spacer(minLength: 8)
                                    Text(verbatim: library.license).font(.caption.weight(.medium)).foregroundStyle(.secondary)
                                }
                                Text(library.summary).font(.subheadline).foregroundStyle(.secondary)
                            }
                            .padding(.vertical, 2)
                        }
                    }
                    .journalPage().navigationTitle("第三方库")
                } label: { LabeledContent("第三方库", value: libraries.count.formatted()) }
                .accessibilityIdentifier("about-libraries")
            } footer: {
                Link("Locusable Studio", destination: URL(string: "https://locusable.com/")!)
                    .font(.footnote).frame(maxWidth: .infinity).padding(.top, 8)
            }
        }
        .listStyle(.insetGrouped).journalPage().navigationTitle("关于").navigationBarTitleDisplayMode(.inline)
    }
}
