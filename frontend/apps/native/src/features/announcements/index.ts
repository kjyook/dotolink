export {NativeAnnouncementsFeature,nativeAnnouncementsEnabled} from './feature';
export {AnnouncementsButton} from './announcements-button';
export {NativeAnnouncementsController,type AnnouncementState,type AnnouncementPort} from './model';
export { AnnouncementConfirmationStore, ANNOUNCEMENT_CONFIRMATIONS_KEY } from './confirmation-store';
export type { AnnouncementConfirmationStorage, ConfirmationStoreSnapshot } from './confirmation-store';
export { AutomaticAnnouncementController } from './automatic-controller';
export type { AutomaticAnnouncementContext, AutomaticAnnouncementSnapshot } from './automatic-controller';
export { publicationKey, announcementPaginationWindow } from './publication';
export { createAutomaticAnnouncementSession, createInstalledAnnouncementConfirmationStore } from './automatic-session';
export type { AutomaticAnnouncementSession } from './automatic-session';
export { AutomaticAnnouncements } from './automatic-feature';

/** 영어 표시 사전. 표시 언어가 영어일 때만 app root가 불러온다. */
export function loadEnglishCopy() {
  return (require('./copy.en') as typeof import('./copy.en')).englishCopy;
}
