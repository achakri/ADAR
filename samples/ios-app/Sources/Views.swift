import ADARSwiftUI
import SampleShared
import SwiftUI

extension HomeEvent {
    static var retry: HomeEvent { HomeEvent.Retry.shared }
    static func open(_ accountId: String) -> HomeEvent { HomeEvent.Open(accountId: accountId) }
}

extension AccountEvent {
    static var refresh: AccountEvent { AccountEvent.Refresh.shared }
}

struct HomeView: View {
    @ObservedObject var screen: ADARScreen<HomeState, HomeEvent>

    var body: some View {
        List {
            Button("New payment") { screen.send(HomeEvent.NewPayment.shared) }
            Button("Profile") { screen.send(HomeEvent.OpenProfile.shared) }
            Button("Assistant") { screen.send(HomeEvent.OpenAssistant.shared) }
            Button("Sign out") { screen.send(HomeEvent.SignOut.shared) }
            if screen.state.isLoading {
                ProgressView().accessibilityIdentifier("loading")
            }
            if let error = screen.state.error {
                Text(error).foregroundStyle(.red)
                Button("Retry") { screen.send(.retry) }
            }
            ForEach(screen.state.accounts, id: \.id) { account in
                Button(account.name) { screen.send(.open(account.id)) }
                    .accessibilityIdentifier("account-\(account.id)")
            }
        }
        .navigationTitle("Accounts")
    }
}

struct AccountView: View {
    @ObservedObject var screen: ADARScreen<AccountState, AccountEvent>

    var body: some View {
        VStack(spacing: 16) {
            Text(screen.state.balance?.formatted ?? "")
                .font(.largeTitle)
                .accessibilityIdentifier("balance")
            if screen.state.isLoading {
                ProgressView().accessibilityIdentifier("loading")
            }
            if let error = screen.state.error {
                Text(error).foregroundStyle(.red).accessibilityIdentifier("error")
            }
            Button("Refresh") { screen.send(.refresh) }
            ForEach(screen.state.activity, id: \.self) { Text($0).font(.footnote) }
        }
        .navigationTitle(screen.state.name ?? "")
    }
}
