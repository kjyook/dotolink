# Schedule flow verification

These files are test-only. The product entry does not import them, and no production environment variable, route, flag, schema or deployment setting is introduced.

The Native Vitest project includes `synthetic-transport.test.ts` and the parent `recommendation-composition.integration.test.tsx`. The latter runs the production AuthProvider, flow hook, screen actions, detail feature and authenticated requesters in two continuous synthetic paths, including detail retry, same-owner foreground recovery and late-response logout fencing. Native OS primitives and hook scheduling are adapted for Node; this is not visual or gesture evidence.

The current approved verification policy separates static iOS rendering and automated state regressions from the user's manual gestures. The user asked the agent not to perform OS gestures and to install the rebuilt app for direct testing. Do not run the XCTest gesture runner below under that instruction.

For a future explicitly authorized gesture session on a Mac with Xcode, CocoaPods and the iOS 26.5 runtime, the existing runner is:

```sh
node frontend/apps/native/src/features/execution-queue/verification/ios-check.cjs regular
node frontend/apps/native/src/features/execution-queue/verification/ios-check.cjs small
node frontend/apps/native/src/features/execution-queue/verification/ios-check.cjs large
```

The runner copies the checkout without `.env` files into `/private/tmp/pinpop-schedule-ui-runtime`, substitutes a test-only entry, builds `com.pinpop.scheduleverification`, creates a new task-owned simulator and deletes that simulator after the run. Existing simulators and user sessions are not used. Existing build inputs use synthetic origins only; HTTP responses stay in process. Evidence goes to `/private/tmp/pinpop-schedule-ui-evidence` with source/bundle hashes and the actual XCTest result. A failed runner connection is a failed run, not an application test pass.

`regular` uses iPhone 17 Pro and `small` uses iPhone SE 3. `large` requests larger text and reduced motion on its own simulator. A runner exit alone does not complete AC10. Under the current policy, capture real iOS static renders with current production components and synthetic data, without agent taps, swipes or drags. Record source/bundle identity, device size and each visible result, and distinguish a feature fixture from the full application shell. Automated regressions cover state transitions and layout contracts; they do not prove OS gesture behavior or VoiceOver.

Edge Back completion/cancellation, keyboard interaction, sheet gestures, ten-place drag cancellation/drop and boundary auto-scroll, actual focus return and assistive technology interaction remain for the user's direct device check. Label these as unobserved/pending user verification, not Pass. Inspect final row/CTA visibility and date/time layouts on the actual static renders. Record each observation against the final candidate; screenshots may be reused only when their relevant production source bytes are unchanged.

The synthetic detail's `ENRICHMENT_ABSENT` state is a valid saved-card detail without enrichment. Synthetic recommendation READY does not prove real provider availability, input eligibility, embedding quality or local database readiness. Actual Android OS observation remains separate from the required Node Back/keyboard adapter tests.
