import { readFileSync } from 'node:fs';
import ts from 'typescript';
import { afterEach, expect, it, vi } from 'vitest';
import {hooks} from '../features/auth/place-images-lifecycle-test-support';

// Inspect and evaluate the real App's presentation expressions without booting auth/provider runtimes.
function source(path: string) {
  return ts.createSourceFile(
    path,
    readFileSync(path, 'utf8'),
    ts.ScriptTarget.Latest,
    true,
    ts.ScriptKind.TSX,
  );
}
function nodes(root: ts.Node, name: string) {
  const result: (ts.JsxOpeningElement | ts.JsxSelfClosingElement)[] = [];
  const visit = (node: ts.Node) => {
    if (
      (ts.isJsxOpeningElement(node) || ts.isJsxSelfClosingElement(node)) &&
      node.tagName.getText() === name
    )
      result.push(node);
    ts.forEachChild(node, visit);
  };
  visit(root);
  return result;
}
function expression(node: ts.JsxOpeningElement | ts.JsxSelfClosingElement, name: string) {
  const attribute = node.attributes.properties.find(
    (p) => ts.isJsxAttribute(p) && p.name.getText() === name,
  ) as ts.JsxAttribute;
  if (
    !attribute?.initializer ||
    !ts.isJsxExpression(attribute.initializer) ||
    !attribute.initializer.expression
  )
    throw new Error(`Missing ${name}`);
  return attribute.initializer.expression;
}
const app = source('frontend/apps/native/App.tsx');
const productHome = nodes(app, 'MapHomeScreen').filter((node) =>
  node.attributes.properties.some(
    (p) => ts.isJsxAttribute(p) && p.name.getText() === 'renderSummary',
  ),
);
it.each(['android', 'ios'])(
  'uses the actual App %s flags to select the native sheet without changing the legacy path',
  (OS) => {
    const home = productHome;
    expect(home).toHaveLength(1);
    expect(nodes(app, 'MapHomeScreen')).toHaveLength(2); // The anonymous map keeps its existing composition.
    const sheet = { production: true };
    for (const search of [false, true])
      for (const visits of [false, true]) {
        const evaluate = (node: ts.Expression) =>
          new Function(
            'Platform',
            'nativeMapSearchEnabled',
            'nativeLocationVisitsEnabled',
            'NativeMapSheet',
            `return (${node.getText()});`,
          )(
            { OS },
            () => search,
            () => visits,
            sheet,
          );
        expect(evaluate(expression(home[0]!, 'NativeSheet'))).toBe(
          search || visits ? sheet : undefined,
        );
        expect(evaluate(expression(home[0]!, 'nativeSheetMode'))).toBe(
          OS === 'android' ? 'summary-only' : undefined,
        );
      }
  },
);
it('forwards the distinct expansion callback through the actual summary and MapHomeScreen composition', () => {
  const summary = nodes(app, 'SavedPlacePinSummary');
  expect(summary).toHaveLength(1);
  expect(expression(summary[0]!, 'onExpand').getText()).toBe('onExpand');
  expect(expression(summary[0]!, 'onDetail').getText()).toBe('onDetail');
  expect(expression(productHome[0]!, 'renderSummary').getText()).toContain('onExpand,');
  const host = nodes(
    source('frontend/apps/native/src/features/map/map-validation-screen.tsx'),
    'NativeSavedPlaceMapHost',
  );
  expect(host).toHaveLength(1);
  expect(expression(host[0]!, 'nativeSheetMode').getText()).toBe('nativeSheetMode');
});

