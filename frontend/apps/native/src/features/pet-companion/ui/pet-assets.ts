import defaultSprite from '../../../../assets/pet-companion/01_default.webp';
import blinkSprite from '../../../../assets/pet-companion/02_eyes_closed.webp';
import liftedSprite from '../../../../assets/pet-companion/03_lifted.webp';
import sleepingSprite from '../../../../assets/pet-companion/04_sleeping.webp';
import acornSprite from '../../../../assets/pet-companion/05_acorn.webp';
import excitedSprite from '../../../../assets/pet-companion/06_excited.webp';
import pettedSprite from '../../../../assets/pet-companion/07_petted.webp';
import alertSprite from '../../../../assets/pet-companion/08_alert.webp';
import thinkingSprite from '../../../../assets/pet-companion/09_thinking.webp';
import greetingSprite from '../../../../assets/pet-companion/10_greeting.webp';
import peekImage from '../../../../assets/pet-companion/peek.png';

/** R3 pose mapping. Each sprite loops by itself; code only chooses which one to show. */
export const PET_POSES = [
  'idle', 'blink', 'lifted', 'sleeping', 'acorn', 'excited', 'petted', 'alert', 'thinking', 'greeting',
] as const;
export type PetPose = (typeof PET_POSES)[number];

export const PET_SPRITES: Readonly<Record<PetPose, number>> = {
  idle: defaultSprite,
  blink: blinkSprite,
  lifted: liftedSprite,
  sleeping: sleepingSprite,
  acorn: acornSprite,
  excited: excitedSprite,
  petted: pettedSprite,
  alert: alertSprite,
  thinking: thinkingSprite,
  greeting: greetingSprite,
};

export const PET_PEEK_IMAGE: number = peekImage;
