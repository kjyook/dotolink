# Shared loading squirrel

The two transparent 512 × 512 WebP frames are the user-approved gallop v2 from
2026-10-12: `gathered.webp` lowers the head/chest while gathering the short paws;
`kick.webp` preserves the approved rear-leg kick. Both were generated from the
app's squirrel reference and copied from the approved preview without further
visual edits.

`SquirrelRunner` mirrors both left-facing drawings, switches at 230 ms in a
500 ms loop, and adds at most 1.8% vertical movement. The feet align at source
pixel y=458. Both frames stay mounted; Android's image fade is disabled.
Reduced motion, inactive loading, and app backgrounding use the gathered pose.

Map loading and place finding share these frames and `SquirrelTrail`. The dirt
color and grass reuse the existing `map-home-loading/vectors.json`; both loaders
use the same `squirrel-progress/footprints.json` drawings, 11px size, 102° rotation
and empty/filled layer opacity. Each caller retains its progress clock. The sprite loop is
decorative and never advances extraction progress.
