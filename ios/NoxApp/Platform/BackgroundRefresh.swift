import BackgroundTasks
import Foundation

/// The background refresh of iOS: while the session is open (the app suspended, not closed), the system wakes NOX
/// now and then to fetch new messages and notify them. When it runs is up to iOS (usually every 15+ minutes).
enum BackgroundRefresh {
    static let identifier = "com.gabrielechi.nox.refresh"

    static func schedule() {
        let request = BGAppRefreshTaskRequest(identifier: identifier)
        request.earliestBeginDate = Date(timeIntervalSinceNow: 15 * 60)
        try? BGTaskScheduler.shared.submit(request)
    }
}
