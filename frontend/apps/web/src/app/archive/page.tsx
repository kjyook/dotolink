'use client';

import { useMemo } from 'react';
import { projectAuthProblemAction } from '@pinpop/shared/auth';
import { projectSavedPlaceLibraryAuthAction } from '@pinpop/shared/saved-place-card-library-list-client';

import {
  ArchiveLibraryScreen,
  type ArchiveLibraryAuthMode,
  type ArchiveLibraryPort,
} from '@/features/archive';
import {
  SavedPlaceImagesQuery,
  requestNeutralSavedPlaceLibrary,
  requestSavedPlaceLibrary,
  requestSavedPlaceLibraryFavorite,
  requestSavedPlaceLibraryKeywords,
  requestSavedPlaceLibraryRemoval,
  useAuth,
} from '@/features/auth';
import { useShareTutorial } from '@/features/share-tutorial';

const NAVER_ARCHIVE = process.env.NEXT_PUBLIC_PINPOP_PLACE_PROFILE === 'NAVER_V1';

function archiveAuthMode(state: ReturnType<typeof useAuth>['state']): ArchiveLibraryAuthMode {
  if (state.kind === 'anonymous') return 'login';
  if (state.kind === 'policy-required') return 'policy';
  if (state.kind === 'authenticated') {
    return state.account.policyAcceptanceRequired ? 'policy' : 'authenticated';
  }
  if (state.kind === 'retryable-error' || state.kind === 'terminal-error') return 'terminal';
  return 'loading';
}

export default function ArchivePage() {
  const auth = useAuth();
  const { openTutorial } = useShareTutorial();
  const {
    currentAuthenticatedPrincipalEpoch,
    handleSavedPlaceLibraryAuthProjection,
    login,
    principalEpoch,
    recoverSavedPlaceLibraryAuth,
    state,
    submitPolicy,
  } = auth;
  const port = useMemo<ArchiveLibraryPort>(
    () => ({
      list: NAVER_ARCHIVE ? requestNeutralSavedPlaceLibrary : requestSavedPlaceLibrary,
      neutral: NAVER_ARCHIVE,
      keywords: requestSavedPlaceLibraryKeywords,
      favorite: requestSavedPlaceLibraryFavorite,
      remove: requestSavedPlaceLibraryRemoval,
      onAuthProblem: async (problem, retryNotBeforeEpochMs, alreadyRanAutomaticAuth) => {
        if (currentAuthenticatedPrincipalEpoch() !== principalEpoch) return false;
        const projection = projectSavedPlaceLibraryAuthAction(
          projectAuthProblemAction(problem.code, 'web'),
          { channel: 'web', alreadyRanAutomaticAuth, retryNotBeforeEpochMs },
        );
        handleSavedPlaceLibraryAuthProjection(projection);
        if (projection.result === 'auto-auth-once') {
          return recoverSavedPlaceLibraryAuth(projection.operation, principalEpoch);
        }
        return false;
      },
    }),
    [
      currentAuthenticatedPrincipalEpoch,
      handleSavedPlaceLibraryAuthProjection,
      principalEpoch,
      recoverSavedPlaceLibraryAuth,
    ],
  );
  return (
    <ArchiveLibraryScreen
      renderPlaceImages={(options) => <SavedPlaceImagesQuery {...options} />}
      authMode={archiveAuthMode(state)}
      principalEpoch={principalEpoch}
      port={port}
      onLogin={() => void login()}
      onPolicy={() => void submitPolicy()}
      onTutorial={() => openTutorial('MANUAL_ARCHIVE')}
    />
  );
}
