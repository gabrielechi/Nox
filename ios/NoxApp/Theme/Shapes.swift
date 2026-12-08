import SwiftUI

/// Corner radii of NOX (Material shapes of Android): extraSmall 8, small 12, medium 18, large 24, extraLarge 32.
enum NoxRadius {
    static let extraSmall: CGFloat = 8
    static let small: CGFloat = 12
    static let medium: CGFloat = 18
    static let large: CGFloat = 24
    static let extraLarge: CGFloat = 32
}

/// Bubbles: round (22), with a joined corner (8) between bubbles of the same sender and a small "tail" corner (6) on
/// the sender's side of the last bubble of a group.
enum BubbleShapes {
    static let round: CGFloat = 22
    static let joined: CGFloat = 8
    static let tail: CGFloat = 6

    static func outgoing(first: Bool, last: Bool) -> UnevenRoundedRectangle {
        UnevenRoundedRectangle(topLeadingRadius: round, bottomLeadingRadius: round,
                               bottomTrailingRadius: last ? tail : joined, topTrailingRadius: first ? round : joined,
                               style: .continuous)
    }

    static func incoming(first: Bool, last: Bool) -> UnevenRoundedRectangle {
        UnevenRoundedRectangle(topLeadingRadius: first ? round : joined, bottomLeadingRadius: last ? tail : joined,
                               bottomTrailingRadius: round, topTrailingRadius: round, style: .continuous)
    }
}
