import React from 'react';
import { expect, it } from 'vitest';
import { mountReact } from '../app-launch/react-mount.test-support';
import { bindInstalledUpdatePolicy, useUpdatePresentation } from './policy-store';
import { UpdatePolicyController } from './policy-controller';
import { parseClientReleasePolicy, IOS_APP_STORE_URL } from '@pinpop/shared';
it('retains an existing modal while deferring new automatic modals until the policy unlocks', async () => {
  let enabled = false,
    revision = 0;
  const controller = new UpdatePolicyController({
    platform: 'ios',
    installedVersion: '1.0.4',
    monotonic: Date.now,
    wallClock: Date.now,
    storage: { read: async () => null, write: async () => {} },
    request: async () =>
      parseClientReleasePolicy({
        schemaVersion: 1,
        platform: 'IOS',
        enabled,
        revision,
        minimumSupportedVersion: '1.0.5',
        recommendedVersion: '1.0.5',
        storeUrl: IOS_APP_STORE_URL,
      })!,
  });
  bindInstalledUpdatePolicy(controller);
  const host = mountReact();
  function Presentations({ next }: { next: boolean }) {
    const retained = useUpdatePresentation(true),
      newlyArrived = useUpdatePresentation(next);
    return React.createElement('Presentation', { retained, newlyArrived });
  }
  const render = (next = false) => host.render(<Presentations next={next} />);
  try {
    await controller.retry();
    render();
    expect(host.all().find((n) => n.type === 'Presentation')!.props).toMatchObject({
      retained: true,
      newlyArrived: false,
    });
    enabled = true;
    revision++;
    await controller.retry();
    render(true);
    expect(host.all().find((n) => n.type === 'Presentation')!.props).toMatchObject({
      retained: true,
      newlyArrived: false,
    });
    enabled = false;
    revision++;
    await controller.retry();
    render(true);
    expect(host.all().find((n) => n.type === 'Presentation')!.props).toMatchObject({
      retained: true,
      newlyArrived: true,
    });
  } finally {
    host.unmount();
    controller.dispose();
  }
});
