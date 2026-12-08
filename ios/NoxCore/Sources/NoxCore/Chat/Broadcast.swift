import Foundation
import Synchronization

/// Delivers the latest value to any number of async observers (like a `StateFlow` of Kotlin). A slow observer only
/// sees the newest value: values are never queued.
public final class Broadcast<Value: Sendable>: Sendable {
    private struct State {
        var value: Value
        var observers: [UUID: AsyncStream<Value>.Continuation] = [:]
    }

    private let state: Mutex<State>

    public init(_ initial: Value) { state = Mutex(State(value: initial)) }

    public var value: Value {
        get { state.withLock { $0.value } }
        set { send(newValue) }
    }

    public func send(_ value: Value) {
        let observers = state.withLock { s -> [AsyncStream<Value>.Continuation] in
            s.value = value
            return Array(s.observers.values)
        }
        for observer in observers { observer.yield(value) }
    }

    public func update(_ change: (inout Value) -> Void) {
        let (value, observers) = state.withLock { s -> (Value, [AsyncStream<Value>.Continuation]) in
            change(&s.value)
            return (s.value, Array(s.observers.values))
        }
        for observer in observers { observer.yield(value) }
    }

    /// The current value, then every change, until the consuming task ends.
    public func values() -> AsyncStream<Value> {
        let id = UUID()
        let (stream, continuation) = AsyncStream.makeStream(of: Value.self, bufferingPolicy: .bufferingNewest(1))
        let current = state.withLock { s -> Value in
            s.observers[id] = continuation
            return s.value
        }
        continuation.yield(current)
        continuation.onTermination = { [weak self] _ in
            _ = self?.state.withLock { $0.observers.removeValue(forKey: id) }
        }
        return stream
    }
}
