import SampleShared
import SwiftUI

/// Launched with `-benchmark YES`: runs the runtime benchmarks, prints them and quits.
struct BenchmarkView: View {
    private let churn = ScreenChurn()

    var body: some View {
        ProgressView("Benchmarking")
            .onAppear {
                BenchmarksKt.runDeviceBenchmarks { report in
                    print(report)
                    churnRounds(1)
                }
            }
    }

    private func churnRounds(_ round: Int) {
        churn.round(screens: 500) { times in
            print("BENCH push and pop, round \(round): \(times), memory \(footprintMegabytes()) MB")
            if round < 8 {
                churnRounds(round + 1)
            } else {
                print("BENCH done")
                fflush(stdout)
                exit(0)
            }
        }
    }
}

/// The figure Xcode's memory gauge shows.
private func footprintMegabytes() -> UInt64 {
    var info = task_vm_info_data_t()
    var count = mach_msg_type_number_t(MemoryLayout<task_vm_info_data_t>.size / MemoryLayout<natural_t>.size)
    let result = withUnsafeMutablePointer(to: &info) {
        $0.withMemoryRebound(to: integer_t.self, capacity: Int(count)) {
            task_info(mach_task_self_, task_flavor_t(TASK_VM_INFO), $0, &count)
        }
    }
    return result == KERN_SUCCESS ? info.phys_footprint / 1_048_576 : 0
}
