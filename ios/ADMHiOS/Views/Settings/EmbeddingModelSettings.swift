import SwiftUI

struct EmbeddingModelSettings: View {
    var body: some View { Form { ModelDownloadCard(download: .shared(.embedding)) }.journalPage().navigationTitle("向量模型") }
}
