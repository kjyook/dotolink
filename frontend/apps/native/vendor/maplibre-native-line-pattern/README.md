# MapLibre Native iOS line-pattern distribution

This directory pins a PinPop-specific patch to MapLibre Native `ios-v6.26.0`
commit `29f90974f05991752f8c40354ed8adc73b116b52`. The renderer patch
changes only the two PinPop subway/railway track layers when both constant
pattern IDs equal `pinpop-v3-public-transit-subway-track-01`. Other line
patterns retain the upstream centered-strip calculation.

`renderer.patch` contains rendering semantics and focused iOS render fixtures.
`xcode-compatibility.patch` only raises the Bazel dynamic XCFramework and
render-test deployment versions for the current Xcode toolchain and removes
simulator test provisioning profiles. The observed binary `minos` is
provenance, not a promise of a minimum supported iOS version.

To rebuild, initialize upstream submodules and run
`scripts/native/build-maplibre-line-pattern-xcframework.sh <clean-upstream-checkout>`
from the PinPop repository. Set `BAZEL` to a Bazel 8.5.0 executable if it is
not on `PATH`; `BAZEL_OUTPUT_USER_ROOT` may point to a disposable cache.
The script refuses a wrong or dirty upstream checkout, verifies both patches,
regenerates the GL shader, runs focused fixtures, builds optimized device and
simulator slices, and writes the archive and machine-readable manifest.
It restores the upstream source patch on exit.

The distributed XCFramework uses the default drawable/OpenGL renderer. For
the W3 iOS simulator GL and Metal render validation, set
`PINPOP_RUN_IOS_RENDER_TESTS=1`, `PINPOP_IOS_SIMULATOR_DEVICE` and
`PINPOP_IOS_SIMULATOR_VERSION` when invoking the rebuild script. It executes
eight normal fixtures and three test-build-only A/B midpoint fade fixtures
(target track, legacy lines, data-driven pattern ID) on each backend. The
midpoint macro is never used to build the distributed XCFramework; it checks
shader blending, not a live camera transition.

`node scripts/native/verify-maplibre-line-pattern-xcframework.mjs` independently
checks archive entries, provenance hashes, slice architectures and actual Mach-O
build versions. W4 owns the Expo integration and owner simulator visual verdict.
