import type { LeagueTier } from '@pinpop/shared/acorn-playground';

/** Bundled Figma stickers (see PROVENANCE.md); required in one module so tests can stub them. */
export const PLAYGROUND_ART = {
  ticket: require('./ticket.png') as number,
  ten: require('./ten.png') as number,
  cups: require('./cups.png') as number,
  trophy: require('./trophy.png') as number,
  tile: require('./tile.png') as number,
  acornBrown: require('./acorn-brown.png') as number,
  acornGolden: require('./acorn-golden.png') as number,
  acornGreen: require('./acorn-green.png') as number,
} as const;

export const TIER_ART: Readonly<Record<LeagueTier, number>> = {
  SPROUT: require('./tier-sprout.png') as number,
  LEAF: require('./tier-leaf.png') as number,
  BRANCH: require('./tier-branch.png') as number,
  ACORN: require('./tier-acorn.png') as number,
  GOLDEN_ACORN: require('./tier-golden-acorn.png') as number,
  OAK: require('./tier-oak.png') as number,
};

/** Figma UI pieces exported from design context (back button, button gloss, cup shadow, dealer). */
export const PLAYGROUND_UI = {
  back: require('./back.svg') as number,
  gloss: require('./gloss.svg') as number,
  glossLarge: require('./gloss-large.svg') as number,
  cupShadow: require('./cup-shadow.svg') as number,
  dealer: require('./dealer.png') as number,
} as const;

/** Shared app art reused by the playground (village backdrop, squirrel). */
export const VILLAGE_BACKDROP = require('../../../../assets/coming-soon/village-background.png') as number;
export const PLAYGROUND_SQUIRREL = require('../../../../assets/app-launch/squirrel.png') as number;
