import ADARSwiftUI
import SampleShared
import SwiftUI

private let rowCount = 1_000
private let updateEvery = Duration.milliseconds(100)

/// A long list that changes while it is scrolled. `-scrollBenchmark adar` drives it through ADAR,
/// `-scrollBenchmark plain` does the same in SwiftUI alone, as the comparison. `converted`, `indexed`
/// and `detached` isolate parts of the cost of `adar`. The `reorder-` modes move a row on every update.
struct ScrollBenchmarkView: View {
    let mode: String

    var body: some View {
        switch mode {
        case "plain": PlainList()
        case "reorder-plain": PlainReorderList()
        case "reorder-id", "reorder-copied": ReorderList(copy: mode == "reorder-copied")
        default: RuntimeList(mode: mode)
        }
    }
}

private struct RuntimeList: View {
    let mode: String
    @State private var benchmark = RenderBenchmark(rows: Int32(rowCount))

    var body: some View {
        let benchmark = benchmark
        ADARScreenHost({ .attach(benchmark.screen, runtime: benchmark.runtime, instanceId: benchmark.instanceId) }) {
            RuntimeContent(screen: $0, mode: mode)
        }
    }
}

private struct RuntimeContent: View {
    @ObservedObject var screen: ADARScreen<RenderState, RenderEvent>
    let mode: String
    @State private var ownRows = (0..<rowCount).map { "Row \($0)" }

    @ViewBuilder private var content: some View {
        let tick = Int(screen.state.tick)
        switch mode {
        case "converted":
            Rows(tick: tick, rows: native(screen.state.rows))
        case "indexed":
            // Identified by position, so SwiftUI never hashes the Kotlin strings.
            Rows(tick: tick, rows: screen.state.rows, byPosition: true)
        case "detached":
            // The runtime does its work, but nothing but the counter crosses into Swift.
            Rows(tick: tick, rows: ownRows)
                .onChange(of: tick) { _, next in ownRows[0] = "Row 0, update \(next)" }
        default:
            Rows(tick: tick, rows: screen.state.rows)
        }
    }

    var body: some View {
        content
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

/// Copies strings that came from Kotlin into Swift's own storage.
private func native(_ rows: [String]) -> [String] {
    rows.map { row in
        var copy = row
        copy.makeContiguousUTF8()
        return copy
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
    var byPosition = false

    var body: some View {
        VStack {
            Text("Update \(tick)").accessibilityIdentifier("tick")
            if byPosition {
                List(rows.indices, id: \.self) { Text(rows[$0]) }.accessibilityIdentifier("rows")
            } else {
                List(rows, id: \.self) { Text($0) }.accessibilityIdentifier("rows")
            }
        }
    }
}

private struct Item: Identifiable {
    let id: Int32
    var title: String
}

private struct ItemRows: View {
    let tick: Int
    let items: [Item]

    var body: some View {
        VStack {
            Text("Update \(tick)").accessibilityIdentifier("tick")
            List(items) { Text($0.title) }.accessibilityIdentifier("rows")
        }
    }
}

private struct PlainReorderList: View {
    @State private var tick = 0
    @State private var items = (0..<Int32(rowCount)).map { Item(id: $0, title: "Row \($0)") }

    var body: some View {
        ItemRows(tick: tick, items: items)
            .task {
                while !Task.isCancelled {
                    tick += 1
                    var moved = items.removeLast()
                    moved.title = "Row \(moved.id), update \(tick)"
                    items.insert(moved, at: 0)
                    try? await Task.sleep(for: updateEvery)
                }
            }
    }
}

private struct ReorderList: View {
    let copy: Bool
    @State private var benchmark = ReorderBenchmark(rows: Int32(rowCount))

    var body: some View {
        let benchmark = benchmark
        ADARScreenHost({ .attach(benchmark.screen, runtime: benchmark.runtime, instanceId: benchmark.instanceId) }) {
            ReorderContent(screen: $0, copy: copy)
        }
    }
}

private struct ReorderContent: View {
    @ObservedObject var screen: ADARScreen<ReorderState, RenderEvent>
    let copy: Bool

    @ViewBuilder private var content: some View {
        let tick = Int(screen.state.tick)
        if copy {
            // Swift values made from the Kotlin ones, so SwiftUI works with its own types only.
            ItemRows(tick: tick, items: screen.state.items.map { Item(id: $0.id, title: $0.title) })
        } else {
            VStack {
                Text("Update \(tick)").accessibilityIdentifier("tick")
                List(screen.state.items, id: \.id) { Text($0.title) }.accessibilityIdentifier("rows")
            }
        }
    }

    var body: some View {
        content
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
