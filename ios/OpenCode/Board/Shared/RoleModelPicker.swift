import ComposableArchitecture
import SwiftUI

/// The server's models by provider, for a role or a task to use.
nonisolated struct ModelChoices: Equatable, Sendable {
  struct Provider: Equatable, Identifiable, Sendable {
    var id: String
    var title: String
    var canonicalID: String?
    var models: [OpenCodeModel]
  }

  var models: [OpenCodeModel] = []

  var providers: [Provider] {
    var order: [String] = []
    var grouped: [String: [OpenCodeModel]] = [:]
    for model in models {
      if grouped[model.providerID] == nil { order.append(model.providerID) }
      grouped[model.providerID, default: []].append(model)
    }
    return order.compactMap { id in
      grouped[id].map { Provider(id: id, title: $0[0].providerTitle, canonicalID: $0[0].canonicalProviderID, models: $0) }
    }
  }

  func model(_ ref: OpenCodeModelRef) -> OpenCodeModel? {
    models.first { $0.providerID == ref.providerID && ($0.modelID == ref.id || $0.key == ref.id) }
  }

  /// “Claude Opus 5 · High”; a model the server no longer lists keeps its ID.
  func title(_ ref: OpenCodeModelRef) -> String {
    let name = model(ref)?.name ?? ref.id
    return ref.variant.map { "\(name) · \($0.capitalized)" } ?? name
  }
}

/// A row that opens the list of models. `emptyTitle` is what no model means.
struct RoleModelRow: View {
  let title: String
  var hint: String? = nil
  let emptyTitle: String
  let selection: OpenCodeModelRef?
  let choices: ModelChoices
  var isDisabled = false
  let pick: (OpenCodeModelRef?) -> Void
  @State private var isShown = false

  var body: some View {
    Button { isShown = true } label: {
      VStack(alignment: .leading, spacing: 4) {
        LabeledContent {
          HStack(spacing: 5) {
            Text(selection.map(choices.title) ?? emptyTitle).lineLimit(1)
            Image(systemName: "chevron.up.chevron.down")
              .font(.caption.weight(.semibold))
              .foregroundStyle(.tertiary)
              .accessibilityHidden(true)
          }
        } label: {
          Text(title).foregroundStyle(.primary)
        }
        if let hint {
          Text(hint).font(.footnote).foregroundStyle(.secondary)
        }
      }
      .frame(minHeight: 28)
      .contentShape(.rect)
    }
    .buttonStyle(.plain)
    .disabled(isDisabled)
    .accessibilityElement(children: .ignore)
    .accessibilityLabel(title)
    .accessibilityValue(selection.map(choices.title) ?? emptyTitle)
    .accessibilityHint(hint ?? "")
    .accessibilityAddTraits(.isButton)
    .sheet(isPresented: $isShown) {
      RoleModelList(title: title, emptyTitle: emptyTitle, selection: selection, choices: choices) { model in
        isShown = false
        pick(model)
      }
    }
  }
}

private struct RoleModelList: View {
  let title: String
  let emptyTitle: String
  let selection: OpenCodeModelRef?
  let choices: ModelChoices
  let pick: (OpenCodeModelRef?) -> Void
  @State private var query = ""
  @Environment(\.dismiss) private var dismiss

  var body: some View {
    NavigationStack {
      List {
        if query.isEmpty {
          row(emptyTitle, isSelected: selection == nil) { pick(nil) }
        }
        ForEach(providers) { provider in
          Section(provider.title) {
            ForEach(provider.models) { model in modelRow(model) }
          }
        }
      }
      .overlay {
        if choices.models.isEmpty {
          ContentUnavailableView("No Models", systemImage: "cpu", description: Text("The server listed no models."))
        } else if providers.isEmpty {
          ContentUnavailableView.search(text: query)
        }
      }
      .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always), prompt: "Search Models")
      .navigationTitle(title)
      .navigationBarTitleDisplayMode(.inline)
      .screenName("Board › Model")
      .toolbar {
        ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
      }
    }
    .presentationDetents([.medium, .large])
  }

  private var providers: [ModelChoices.Provider] {
    guard !query.isEmpty else { return choices.providers }
    return choices.providers.compactMap { provider in
      var provider = provider
      provider.models = provider.models.filter { $0.name.localizedStandardContains(query) || $0.modelID.localizedStandardContains(query) }
      return provider.models.isEmpty ? nil : provider
    }
  }

  private func isSelected(_ model: OpenCodeModel) -> Bool {
    selection.map { choices.model($0) == model } ?? false
  }

  @ViewBuilder private func modelRow(_ model: OpenCodeModel) -> some View {
    if model.variants.isEmpty {
      row(model.name, isSelected: isSelected(model)) { pick(model.ref) }
    } else {
      Menu {
        Button("Default Effort") { pick(model.ref) }
        ForEach(model.variants, id: \.self) { variant in
          Button(variant.capitalized) { pick(model.ref(variant: variant)) }
        }
      } label: {
        rowLabel(model.name, detail: isSelected(model) ? selection?.variant?.capitalized : nil, isSelected: isSelected(model))
      }
      .buttonStyle(.plain)
    }
  }

  private func row(_ title: String, isSelected: Bool, action: @escaping () -> Void) -> some View {
    Button(action: action) { rowLabel(title, detail: nil, isSelected: isSelected) }
      .buttonStyle(.plain)
  }

  private func rowLabel(_ title: String, detail: String?, isSelected: Bool) -> some View {
    HStack {
      Text(title).foregroundStyle(.primary)
      Spacer(minLength: 8)
      if let detail { Text(detail).foregroundStyle(.secondary) }
      if isSelected {
        Image(systemName: "checkmark").font(.subheadline.weight(.semibold)).foregroundStyle(.tint).accessibilityHidden(true)
      }
    }
    .frame(minHeight: 28)
    .contentShape(.rect)
    .accessibilityElement(children: .combine)
    .accessibilityAddTraits(isSelected ? .isSelected : [])
  }
}
