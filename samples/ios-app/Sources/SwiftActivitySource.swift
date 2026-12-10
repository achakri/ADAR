import Foundation
import SampleShared

/// A live source written in Swift, standing in for something only iOS has, such as location.
/// Opt in with `-swiftActivity YES`. ADAR calls it off the main thread, so nothing here is main-actor bound.
final class SwiftActivitySource: NativeStreamSource, Sendable {
    static func ifRequested() -> SwiftActivitySource? {
        UserDefaults.standard.bool(forKey: "swiftActivity") ? SwiftActivitySource() : nil
    }

    func open(inputJson: String, sink: any NativeStreamSink) -> any NativeStreamHandle {
        Feed(sink: sink)
    }
}

/// Emits the whole list each time, as every ADAR stream must. The queue guards the mutable state.
private final class Feed: NativeStreamHandle, @unchecked Sendable {
    private let queue = DispatchQueue(label: "sample.activity")
    private let timer: any DispatchSourceTimer
    private var entries: [String] = []

    init(sink: any NativeStreamSink) {
        timer = DispatchSource.makeTimerSource(queue: queue)
        nonisolated(unsafe) let sink = sink
        timer.schedule(deadline: .now(), repeating: .milliseconds(500))
        timer.setEventHandler { [weak self] in
            guard let self, entries.count < 3 else { return }
            entries.insert("From Swift \(entries.count + 1)", at: 0)
            guard let json = try? JSONEncoder().encode(entries) else {
                sink.failed(code: "encoding", retryable: false)
                return
            }
            sink.next(outputJson: String(decoding: json, as: UTF8.self))
        }
        timer.resume()
    }

    func close() {
        timer.cancel()
    }
}
