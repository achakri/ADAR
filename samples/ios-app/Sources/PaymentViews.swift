import ADARSwiftUI
import SampleShared
import SwiftUI

struct LoginView: View {
    @ObservedObject var screen: ADARScreen<LoginState, LoginEvent>

    var body: some View {
        VStack(spacing: 16) {
            if let error = screen.state.error {
                Text(error).foregroundStyle(.red)
            }
            Button("Sign in") { screen.send(LoginEvent.SignIn.shared) }
                .disabled(screen.state.busy)
        }
        .navigationTitle("ADAR Sample")
    }
}

private struct Confirmation: Identifiable {
    let id: String
    let summary: String
}

struct PaymentView: View {
    @ObservedObject var screen: ADARScreen<PaymentState, PaymentEvent>
    let bridge: ADARPlatformBridge

    // The field keeps its own text; the runtime is told about every change.
    @State private var amount = ""
    @State private var confirmation: Confirmation?

    var body: some View {
        Form {
            TextField("Amount (EUR)", text: $amount)
                .keyboardType(.decimalPad)
                .disabled(!screen.state.canEdit)
                .accessibilityIdentifier("amount")
            if screen.state.busy {
                ProgressView().accessibilityIdentifier("loading")
            }
            if let message = screen.state.message {
                Text(message).accessibilityIdentifier("message")
            }
            Button("Pay") { screen.send(PaymentEvent.Pay.shared) }
                .disabled(!screen.state.canPay)
                .accessibilityIdentifier("pay")
        }
        .navigationTitle("New payment")
        .onAppear { amount = screen.state.amountText }
        .onChange(of: amount) { _, text in screen.send(PaymentEvent.AmountChanged(text: text)) }
        .adarEffects(screen) { effect in
            if let required = effect as? ADARBuiltInEffectConfirmationRequired {
                confirmation = Confirmation(id: required.confirmationId, summary: required.summary)
            }
        }
        .alert(
            "Confirm payment",
            isPresented: Binding(get: { confirmation != nil }, set: { if !$0 { confirmation = nil } }),
            presenting: confirmation
        ) { pending in
            Button("Confirm") { bridge.resolveConfirmation(confirmationId: pending.id, approved: true) }
            Button("Cancel", role: .cancel) { bridge.resolveConfirmation(confirmationId: pending.id, approved: false) }
        } message: { pending in
            Text(pending.summary)
        }
    }
}

struct ProfileView: View {
    @ObservedObject var screen: ADARScreen<ProfileState, ProfileEvent>
    @State private var address = ""

    var body: some View {
        Form {
            TextField("Address", text: $address).accessibilityIdentifier("address")
            if let message = screen.state.message {
                Text(message).accessibilityIdentifier("message")
            }
            Button("Save") { screen.send(ProfileEvent.Save(address: address)) }
                .disabled(screen.state.busy)
        }
        .navigationTitle("Profile")
        .onChange(of: screen.state.address, initial: true) { _, value in address = value ?? "" }
    }
}