afterEach(() => hooks.reset());
it('loads cold-map and newly saved source previews without opening archive, and fences late owner responses', async () => {
  const declaration=source('frontend/apps/native/src/features/auth/saved-place-images-query.tsx').statements.find(node=>ts.isFunctionDeclaration(node) && node.name?.text==='NativeMapSourcePreviews')!;
  const compiled=ts.transpile(declaration.getText(),{target:ts.ScriptTarget.ES2022});
  const listeners=new Set<(state:string)=>void>();
  const appState={currentState:'active',addEventListener:(_name:string,listener:(state:string)=>void)=>{
    listeners.add(listener);return {remove:()=>listeners.delete(listener)};
  }};
  const Query=new Function('useState','useRef','useLayoutEffect','useEffect','AppState','naverPublicationCurrent',
    compiled+'; return NativeMapSourcePreviews;')(hooks.useState.bind(hooks),hooks.useRef.bind(hooks),hooks.useEffect.bind(hooks),hooks.useEffect.bind(hooks),appState,()=>true);
  let epoch=7, ids=['new-card'], generation=0;
  const list=vi.fn(async (query:any)=>({kind:'success',value:{
    items:query.cursor ? [{cardId:'older-card',thumbnail:{url:'https://post.test/older'}}]
      : [{cardId:'new-card',thumbnail:{url:'https://post.test/new'}}],
    page:{nextCursor:query.cursor ? null : 'next'}}}));
  const auth={savedPlacePrincipalEpoch:7,savedPlaceRuntimeActive:true,currentSavedPlacePrincipalEpoch:()=>epoch,
    placeProjectionContext:'owner-7',currentPlaceProjectionContext:()=> 'owner-7',
    requestSavedPlaceLibrary:list,currentNaverVisibility:()=>undefined};
  const render=()=>hooks.render(()=>Query({auth,cardIds:ids,generation,children:(urls:any)=>urls}));
  const settle=async()=>{for(let i=0;i<6;i++)await Promise.resolve();return render();};
  expect(render()).toEqual({});expect(await settle()).toEqual({'new-card':'https://post.test/new'});
  expect(list).toHaveBeenCalledTimes(1);expect(list.mock.calls[0]![0]).toMatchObject({sort:'RECENT',category:'ALL',favoriteOnly:false});
  ids=['older-card'];expect(render()).toEqual({});expect(await settle()).toEqual({'older-card':'https://post.test/older'});
  let resolve!:(value:any)=>void;
  list.mockImplementationOnce(()=>new Promise(r=>{resolve=r;}));
  ids=['new-card'];generation++;expect(render()).toEqual({});epoch=8;
  resolve({kind:'success',value:{items:[{cardId:'new-card',thumbnail:{url:'https://post.test/stale'}}],page:{nextCursor:null}}});
  expect(await settle()).toEqual({});
  epoch=7;generation++;render();expect(await settle()).toEqual({'new-card':'https://post.test/new'});
  appState.currentState='background';listeners.forEach(listener=>listener('background'));
  expect(render()).toEqual({});
  expect(expression(productHome[0]!, 'renderPlaceImages').getText()).toContain('includeSourcePreviews');
  expect(expression(productHome[0]!, 'renderSummary').getText()).toContain('includeSourcePreviews');
  expect(expression(nodes(app,'SavedPlacePinSummary')[0]!, 'sourcePreviewUri').getText()).toBe('context?.sourcePreviewByCardId?.[cardId]');
});

it('keeps summary photo requests behind the expanded and uncovered gallery gate', () => {
  const summary=nodes(app,'SavedPlacePinSummary')[0]!;
  const query=nodes(expression(summary,'renderImages'),'SavedPlaceImagesQuery');
  expect(query).toHaveLength(1);
  expect(expression(query[0]!,'active').getText()).toBe('imageActive');
  expect(expression(productHome[0]!, 'renderSummary').getText()).toContain('sourcePreviewsOnly');
  const feature=source('frontend/apps/native/src/features/auth/saved-place-images-query.tsx');
  const declaration=feature.statements.find(node=>ts.isFunctionDeclaration(node) && node.name?.text==='SavedPlaceImagesQuery')!;
  const compiled=ts.transpile(declaration.getText().replace(/^export /,''),{target:ts.ScriptTarget.ES2022,jsx:ts.JsxEmit.React});
  const render=vi.fn();
  const Query=new Function('useOptionalNativeAuthForPlaceImages','EMPTY','React','NativeMapSourcePreviews',
    compiled+'; return SavedPlaceImagesQuery;')(()=>null,{}, {Fragment:'fragment',createElement:(type:any)=>{expect(type).toBe('fragment');return null;}},null);
  Query({sourcePreviewsOnly:true,cardIds:['card'],generation:1,children:render});
  expect(render).toHaveBeenCalledWith({},undefined,{revisionByCardId:{},sourcePreviewByCardId:{}});
});
