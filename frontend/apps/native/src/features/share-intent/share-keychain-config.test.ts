import { describe, expect, it } from 'vitest';
import source from '../../../plugins/withPinPopShareIngestion.cjs?raw';

describe('generated host Keychain authority', () => {
  it.each([{ existing: [] }, { existing: ['$(AppIdentifierPrefix)com.pinpop.test.share-ingestion'] }])(
    'keeps host credentials private even when existing groups are $existing', ({ existing }) => {
      let host: Record<string, unknown> = {};
      const output = { exports: {} as { withPinPopShareIngestion?: Function } };
      const noop = (config: unknown) => config;
      new Function('module', 'URL', 'require', source)(output, URL, (name: string) => {
        if (name === 'expo/config-plugins') return {
          withDangerousMod: noop, withFinalizedMod: noop, withInfoPlist: noop,
          withEntitlementsPlist(config: unknown, action: Function) {
            host = action({ modResults: { 'keychain-access-groups': existing } }).modResults;
            return config;
          },
          withPlugins: (config: unknown, plugins: Function[]) => plugins.reduce((c, p) => p(c), config),
        };
        if (name.includes('withShareExtensionXcodeProject')) return { withShareExtensionXcodeProject: noop };
        return {};
      });
      output.exports.withPinPopShareIngestion!({}, {
        bundleIdentifier: 'com.pinpop.test', teamId: 'A1B2C3D4E5', apiOrigin: 'https://api.pinpop.test',
      });
      expect(host['keychain-access-groups']).toEqual([
        '$(AppIdentifierPrefix)com.pinpop.test',
        '$(AppIdentifierPrefix)com.pinpop.test.share-ingestion',
      ]);
    },
  );
});
