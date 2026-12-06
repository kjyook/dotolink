import dotoLinkIcon from '../../../assets/branding/app-logo.png';
import nearbyShareIcon from './assets/app-icons/figma-airdrop.png';
import directMessageIcon from './assets/app-icons/figma-dm.png';
import socialIcon from './assets/app-icons/figma-instagram.png';
import messageIcon from './assets/app-icons/figma-messages.png';
import noteIcon from './assets/app-icons/figma-notes.png';

export const SHARE_TUTORIAL_APP_ICON_SOURCES = {
  directMessage: directMessageIcon,
  message: messageIcon,
  nearbyShare: nearbyShareIcon,
  note: noteIcon,
  pinpop: dotoLinkIcon,
  social: socialIcon,
} as const;

export type ShareTutorialAppIconName = keyof typeof SHARE_TUTORIAL_APP_ICON_SOURCES;
