import { describe, expect, it } from 'vitest';

import moduleSource from '../../../modules/pinpop-share-ingestion/ios/PinPopShareIngestionModule.swift?raw';
import mutationJournalStoreSource from '../../../modules/pinpop-share-ingestion/ios/PinPopMutationJournalStore.swift?raw';
import moduleConfig from '../../../modules/pinpop-share-ingestion/expo-module.config.json';
import modulePodspec from '../../../modules/pinpop-share-ingestion/ios/PinPopShareIngestion.podspec?raw';
import appSource from '../../../App.tsx?raw';
import shareViewControllerSource from '../../../ios-share-extension/ShareViewController.swift?raw';
import notificationHookSource from './use-native-notification-registration.ts?raw';
import shareGrantHookSource from './use-native-share-grant-registration.ts?raw';
import queueHookSource from './use-extraction-queue.ts?raw';

describe('native extraction mutation journal boundary', () => {
  it('loads APNs-only native metadata only after notification registration starts', () => {
    expect(notificationHookSource).not.toMatch(
      /^import \* as Application from 'expo-application';/m,
    );
    expect(notificationHookSource).toContain("import('expo-application')");
  });

  it('persists each journal before sending its corresponding request', () => {
    expect(
      shareGrantHookSource.indexOf('writeGrantMutationJournal(serializedJournal)'),
    ).toBeLessThan(shareGrantHookSource.indexOf('const response = await awaitNativeRegistration(issue('));
    const putRequest = notificationHookSource.search(
      /const response = await waitForMutation\(\s*optionsRef.current.put\(/,
    );
    const removeRequest = notificationHookSource.search(
      /const response = await waitForMutation\(\s*optionsRef.current.remove\(/,
    );
    const firstJournal = notificationHookSource.indexOf(
      'writeDeviceMutationJournal(serializedJournal)',
    );
    const lastJournal = notificationHookSource.lastIndexOf(
      'writeDeviceMutationJournal(serializedJournal)',
    );
    expect(firstJournal).toBeGreaterThanOrEqual(0);
    expect(lastJournal).toBeGreaterThan(firstJournal);
    expect(putRequest).toBeGreaterThan(firstJournal);
    expect(removeRequest).toBeGreaterThan(lastJournal);
  });

  it('commits responses only through exact-journal native compare-and-set operations', () => {
    expect(shareGrantHookSource).toContain('commitGrantMutation(serializedJournal, publication)');
    expect(shareGrantHookSource).toContain('toNativeShareGrantPublication(response.value)');
    expect(shareGrantHookSource).not.toContain(
      'commitGrantMutation(serializedJournal, response.value)',
    );
    expect(shareGrantHookSource).not.toContain('await nativeModule.publishGrant(');
    expect(shareGrantHookSource).not.toContain('await nativeModule.clearGrantMutationJournal()');
    expect(notificationHookSource).toMatch(
      /commitDeviceRegistrationMutation\(\s*serializedJournal,\s*\{/,
    );
    expect(notificationHookSource).toContain('commitDeviceRevocationMutation(serializedJournal)');
    expect(notificationHookSource).not.toContain(
      'await nativeModule.writeDeviceRegistrationMetadata(',
    );
    expect(notificationHookSource).not.toContain('await nativeModule.clearDeviceMutationJournal()');

    expect(moduleSource).toContain(
      'mutationJournalStoreUnlocked().commitGrant(journal: journal, publication: value)',
    );
    expect(moduleSource).toContain('mutationJournalStoreUnlocked().commitDeviceRegistration(');
    expect(moduleSource).toContain(
      'mutationJournalStoreUnlocked().commitDeviceRevocation(journal: journal)',
    );

    for (const operation of ['commitGrant', 'commitDeviceRegistration', 'commitDeviceRevocation']) {
      const start = mutationJournalStoreSource.indexOf(`func ${operation}`);
      expect(start).toBeGreaterThanOrEqual(0);
      const body = mutationJournalStoreSource.slice(start, start + 1_100);
      expect(body).toContain('guard try matches(journal, name:');
      expect(body.indexOf('try publish')).toBeGreaterThanOrEqual(0);
      expect(body.indexOf('try clear(name:')).toBeGreaterThan(body.indexOf('try publish'));
    }
  });

  it('recovers a published grant before consulting possibly stale private metadata', () => {
    const pendingRead = shareGrantHookSource.indexOf('readGrantMutationJournal()');
    const metadataRead = shareGrantHookSource.indexOf(
      'pending === null && !resetDone ? await nativeModule.readGrantMetadata() : null',
    );
    const journalRecovery = shareGrantHookSource.indexOf('pending ??');

    expect(pendingRead).toBeGreaterThanOrEqual(0);
    expect(metadataRead).toBeGreaterThan(pendingRead);
    expect(journalRecovery).toBeGreaterThan(metadataRead);
    expect(moduleSource).toContain('if disposition == .reuseExisting { return }');
  });

  it('rejects an impossible grant generation and rotates installation identity on sign-out', () => {
    expect(shareGrantHookSource).toContain(
      'response.value.generation !== journal.expectedGrantGeneration + 1',
    );
    const clearStart = moduleSource.indexOf('func clearSharedState()');
    const clearBody = moduleSource.slice(clearStart, clearStart + 1_200);
    expect(clearBody).toContain('"installation-id"');
    expect(clearBody).toContain('"installation-generation"');
    expect(shareGrantHookSource).toContain('await nativeModule.clearSharedState()');
    expect(notificationHookSource).not.toContain('nativeModule.clearSharedState()');
  });

  it('serializes logout cleanup ahead of the next login grant mutation', () => {
    expect(shareGrantHookSource).toContain(
      'enqueueNativeSharedStateMutation(async () =>',
    );
    expect(notificationHookSource).toContain(
      'withNativeSharedStateTransactions(imported.default, signal)',
    );
  });

  it('pauses private extraction operations for the full auth refresh phase', () => {
    expect(appSource).toContain(
      "const extractionAuthenticated = auth.state.phase === 'authenticated'",
    );
    expect(appSource).not.toMatch(
      /const extractionAuthenticated\s*=\s*[^;]*phase === 'refreshing'/,
    );
  });

  it('restores the close action before every explicit share retry', () => {
    const submit = shareViewControllerSource.slice(
      shareViewControllerSource.indexOf('private func submit()'),
      shareViewControllerSource.indexOf('override func viewDidDisappear'),
    );
    expect(submit.indexOf('retry = nil')).toBeLessThan(
      submit.indexOf('submissionTask = Task'),
    );
    expect(submit.indexOf('closeButton.setTitle("닫기", for: .normal)')).toBeLessThan(
      submit.indexOf('submissionTask = Task'),
    );
  });

  it('keeps APNs environment discovery on the supported expo-application boundary', () => {
    expect(notificationHookSource).toContain(
      'Application.getIosPushNotificationServiceEnvironmentAsync()',
    );
    expect(moduleSource).not.toContain('SecTaskCreateFromSelf');
    expect(moduleSource).not.toContain('SecTaskCopyValueForEntitlement');
  });

  it('uses a bridge Swift module name distinct from the Share Extension target', () => {
    expect(moduleConfig.ios.swiftModuleName).toBe('PinPopShareIngestionBridge');
    expect(modulePodspec).toContain("s.module_name = 'PinPopShareIngestionBridge'");
  });

  it('clears owner-visible queue state and request coalescing at every activation epoch', () => {
    expect(queueHookSource).toContain(
      'coalescerRef.current = new ExtractionRequestCoalescer<void>()',
    );
    expect(queueHookSource).toContain('stateRef.current = cleared');
    expect(queueHookSource).toContain('generation !== generationRef.current');
  });
});
