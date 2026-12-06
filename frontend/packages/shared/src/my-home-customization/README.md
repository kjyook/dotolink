# My-home customization contract

Pure catalog, strict readers and draft actions for the Approved launch: 12 colors,
three complete pajamas, six furniture items and three themes. Import from
`@pinpop/shared/my-home-customization`; no network, auth, UI or storage lives here.

- A selection has exactly `bodyId`, `outfitId` and `home`. Color/theme are required;
  pajamas and each furniture slot may be null. Every field is required. Removed
  accessory fields are errors even when empty; there is no compatibility engine.
- `readMyHomeSelection` validates the finite catalog and item slot and returns a
  detached copy. It never repairs a GET or overwrites an unknown value with defaults.
- `decodeMyHomeJson` enforces 8 KiB UTF-8 and rejects duplicate members before typed
  decoding. Transport callers supply raw bytes, not already lossy parsed JSON.
- Preview may contain unowned items. `requireMyHomeSelectionOwned` is a separate
  save-boundary check, repeated authoritatively by the subsequent Backend.
- The strict accepted-state/client request reader is not a Backend pre-lock catalog
  adjudicator. W2/W3 split structural syntax from locked receipt replay and the
  current catalog/business outcome (including terminal ITEM_NOT_FOUND).
- `transitionMyHomeDraft` changes only the chosen color, pajama or room slot without
  mutating its input. No-op retains the current selection. `restoreMyHomeDraft`
  copies an entry/pre-try-on snapshot; no action performs I/O or automatic Save.
- A default factory is not permission to initialize a failed GET. Unsupported
  versions fail explicitly. Success correlates to request ID; receipt replay is a
  historical terminal result and requires HomeState refresh for current state.
- HomeState, wallet, offers, quests and common errors belong to W2.

`fixtures/launch-v1.json` is a test/authoring-only transcription of the approved
catalog and 48 avatar states, plus 21 retired IDs as negative inputs. Production
code never imports it. W2 uses it for independent Backend parity. Native QA consumes
actual production complete-image mappings. Technical checks do not prove artwork quality; Main's
full-size inspection and owner visual acceptance remain separate requirements.
