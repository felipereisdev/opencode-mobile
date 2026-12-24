import Foundation

/// What the Markdown editor's formatting buttons do to the text and its
/// selection: wrap the words, or start their lines.
nonisolated enum MarkdownFormat: String, CaseIterable, Identifiable, Sendable {
  case heading, bold, italic, code, link, quote, list, checklist

  var id: String { rawValue }

  var title: String {
    switch self {
    case .heading: "Heading"
    case .bold: "Bold"
    case .italic: "Italic"
    case .code: "Code"
    case .link: "Link"
    case .quote: "Quote"
    case .list: "List"
    case .checklist: "Checklist"
    }
  }

  var systemImage: String {
    switch self {
    case .heading: "number"
    case .bold: "bold"
    case .italic: "italic"
    case .code: "chevron.left.forwardslash.chevron.right"
    case .link: "link"
    case .quote: "text.quote"
    case .list: "list.bullet"
    case .checklist: "checklist"
    }
  }

  struct Edit: Equatable, Sendable {
    var text: String
    /// Character offsets, so a selection survives the new string.
    var selection: Range<Int>
  }

  /// `text` with the format applied to the characters in `selection`. An
  /// empty selection leaves the cursor where the words go.
  func apply(to text: String, selection: Range<Int>) -> Edit {
    let characters = Array(text)
    let lower = min(max(selection.lowerBound, 0), characters.count)
    let upper = min(max(selection.upperBound, lower), characters.count)
    let picked = String(characters[lower..<upper])
    let before = String(characters[..<lower])
    let after = String(characters[upper...])

    func wrap(_ open: String, _ close: String) -> Edit {
      Edit(text: before + open + picked + close + after, selection: (lower + open.count)..<(upper + open.count))
    }

    switch self {
    case .bold: return wrap("**", "**")
    case .italic: return wrap("_", "_")
    case .code:
      return picked.contains("\n") ? wrap("```\n", "\n```") : wrap("`", "`")
    case .link:
      let end = lower + 1 + picked.count
      // With words picked, the address is what's left to write.
      let address = picked.isEmpty ? (lower + 1)..<(lower + 1) : (end + 2)..<(end + 2)
      return Edit(text: before + "[" + picked + "]()" + after, selection: address)
    case .heading, .quote, .list, .checklist:
      let start = characters[..<lower].lastIndex(of: "\n").map { $0 + 1 } ?? 0
      let end = characters[upper...].firstIndex(of: "\n") ?? characters.count
      let lines = String(characters[start..<end]).split(separator: "\n", omittingEmptySubsequences: false)
      let marked = lines.map { linePrefix + $0 }.joined(separator: "\n")
      let added = linePrefix.count
      return Edit(
        text: String(characters[..<start]) + marked + String(characters[end...]),
        selection: (lower + added)..<(upper + added * lines.count)
      )
    }
  }

  private var linePrefix: String {
    switch self {
    case .heading: "## "
    case .quote: "> "
    case .list: "- "
    case .checklist: "- [ ] "
    case .bold, .italic, .code, .link: ""
    }
  }

  /// `text` with `insertion` on a line of its own where the cursor is.
  static func insert(_ insertion: String, into text: String, at offset: Int) -> Edit {
    let characters = Array(text)
    let at = min(max(offset, 0), characters.count)
    let lead = at > 0 && characters[at - 1] != "\n" ? "\n" : ""
    let trail = at < characters.count && characters[at] != "\n" ? "\n" : ""
    let added = lead + insertion + trail
    let end = at + lead.count + insertion.count
    return Edit(text: String(characters[..<at]) + added + String(characters[at...]), selection: end..<end)
  }
}
