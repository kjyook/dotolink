# Default Landing Page artwork

Downloaded unchanged from the owner-selected [홈 화면(지도) / Default Landing Page](https://www.figma.com/) on 2026-10-13 KST.

| File | Figma node | SHA-256 |
| --- | --- | --- |
| squirrel.png | 4465:31959 / Coat 01-acorn | bd47fc7b3c95d934806ca4184be395fff3e9094e1977de06d482ba097bbba6c3 |
| wordmark.png | 4465:32677 / image 1 | c93166c48945a3d2fd5a03bbacb658a43794815258400a9a7dfeb9470359091f |
| tagline.png | 4482:103 / image 2 | 169856fa6762badcc96f7f64b72effd5590c21d3e3daaf0c0a61dc8c9a790a7a |

`AppLaunchPresentation` overlays the continuously mounted product shell for approximately one second. The existing share listener and cold/warm URL routing run from the first render; the overlay hides only shell touch/accessibility during its brief presentation. Development validation and standalone tutorial review bypass the presentation. The mascot reuses the existing optional Skia complete-artwork renderer and tail motion, with the original PNG as the reduced-motion/unavailable-renderer fallback. The tagline retains the Figma 120×20 crop of its 120×40 image. Native system chrome is supplied by the OS.
