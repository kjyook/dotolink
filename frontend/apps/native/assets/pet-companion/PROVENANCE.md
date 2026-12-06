# Pet companion assets

Spec: `docs/specs/features/squirrel-pet-companion/spec.md` R14. Total budget 4 MiB, no remote URLs.

- Sprites `01_default`…`10_greeting`: owner-supplied animated sprites (`dotolink_pet_sprites/gif/*.gif`, 300×300, alpha) re-encoded for the app as 240×240, 15 fps, lossy q70 animated WebP (`ffmpeg fps=15,scale=240:240` → `img2webp -lossy -q 70 -m 6 -d 67`). Pose mapping: R3.
- `peek.png`: the static hidden-state peek (Figma `public-design` frame 14 in container `6781:1838`): the default squirrel rotated 45° with only the face inside the right edge, tail removed, 216×392.

| File | Bytes | SHA-256 |
| --- | --- | --- |
| `01_default.webp` | 217154 | `d3cb5af369d688f6a1c60cb125765c8632d9a864d91b406032e02f2f189481a2` |
| `02_eyes_closed.webp` | 218540 | `d89f1a288ece01cc4500e964075502abf56ad301eb29349fc30adb25d9465caf` |
| `03_lifted.webp` | 129660 | `75e16337575f79976543ad4836d1efb0c873194c62ad9bbb2407025fb7a66e97` |
| `04_sleeping.webp` | 260350 | `24bc353121ac323a050d220d3491d461b23334b722bf4a82f5ce6c7337ba5b13` |
| `05_acorn.webp` | 153320 | `626bb82a5867d4d4b6c88180d51e3bc1fe55f08f7f822252a54f47ce033e392f` |
| `06_excited.webp` | 140728 | `632c7fc2ded135755400cd9539989bf9b0e2ef86af9742af9ef29f9b2d17beed` |
| `07_petted.webp` | 153000 | `efb8a4c921d91db88e0a5a03e756b7878333a7f85992a50fcff4869e631ae596` |
| `08_alert.webp` | 79616 | `1ae787b9f60309198072831cec98b7cf49e6fb55cc8496c2bfa0d9d5deb22634` |
| `09_thinking.webp` | 311242 | `49a6d8160c63dec812fd05996b2edb7dc9b948badc145a236515f61f01785b35` |
| `10_greeting.webp` | 144228 | `6e6017bbb8956650eada1b69cc0571b8aa53d755e7c78a1eccb76ea4259343f6` |
| `peek.png` | 84970 | `689d9fefc2f7f20eb11ec27d6b4f0b98321a248d591ad916d01bc2bf5c1fae74` |

Total: 1892808 bytes.

## Icons

`icons/*.svg` are Feather (MIT) outline glyphs redrawn per the Figma `6781:1838` pet flow and pre-tinted per tone (action, white, ink, tertiary, setting). They are rendered through expo-image like the shared DP icons.
