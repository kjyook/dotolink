import type { EnglishCopy } from '../components/ui/localization';

/**
 * 영어 표시 사전을 모두 불러온다. 표시 언어가 영어일 때만 호출하므로 `ko`에서는 사전 모듈을
 * 불러오지 않는다. 공통 사전과 shell 사전을 먼저 두고 feature 사전은 각 public entry로 받는다.
 * feature를 추가하면 `copy.en.ts`와 public entry의 `loadEnglishCopy`를 만들고 여기에 등록한다.
 */
export function loadEnglishCopies(): EnglishCopy[] {
  return [
    (
      require('../components/ui/localization/common-copy.en') as typeof import('../components/ui/localization/common-copy.en')
    ).commonEnglishCopy,
    (require('./copy.en') as typeof import('./copy.en')).englishCopy,
    (require('../features/acorn-playground') as typeof import('../features/acorn-playground')).loadEnglishCopy(),
    (require('../features/announcements') as typeof import('../features/announcements')).loadEnglishCopy(),
    (require('../features/app-launch') as typeof import('../features/app-launch')).loadEnglishCopy(),
    (require('../features/app-settings') as typeof import('../features/app-settings')).loadEnglishCopy(),
    (require('../features/app-update') as typeof import('../features/app-update')).loadEnglishCopy(),
    (require('../features/archive') as typeof import('../features/archive')).loadEnglishCopy(),
    (require('../features/auth') as typeof import('../features/auth')).loadEnglishCopy(),
    (require('../features/coming-soon') as typeof import('../features/coming-soon')).loadEnglishCopy(),
    (require('../features/community-board') as typeof import('../features/community-board')).loadEnglishCopy(),
    (require('../features/community-village') as typeof import('../features/community-village')).loadEnglishCopy(),
    (require('../features/execution-queue') as typeof import('../features/execution-queue')).loadEnglishCopy(),
    (require('../features/extraction-jobs') as typeof import('../features/extraction-jobs')).loadEnglishCopy(),
    (require('../features/map') as typeof import('../features/map')).loadEnglishCopy(),
    (require('../features/my-home') as typeof import('../features/my-home')).loadEnglishCopy(),
    (require('../features/my-info') as typeof import('../features/my-info')).loadEnglishCopy(),
    (require('../features/naver-bookmark-import') as typeof import('../features/naver-bookmark-import')).loadEnglishCopy(),
    (require('../features/notification-education') as typeof import('../features/notification-education')).loadEnglishCopy(),
    (require('../features/notifications') as typeof import('../features/notifications')).loadEnglishCopy(),
    (require('../features/place-candidate-selection') as typeof import('../features/place-candidate-selection')).loadEnglishCopy(),
    (require('../features/post-extraction-history') as typeof import('../features/post-extraction-history')).loadEnglishCopy(),
    (require('../features/product-analytics') as typeof import('../features/product-analytics')).loadEnglishCopy(),
    (require('../features/saved-place-card-detail') as typeof import('../features/saved-place-card-detail')).loadEnglishCopy(),
    (require('../features/share-intent') as typeof import('../features/share-intent')).loadEnglishCopy(),
    (require('../features/share-tutorial') as typeof import('../features/share-tutorial')).loadEnglishCopy(),
    (require('../features/support') as typeof import('../features/support')).loadEnglishCopy(),
    (require('../features/url-preview') as typeof import('../features/url-preview')).loadEnglishCopy(),
  ];
}
