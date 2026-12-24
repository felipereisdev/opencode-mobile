import SwiftUI

extension BoardTone {
  var color: Color {
    switch self {
    case .quiet: .secondary
    case .active: .accentColor
    case .attention: .orange
    case .success: .green
    case .danger: .red
    }
  }
}

/// A few words in a tinted capsule: a pull request's state, a task's kind.
struct WorkspaceBadge: View {
  let title: String
  var systemImage: String? = nil
  var tone = BoardTone.quiet

  var body: some View {
    HStack(spacing: 4) {
      if let systemImage { Image(systemName: systemImage).accessibilityHidden(true) }
      Text(title)
    }
    .font(.caption.weight(.medium))
    .foregroundStyle(tone.color)
    .padding(.horizontal, 7)
    .padding(.vertical, 3)
    .background(tone.color.opacity(0.13), in: .capsule)
    .fixedSize()
  }
}

/// Puts its views in lines, going to the next where one doesn't fit.
struct WorkspaceFlow: Layout {
  var spacing: CGFloat = 6

  func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
    let frames = frames(width: proposal.width ?? .infinity, subviews)
    return CGSize(width: frames.map(\.maxX).max() ?? 0, height: frames.map(\.maxY).max() ?? 0)
  }

  func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
    for (subview, frame) in zip(subviews, frames(width: bounds.width, subviews)) {
      subview.place(at: CGPoint(x: bounds.minX + frame.minX, y: bounds.minY + frame.minY), proposal: ProposedViewSize(frame.size))
    }
  }

  private func frames(width: CGFloat, _ subviews: Subviews) -> [CGRect] {
    var origin = CGPoint.zero
    var lineHeight: CGFloat = 0
    return subviews.map { subview in
      let ideal = subview.sizeThatFits(.unspecified)
      let size = ideal.width > width ? subview.sizeThatFits(ProposedViewSize(width: width, height: nil)) : ideal
      if origin.x > 0, origin.x + size.width > width {
        origin = CGPoint(x: 0, y: origin.y + lineHeight + spacing)
        lineHeight = 0
      }
      let frame = CGRect(origin: origin, size: size)
      origin.x += size.width + spacing
      lineHeight = max(lineHeight, size.height)
      return frame
    }
  }
}

/// An error over a page's content, dismissed by a tap.
struct WorkspaceErrorRow: View {
  let message: String
  let dismiss: () -> Void

  var body: some View {
    Button(action: dismiss) {
      HStack(alignment: .firstTextBaseline, spacing: 8) {
        Image(systemName: "exclamationmark.circle.fill").accessibilityHidden(true)
        Text(message).frame(maxWidth: .infinity, alignment: .leading)
        Image(systemName: "xmark").font(.caption.weight(.semibold)).accessibilityHidden(true)
      }
      .font(.footnote.weight(.medium))
      .foregroundStyle(.red)
      .frame(minHeight: 44)
      .contentShape(.rect)
    }
    .buttonStyle(.plain)
    .accessibilityHint("Dismisses the error")
    .accessibilityIdentifier("workspace-error")
  }
}
