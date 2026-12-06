/** Bundled artwork used by the village. Kept in one module so tests can replace the binaries. */
export const VILLAGE_BACKGROUND = require('../../../../assets/coming-soon/village-background.png') as number;
/** App-launch default squirrel (Coat 01-acorn); the village never loads the user's My Home avatar. */
export const VILLAGE_SQUIRREL = require('../../../../assets/app-launch/squirrel.png') as number;
export const VILLAGE_SQUIRREL_SOURCE = { key: 'default-landing-squirrel-bd47fc7b', module: VILLAGE_SQUIRREL } as const;
/** Jua (SIL OFL 1.1), the village title face, also used for the building signboards. */
export const VILLAGE_SIGN_FONT = require('../../../../assets/fonts/Jua-Regular.ttf') as number;
