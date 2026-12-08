import Foundation

/// A value guarded by a lock, for state that holds non-Sendable references (classes of the archive) and is changed
/// by non-Sendable closures. `Mutex` of Synchronization transfers its value across regions (`inout sending`), which
/// rules such closures out; the lock gives the same mutual exclusion without that rule.
final class Locked<Value: ~Copyable>: @unchecked Sendable {
    private let lock = NSLock()
    private var value: Value

    init(_ value: consuming Value) { self.value = value }

    func withLock<T>(_ body: (inout Value) throws -> T) rethrows -> T {
        lock.lock()
        defer { lock.unlock() }
        return try body(&value)
    }
}
