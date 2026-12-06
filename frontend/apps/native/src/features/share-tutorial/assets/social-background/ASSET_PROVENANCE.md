# Share tutorial social-background fixtures

These files are repository-owned technical fixtures for the optional `SOCIAL_CONTENT` image and
video background contract. They are not the final owner-selected production artwork. Omitting the
public background prop continues to render the existing synthetic artwork; a later work item can
inject an owner-selected local asset without changing the renderer contract.

## Provenance and license

- Source: generated specifically for PinPop on 2026-09-03 from original geometric gradients and
  circles; no third-party visual, audio, font, user content, or provider content was used.
- Copyright: PinPop repository contributors.
- License: same license and usage terms as the PinPop repository.
- Generation: Core Graphics produced the PNG frames and AVFoundation encoded the frame sequence.
  The MP4 writer was configured with no audio input, so the file has one video track and no audio
  track.

## Audited metadata

| File | Purpose | Bytes | Dimensions | Duration | Codec / tracks |
| --- | --- | ---: | --- | ---: | --- |
| `fixture-image.png` | Bundled-image fixture | 178,922 | 360 × 640 | N/A | PNG |
| `fixture-video-poster.png` | Required bundled-video poster | 175,733 | 360 × 640 | N/A | PNG |
| `fixture-video.mp4` | Bundled-video fixture | 127,558 | 360 × 640 | 3.0 s | H.264 (`avc1`), one video track, no audio track |

The focused asset test verifies these properties and the approved limits: image ≤ 6 MiB, poster ≤
2 MiB, and H.264/no-audio video ≤ 15 seconds and ≤ 12 MiB.
