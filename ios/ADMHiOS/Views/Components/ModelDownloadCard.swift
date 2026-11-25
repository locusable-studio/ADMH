import SwiftUI

struct ModelDownloadCard: View {
    let download: LocalModelDownload
    @State private var showingFailure = false
    private var failure: String? {
        if case .failed(let message) = download.phase { return message }
        return nil
    }
    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            VStack(alignment: .leading, spacing: 4) {
                ViewThatFits(in: .horizontal) {
                    HStack(alignment: .firstTextBaseline) {
                        Text(download.model.name).font(.headline)
                        Spacer(minLength: 10)
                        Text(download.total.formatted(.byteCount(style: .decimal, allowedUnits: .mb))).font(.footnote.monospacedDigit()).foregroundStyle(.secondary)
                    }
                    VStack(alignment: .leading) {
                        Text(download.model.name).font(.headline)
                        Text(download.total.formatted(.byteCount(style: .decimal, allowedUnits: .mb))).font(.footnote).foregroundStyle(.secondary)
                    }
                }
                Text(LocalizedStringKey(download.model.purpose)).font(.subheadline).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
            }
            switch download.phase {
            case .ready: Label("已下载", systemImage: "checkmark.circle.fill").foregroundStyle(.secondary)
            case .downloading, .verifying:
                HStack(spacing: 8) {
                    VStack(alignment: .leading, spacing: 5) {
                        if case .downloading = download.phase, download.received > 0 {
                            Text(download.received.formatted(.byteCount(style: .decimal)) + " / " + download.total.formatted(.byteCount(style: .decimal)))
                                .font(.footnote.monospacedDigit())
                            ProgressView(value: Double(download.received), total: Double(download.total))
                                .progressViewStyle(.linear)
                                .accessibilityLabel("模型下载进度")
                        } else {
                            Group {
                                if case .verifying = download.phase {
                                    ActivityStatusLabel("正在校验模型")
                                } else {
                                    ActivityStatusLabel("正在准备下载")
                                }
                            }
                            .font(.subheadline)
                            .foregroundStyle(.secondary)
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    if case .downloading = download.phase {
                        Button(action: download.cancel) {
                            Label("取消下载", systemImage: "xmark.circle.fill")
                                .labelStyle(.iconOnly)
                                .foregroundStyle(.secondary, .quaternary)
                                .frame(width: 44, height: 44)
                        }
                        .buttonStyle(.borderless)
                    }
                }
                .frame(minHeight: 44)
            case .available, .failed:
                Button(action: download.start) { Label("下载模型", systemImage: "arrow.down.circle").frame(maxWidth: .infinity) }.buttonStyle(.bordered)

            }
        }.padding(.vertical, 6)
        .onChange(of: failure) { showingFailure = failure != nil }
        .alert("下载失败", isPresented: $showingFailure) {
            Button("取消", role: .cancel) {}
            Button("重试", action: download.start)
        } message: { Text(failure ?? "") }
    }
}
