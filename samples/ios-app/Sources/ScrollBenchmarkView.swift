import ADARSwiftUI
import SampleShared
import SwiftUI

private let rowCount = 1_000
private let updateEvery = Duration.milliseconds(100)

/// A long list that changes while it is scrolled. `-scrollBenchmark adar` drives it through ADAR,
/// `-scrollBenchmark plain` does the same in SwiftUI alone, as the comparison.
struct ScrollBenchmarkView: View {
    let mode: String

    var body: some View {
        if mode == "plain" { PlainList() } else { RuntimeList() }
    }
}

private struct RuntimeList: View {
    @State private var benchmark = RenderBenchmark(rows: Int32(rowCount))

    var body: some View {
        let benchmark = benchmark
        ADARScreenHost({ .attach(benchmark.screen, runtime: benchmark.runtime, instanceId: benchmark.instanceId) }) {
            RuntimeContent(screen: $0)
        }
    }
}

private struct RuntimeContent: View {
    @ObservedObject var screen: ADARScreen<RenderState, RenderEvent>

    var body: some View {
        Rows(tick: Int(screen.state.tick), rows: screen.state.rows)
            .task {
                var index: Int32 = 0
                while !Task.isCancelled {
                    index += 1
                    screen.send(RenderEvent.Tick(index: index))
                    try? await Task.sleep(for: updateEvery)
                }
            }
    }
}

private struct PlainList: View {
    @State private var tick = 0
    @State private var rows = (0..<rowCount).map { "Row \($0)" }

    var body: some View {
        Rows(tick: tick, rows: rows)
            .task {
                while !Task.isCancelled {
                    tick += 1
                    rows[0] = "Row 0, update \(tick)"
                    try? await Task.sleep(for: updateEvery)
                }
            }
    }
}

private struct Rows: View {
    let tick: Int
    let rows: [String]

    var body: some View {
        VStack {
            Text("Update \(tick)").accessibilityIdentifier("tick")
            List(rows, id: \.self) { Text($0) }.accessibilityIdentifier("rows")
        }
    }
}
