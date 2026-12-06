import { afterEach, describe, expect, it, vi } from 'vitest';

vi.mock('react', async (original) => ({
  ...(await original<typeof import('react')>()),
  useRef: (value: unknown) => ({ current: value }),
  useState: (value: unknown) => [value, () => undefined],
  useEffect: (effect: () => void) => {
    effect();
  },
}));
vi.mock('react-native', () => ({
  AccessibilityInfo: {},
  Platform: { OS: 'ios' },
  Pressable: 'Pressable',
  ScrollView: 'ScrollView',
  StyleSheet: {
    create: (value: unknown) => value,
    flatten: (style: unknown) => (Array.isArray(style) ? Object.assign({}, ...style.filter(Boolean)) : style),
  },
  Text: 'NativeText',
  View: 'View',
  findNodeHandle: () => 7,
  useWindowDimensions: () => ({ width: 390, height: 844, fontScale: 1 }),
}));
vi.mock('react-native-safe-area-context', () => ({
  useSafeAreaInsets: () => ({ top: 47, bottom: 34, left: 0, right: 0 }),
}));
vi.mock('../../components/ui', async () => ({
  Text: (await import('../../components/ui/text')).Text,
  Button: (await import('../../components/ui/button')).Button,
  SquirrelProgress: 'SquirrelProgress',
  useSquirrelReducedMotion: () => true,
}));

import {
  displayedStrings,
  expandTree,
  installEnglishMode,
  koreanStrings,
  restoreKoreanMode,
} from '../../app/english-mode.test-support';
import { containsHangul, translateText } from '../../components/ui/localization';
import { englishCopy } from './copy.en';
import { notificationJob } from './extraction-job.test-fixtures';
import { extractionJobStatusCopy } from './extraction-job-model';
import { extractionStageCopy, type ExtractionLoadingState } from './extraction-loading-model';
import { ExtractionLoadingScreen } from './extraction-loading-screen';
import { extractionNotificationTime } from './extraction-notification-model';

const base: ExtractionLoadingState = {
  generation: 1,
  jobId: 'test',
  job: notificationJob({ status: 'QUEUED', candidateCount: null }),
  stage: 'QUEUED',
  position: 0.1,
  phase: 'waiting',
};

function loading(state: ExtractionLoadingState, announce = vi.fn()) {
  vi.stubGlobal('requestAnimationFrame', (callback: () => void) => {
    callback();
    return 1;
  });
  vi.stubGlobal('cancelAnimationFrame', () => undefined);
  const tree = expandTree(
    ExtractionLoadingScreen({
      state,
      announce,
      onClose: () => undefined,
      onReload: () => undefined,
      onRetry: () => undefined,
    }),
  );
  return { tree, announce };
}

afterEach(() => {
  restoreKoreanMode();
  vi.unstubAllGlobals();
});

describe('extraction intake in English mode', () => {
  it.each<[string, Partial<ExtractionLoadingState>, readonly string[]]>([
    ['queued', {}, ["We'll start as soon as it's your turn", 'Finding places', 'Check later in notifications']],
    ['collecting', { stage: 'COLLECTING_SOURCE' }, ['Gathering clues from the link', 'Looking through the post for clues to places.']],
    ['organizing', { stage: 'ORGANIZING_PLACES' }, ['Organizing place details', 'Turning the clues into place details.']],
    ['checking', { stage: 'CHECKING_LOCATIONS' }, ['Matching locations on the map', 'Checking place candidates and locations.']],
    ['checking', { phase: 'checking' }, ['Checking the job']],
    ['transferring', { phase: 'transferring' }, ['Loading candidates', 'Fetching the confirmed place candidates.']],
    ['error', { phase: 'error' }, ['Checking is paused', 'Check again', 'You can check again from notifications.']],
    ['hidden result', { phase: 'projection-invalid' }, ["This result can't be shown"]],
  ])('shows the %s state without Korean', (_name, patch, expected) => {
    installEnglishMode([englishCopy]);
    const { tree } = loading({ ...base, ...patch });

    expect(koreanStrings(tree)).toEqual([]);
    expect(displayedStrings(tree)).toEqual(expect.arrayContaining([...expected]));
  });

  it('announces completion and errors in the display language', () => {
    const complete = { ...base, phase: 'complete', stage: 'COMPLETE' } as const;
    expect(loading(complete).announce).toHaveBeenCalledWith('장소 후보가 준비됐어요');
    expect(loading({ ...base, phase: 'error' }).announce).toHaveBeenCalledWith('잠시 확인을 멈췄어요');

    installEnglishMode([englishCopy]);
    expect(loading(complete).announce).toHaveBeenCalledWith('Place candidates are ready');
    expect(loading({ ...base, phase: 'error' }).announce).toHaveBeenCalledWith('Checking is paused');
  });

  it('has English for every stage and job status message', () => {
    installEnglishMode([englishCopy]);
    const jobs = [
      notificationJob({ status: 'QUEUED', candidateCount: null }),
      notificationJob({ status: 'PROCESSING', candidateCount: null }),
      notificationJob({ status: 'READY', candidateCount: 1 }),
      notificationJob({ status: 'READY', candidateCount: 3 }),
      notificationJob({ status: 'NO_CANDIDATE', candidateCount: 0 }),
      notificationJob({ status: 'EXPIRED' }),
      notificationJob({ status: 'FAILED', failureCode: 'PROVIDER_BUDGET_EXHAUSTED', retryable: true }),
      notificationJob({ status: 'FAILED', failureCode: 'RETENTION_NOT_AUTHORIZED' }),
      notificationJob({ status: 'FAILED', retryable: true }),
    ];
    const titles = [
      ...Object.values(extractionStageCopy),
      ...jobs.flatMap((job) => [false, true].map((exhausted) => extractionJobStatusCopy(job, exhausted, new Set()).title)),
    ].map(translateText);

    expect(titles.filter(containsHangul)).toEqual([]);
    expect(titles).toEqual(
      expect.arrayContaining(['1 place candidate is ready', '3 place candidates are ready', 'Extraction in progress']),
    );
  });

  it('shows notification times in English', () => {
    const now = Date.parse('2026-11-21T12:00:00Z');
    const times = ['2026-11-21T11:59:40Z', '2026-11-21T11:55:00Z', '2026-11-21T09:00:00Z', '2026-11-10T09:00:00Z'].map(
      (value) => extractionNotificationTime(value, now),
    );
    expect(times.slice(0, 3)).toEqual(['방금', '5분 전', '3시간 전']);

    installEnglishMode([englishCopy]);
    expect(times.map(translateText).slice(0, 3)).toEqual(['Just now', '5 min ago', '3 hr ago']);
    expect(translateText(times[3]!)).toMatch(/^Nov \d{1,2}$/);
  });
});
