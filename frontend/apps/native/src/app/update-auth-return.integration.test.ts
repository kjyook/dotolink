import { readFileSync } from 'node:fs';
import ts from 'typescript';
import { expect, it, vi } from 'vitest';
import { UpdateEntryDeferral } from './update-entry-deferral';
import type { UpdatePolicyController } from '../features/app-update';
import {
  INITIAL_POST_LOGIN_TUTORIAL_ROUTING_STATE,
  openAuthPresentation,
  closeAuthPresentation,
  routeNativeAuthReturn,
  discardShareTutorial,
} from './post-login-tutorial-routing';

const source = readFileSync(new URL('../../App.tsx', import.meta.url), 'utf8');
const tree = ts.createSourceFile(
  'App.tsx',
  source,
  ts.ScriptTarget.Latest,
  true,
  ts.ScriptKind.TSX,
);
// Execute the actual root callbacks, with only their surrounding platform/UI ports supplied.
function callback(name: string, ports: Record<string, unknown>): (...args: any[]) => void {
  let expression: string | undefined;
  const visit = (node: ts.Node) => {
    if (
      ts.isVariableDeclaration(node) &&
      node.name.getText(tree) === name &&
      node.initializer &&
      ts.isCallExpression(node.initializer)
    )
      expression = node.initializer.arguments[0]?.getText(tree);
    ts.forEachChild(node, visit);
  };
  visit(tree);
  if (!expression) throw new Error('root callback missing: ' + name);
  const js = ts.transpileModule('const callback = ' + expression + ';', {
    compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.CommonJS },
  }).outputText;
  return new Function(...Object.keys(ports), js + '\nreturn callback;')(...Object.values(ports));
}
it.each(['MY_PAGE', 'PLACE_RESOLUTION'] as const)(
  'holds actual OAuth return and session-ready callbacks, preserving %s destination on unlock',
  (origin) => {
    for (const readyFirst of [false, true]) {
      let blocked = true,
        identity = 'authenticated-owner/profile/epoch';
      const queue = new UpdateEntryDeferral({ blocked: () => blocked } as UpdatePolicyController);
      const opened = openAuthPresentation(INITIAL_POST_LOGIN_TUTORIAL_ROUTING_STATE, origin);
      const state = { current: opened.state };
      const surface = vi.fn(),
        authOrigin = { current: origin as string };
      const ports = {
        postLoginRoutingRef: state,
        authOriginRef: authOrigin,
        gatedSharePreview: { current: origin === 'PLACE_RESOLUTION' },
        sharedEntryBinding: { current: null },
        coursePolicyPresentationRef: { current: null },
        authReturnSuppressedRef: { current: false },
        notificationEducationStore: {},
        setAuthPresentationGeneration: vi.fn(),
        updateAuthOrigin: (v: string) => {
          authOrigin.current = v;
        },
        setSurface: surface,
        closeAuthPresentation,
        routeNativeAuthReturn,
        discardShareTutorial,
        acceptNotificationEducationLogin: () => true,
        setAcceptedAnnouncementLogin: vi.fn(),
        placeAuthReturnPendingRef: { current: false },
        setShareTutorialFocusTarget: vi.fn(),
        setPrimaryRoute: vi.fn(),
      };
      const scoped = {
        updateEntries: queue,
        updateSession: { current: () => identity },
        applyInitialAuthentication: callback('applyInitialAuthentication', ports),
        applyAuthReturn: callback('applyAuthReturn', ports),
      };
      const returned = callback('returnFromAuth', scoped),
        ready = callback('completeInitialAuthentication', scoped);
      const event = {
        target: origin === 'MY_PAGE' ? 'me' : 'map',
        presentationGeneration: opened.generation,
      };
      if (readyFirst) {
        ready();
        returned(event);
      } else {
        returned(event);
        ready();
      }
      expect(state.current.authPresentation?.status).toBe('active');
      expect(surface).not.toHaveBeenCalled();
      blocked = false;
      queue.flush();
      expect(surface).toHaveBeenCalledExactlyOnceWith(
        origin === 'MY_PAGE' ? 'SHARE_TUTORIAL' : 'DEV_VALIDATION',
      );
      expect(state.current.authPresentation?.status).toBe('consumed');
    }
  },
);
it('production root wires both callbacks through the policy-aware deferral', () => {
  expect(source).toContain('<NativeAuthProvider onReturnTarget={returnFromAuth}>');
  expect(source).toContain('onSessionReady={completeInitialAuthentication}');
  expect(source).not.toContain('onSessionReady={applyInitialAuthentication}');
});
