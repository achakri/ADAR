import ADARSwiftUI
import QuartzCore
import SampleShared
import SwiftUI

/// Launched with `-renderBenchmark YES`: times `send` to the frame that shows the new state, prints it and quits.
struct RenderBenchmarkView: View {
    private static let sizes: [Int32] = [0, 200]
    @State private var round = 0

    var body: some View {
        let rows = Self.sizes[round]
        RenderRound(rows: rows) {
            if round + 1 < Self.sizes.count {
                round += 1
            } else {
                print("BENCH done")
                fflush(stdout)
                exit(0)
            }
        }
        .id(rows)
    }
}

private struct RenderRound: View {
    let rows: Int32
    let finished: () -> Void
    @State private var benchmark: RenderBenchmark

    init(rows: Int32, finished: @escaping () -> Void) {
        self.rows = rows
        self.finished = finished
        _benchmark = State(initialValue: RenderBenchmark(rows: rows))
    }

    var body: some View {
        let benchmark = benchmark
        ADARScreenHost({ .attach(benchmark.screen, runtime: benchmark.runtime, instanceId: benchmark.instanceId) }) {
            RenderContent(screen: $0, rows: rows, finished: finished)
        }
    }
}

private struct RenderContent: View {
    @ObservedObject var screen: ADARScreen<RenderState, RenderEvent>
    let rows: Int32
    let finished: () -> Void
    @StateObject private var clock = FrameClock()
    @Environment(\.scenePhase) private var scenePhase

    private static let samples = 300
    private static let warmUp = 20

    var body: some View {
        VStack {
            Text("Update \(screen.state.tick)").font(.largeTitle)
            List(screen.state.rows, id: \.self) { Text($0) }
        }
        // A locked or covered screen stops the display timer, which would show up as a very slow frame.
        .onChange(of: scenePhase) { _, phase in
            if phase != .active { print("BENCH interrupted: the app left the foreground, discard this run") }
        }
        .onAppear {
            UIApplication.shared.isIdleTimerDisabled = true
            send(1)
        }
        .onChange(of: screen.state.tick) { _, tick in
            clock.whenShown {
                if Int(tick) < Self.samples + Self.warmUp {
                    send(Int(tick) + 1)
                } else {
                    report()
                }
            }
        }
    }

    /// Spaced unevenly so sends do not line up with the display's refresh.
    private func send(_ index: Int) {
        DispatchQueue.main.asyncAfter(deadline: .now() + .milliseconds(Int.random(in: 40...90))) {
            clock.sent()
            screen.send(RenderEvent.Tick(index: Int32(index)))
        }
    }

    private func report() {
        let sorted = clock.times.dropFirst(Self.warmUp).sorted()
        func at(_ p: Double) -> String { String(format: "%.1f", sorted[Int(Double(sorted.count - 1) * p)] * 1000) }
        print("BENCH send to display, \(rows) rows: P50 \(at(0.5)) ms, P95 \(at(0.95)) ms, "
            + "max \(at(1)) ms, \(sorted.count) samples")
        finished()
    }
}

/// Takes the time of the second refresh after SwiftUI handled the change, when the frame is on screen.
@MainActor
private final class FrameClock: NSObject, ObservableObject {
    private(set) var times: [CFTimeInterval] = []
    private var start: CFTimeInterval = 0
    private var frames = 0
    private var shown: (() -> Void)?
    private var link: CADisplayLink?

    func sent() {
        start = CACurrentMediaTime()
    }

    func whenShown(_ action: @escaping () -> Void) {
        shown = action
        frames = 0
        link = CADisplayLink(target: self, selector: #selector(tick))
        link?.add(to: .main, forMode: .common)
    }

    @objc private func tick(_ link: CADisplayLink) {
        frames += 1
        guard frames == 2 else { return }
        times.append(link.targetTimestamp - start)
        link.invalidate()
        shown?()
    }
}
