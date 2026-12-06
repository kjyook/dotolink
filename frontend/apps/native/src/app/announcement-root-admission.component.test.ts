const { readFileSync } = require('node:fs') as { readFileSync: (path: string, encoding: string) => string };
import ts from 'typescript';
import { expect, it } from 'vitest';
const source = ts.createSourceFile('App.tsx', readFileSync('frontend/apps/native/App.tsx', 'utf8'), ts.ScriptTarget.Latest, true, ts.ScriptKind.TSX);
function jsx(name: string) {
  const found: (ts.JsxOpeningElement | ts.JsxSelfClosingElement)[] = [];
  function visit(node: ts.Node) {
    if ((ts.isJsxOpeningElement(node) || ts.isJsxSelfClosingElement(node)) && node.tagName.getText() === name) found.push(node);
    ts.forEachChild(node, visit);
  }
  visit(source); return found;
}
function expression(node: ts.JsxOpeningElement | ts.JsxSelfClosingElement, name: string) {
  const attribute = node.attributes.properties.find(p => ts.isJsxAttribute(p) && p.name.getText() === name) as ts.JsxAttribute;
  if (!attribute?.initializer || !ts.isJsxExpression(attribute.initializer) || !attribute.initializer.expression) throw new Error(`Missing ${name}`);
  return attribute.initializer.expression.getText();
}
function initializer(name: string) {
  let value = '';
  function visit(node: ts.Node) {
    if (ts.isVariableDeclaration(node) && node.name.getText() === name && node.initializer) value = node.initializer.getText();
    ts.forEachChild(node, visit);
  }
  visit(source); if (!value) throw new Error(`Missing ${name}`); return value;
}
function evaluate(expression: string, values: Record<string, unknown>) {
  return new Function(...Object.keys(values), `return (${expression});`)(...Object.values(values));
}
it('blocks actual App outer share/bootstrap/detail/keyboard/transition inputs before education and announcements', () => {
  const primary = jsx('PrimaryRouteContent'); expect(primary).toHaveLength(1);
  const gate = expression(primary[0]!, 'educationMapAvailable');
  const safe = { productMapActive: true, extractionModalOpen: false, mapPlaceSheetOpen: false,
    mapSearchDetailOpen: false, homeSubpageOpen: false, keyboardVisible: false, pendingSharedEntry: null,
    sharedEntryBinding: { current: null }, createdExtractionJob: null, extractionFocusPending: false };
  expect(evaluate(gate, safe)).toBe(true);
  const interruptions = { productMapActive: false, extractionModalOpen: true, mapPlaceSheetOpen: true,
    mapSearchDetailOpen: true, homeSubpageOpen: true, keyboardVisible: true, pendingSharedEntry: {},
    sharedEntryBinding: { current: {} }, createdExtractionJob: {}, extractionFocusPending: true };
  for (const [name, value] of Object.entries(interruptions)) expect(evaluate(gate, { ...safe, [name]: value }), name).toBe(false);
});
it('blocks actual App auth/route/manual/settings/support/push/extraction surfaces with no reciprocal auto-modal gate', () => {
  const gate = initializer('educationAvailable');
  const safe = { update: {snapshot:{prompt:'allowed'}}, educationMapAvailable: true, primaryContentVisible: true, route: 'map', authPresentation: null, mapPresentationBusy: false,
    notificationsOpen: false, settingsOpen: false, settingsMenuOpen: false, extractionQueue: { loadingState: null, resultState: { kind: 'closed' } },
    pushResolution: null, auth: { notificationPrincipalEpoch: 7 }, mapSubpageOpen: false, announcementsOpen: false, supportModalVisible: false };
  expect(evaluate(gate, safe)).toBe(true);
  expect(evaluate(gate,{...safe,update:{snapshot:{prompt:'required'}}})).toBe(false);
  expect(evaluate(gate,{...safe,update:{snapshot:{prompt:'recommended'}}})).toBe(false);
  const interruptions = { educationMapAvailable: false, primaryContentVisible: false, route: 'me', authPresentation: {}, mapPresentationBusy: true,
    notificationsOpen: true, settingsOpen: true, settingsMenuOpen: true,
    pushResolution: { owner: 7 }, mapSubpageOpen: true, announcementsOpen: true, supportModalVisible: true };
  for (const [name, value] of Object.entries(interruptions)) expect(evaluate(gate, { ...safe, [name]: value }), name).toBe(false);
  for (const extractionQueue of [{ loadingState: {}, resultState: { kind: 'closed' } }, { loadingState: null, resultState: { kind: 'selection' } }])
    expect(evaluate(gate, { ...safe, extractionQueue })).toBe(false);
  expect(gate).not.toContain('automaticAnnouncementOpen');
  const host = jsx('NativeEntryAnnouncements'); expect(host).toHaveLength(1);
  expect(expression(host[0]!, 'available')).toBe('educationAvailable && automaticMapReady && !activeReplay && !shareSetupGuidePresented');
  expect(expression(host[0]!, 'education')).toContain('mapAvailable: educationAvailable && automaticMapReady && !shareSetupGuidePresented');
  expect(expression(host[0]!, 'ownsOwner')).toContain('currentMyHomePrincipalEpoch');
  expect(expression(host[0]!, 'port')).toContain('currentMyHomePrincipalEpoch');
  const observedMap = jsx('MapHomeScreen').filter(node => node.attributes.properties.some(p => ts.isJsxAttribute(p) && p.name.getText() === 'onPresentationBusyChange'));
  expect(observedMap).toHaveLength(1); expect(expression(observedMap[0]!, 'onPresentationBusyChange')).toBe('mapPresentationObserver');
  expect(initializer('productMapActive')).toContain("surface === 'PRIMARY'");
});

it('requires a current observed map state and fences an old owner callback', () => {
  const ready = initializer('automaticMapReady');
  expect(evaluate(ready, { mapPresentation: null, auth: { notificationPrincipalEpoch: 7 } })).toBe(false);
  expect(evaluate(ready, { mapPresentation: { owner: 6, busy: false }, auth: { notificationPrincipalEpoch: 7 } })).toBe(false);
  expect(evaluate(ready, { mapPresentation: { owner: 7, busy: true }, auth: { notificationPrincipalEpoch: 7 } })).toBe(false);
  expect(evaluate(ready, { mapPresentation: { owner: 7, busy: false }, auth: { notificationPrincipalEpoch: 7 } })).toBe(true);
});
