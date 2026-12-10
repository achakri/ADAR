import ADARSwiftUI
import SampleShared
import SwiftUI

/// The view knows nothing about models: it sends an event and renders state like any other screen.
struct AssistantView: View {
    @ObservedObject var screen: ADARScreen<AssistantState, AssistantEvent>
    @State private var question = ""

    var body: some View {
        Form {
            TextField("Ask", text: $question).accessibilityIdentifier("question")
            Button("Send") { screen.send(AssistantEvent.Ask(text: question)) }
                .disabled(screen.state.thinking)
                .accessibilityIdentifier("ask")
            if screen.state.thinking {
                ProgressView().accessibilityIdentifier("loading")
            }
            if let reply = screen.state.reply {
                Text(reply).accessibilityIdentifier("reply")
            }
            ForEach(screen.state.transactions, id: \.id) { transaction in
                Text("\(transaction.label)  \(transaction.amount.formatted)")
            }
        }
        .navigationTitle("Assistant")
    }
}
