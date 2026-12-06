import type { EnglishCopy } from '../../components/ui/localization';

/** `app-update`의 영어 표시 사전. 형식과 사용법은 `components/ui/localization/runtime.ts`를 따른다. */
export const englishCopy: EnglishCopy = {
  owner: 'app-update',
  status: 'complete',
  entries: {
    '업데이트 확인 중': 'Checking for updates',
    '업데이트가 필요해요': 'Update required',
    '새 버전이 있어요': 'A new version is available',
    '계속 이용하려면 App Store에서 최신 버전으로 업데이트해 주세요.':
      'To keep using the app, update to the latest version on the App Store.',
    'App Store에서 최신 버전으로 업데이트해 주세요.': 'Update to the latest version on the App Store.',
    'App Store를 열지 못했어요. 다시 시도해 주세요.': "Couldn't open the App Store. Please try again.",
    'App Store에서 업데이트': 'Update on the App Store',
    나중에: 'Later',
  },
};
