# Native URL Preview runtime configuration

`EXPO_PUBLIC_PINPOP_API_BASE_URL` is the optional public API origin used by the Native URL
Preview client.

- The value must be an absolute `http` or `https` URL without username or password data.
- The client appends `/api/v1/extraction-previews` to this base URL.
- An absent, empty, or invalid value keeps live Preview requests fail-closed and shows the
  typed configuration-disabled state.
- This public value is not a provider credential. Apify and Gemini secrets must remain in the
  Backend runtime and must never use an `EXPO_PUBLIC_` variable.
- Development fixtures remain selected locally through the `__DEV__`-only controls and do not
  require this value.

Provider activation and paid/live processing remain outside this work item and require the
post-closure execution-record approval defined by the active feature spec.
