import {describe, expect, it} from 'vitest';
import {parseSavedPlaceCardDetailV2Response, parseSavedPlaceCardDetailProjection, parseSavedPlaceCardDetailDescriptionProjection, type SavedPlaceCardDetailV2Response} from '@pinpop/shared/saved-place-card-query';
import {completeSavedPlaceCardDetail, createSavedPlaceCardDetailClientState,
  createSavedPlaceCardDetailR26Fixtures, startSavedPlaceCardDetail} from '@pinpop/shared/saved-place-card-detail-client';
import {collectNativeDetailCitations, collectNativeInformationSources, collectNativeServerTextCells, projectNativeDetailPresentation, projectNativeV22Information, excludeSelectedPostDuplicates} from './native-detail-presentation';
import type {NaverDirectInformationView} from './naver-direct-presentation';
import {mapFirstDetailTestFixture} from './map-first-detail-test-fixture';

function fixture(input = createSavedPlaceCardDetailR26Fixtures().maximumKakao.response) {
  const {mapFirstEnrichment, ...legacy} = input;
  const response = mapFirstEnrichment == null ? parseSavedPlaceCardDetailV2Response(legacy)
    : parseSavedPlaceCardDetailProjection({schemaVersion: 'pinpop-saved-place-card-detail.v4', detail: legacy, mapFirstEnrichment}, 2);
  if (response.schemaVersion !== 'pinpop-saved-place-card-detail.v2') throw new Error('expected legacy fixture');
  const started = startSavedPlaceCardDetail(createSavedPlaceCardDetailClientState(7), {cardId: response.card.id, principalEpoch: 7});
  const state = completeSavedPlaceCardDetail(started.state, {fence: started.state.activeRequest!.fence,
    result: {kind: 'DETAIL_RESPONSE', response}, completedAtEpochMs: Date.parse('2026-09-08T03:00:00Z')}).state;
  return {body: state.presentation!, details: projectNativeDetailPresentation(response)};
}
describe('legacy information sources use only current validated projections', () => {
  it('retains the visible signature, selected grid facts and disclosures without inventing metadata', () => {
    const {body, details} = fixture();
    const sources = collectNativeInformationSources(body, details);
    expect(sources.length).toBeGreaterThan(0);
    expect(new Set(sources.map(c => c.id)).size).toBe(sources.length);
    for (const source of sources) {
      expect(source.domain).toBe(new URL(source.id).hostname); expect(source.items).toEqual([]); expect(source.checkedOn).toBeNull();
      expect(Object.keys(source).sort()).toEqual(['checkedOn', 'domain', 'id', 'items', 'label']);
    }
  });
  it('retains displayed grid facts when there is no inline signature', () => {
    const response = isolatedPrices();
    const {body, details} = fixture(acceptedVariant({...response, placeEnrichment: {...response.placeEnrichment!, summaryItems: [], facts: response.placeEnrichment!.facts.filter(f => f.type !== 'SIGNATURE_FEATURE')}}));
    expect(collectNativeInformationSources(body, details).map(c => c.id).sort()).toEqual([response.placeEnrichment!.citations[0]!.sourceUrl, response.placeEnrichment!.citations[1]!.sourceUrl, response.placeEnrichment!.citations.at(-1)!.sourceUrl].sort());
  });
  it('keeps only the first displayed price among three prices with distinct citations', () => {
    const response = isolatedPrices();const {body, details} = fixture(response);
    const ids = collectNativeInformationSources(body, details).map(c => c.id);
    expect(ids).toContain(response.placeEnrichment!.citations[1]!.sourceUrl);
    expect(ids).not.toContain(response.placeEnrichment!.citations[2]!.sourceUrl);
    expect(ids).not.toContain(response.placeEnrichment!.citations[3]!.sourceUrl);
    // The existing citation collector still describes the original pre-filter summary.
    expect(collectNativeDetailCitations(body, details).some(c => c.url === response.placeEnrichment!.citations[2]!.sourceUrl)).toBe(true);
  });
  it('follows the actually selected first price after fact reordering', () => {
    const response = isolatedPrices();const enrichment = response.placeEnrichment!;
    const reordered = {...response, placeEnrichment: {...enrichment, facts: [...enrichment.facts.filter(f => f.type === 'PRICE_RANGE').reverse(), ...enrichment.facts.filter(f => f.type !== 'PRICE_RANGE')]}};
    const {body, details} = fixture(acceptedVariant(reordered));const ids = collectNativeInformationSources(body, details).map(c => c.id);
    expect(ids).toContain(enrichment.citations[3]!.sourceUrl);expect(ids).not.toContain(enrichment.citations[1]!.sourceUrl);
    expect(ids).not.toContain(enrichment.citations[2]!.sourceUrl);
  });
  it('keeps a hidden price citation when a displayed menu independently uses that source', () => {
    const response = isolatedPrices();const enrichment = response.placeEnrichment!;
    const shared = {...response, placeEnrichment: {...enrichment, facts: enrichment.facts.map(f => f.type === 'REPRESENTATIVE_MENU' ? {...f, citationIds: [enrichment.citations[2]!.id]} : f)}};
    const {body, details} = fixture(acceptedVariant(shared));
    expect(collectNativeInformationSources(body, details).map(c => c.id)).toContain(enrichment.citations[2]!.sourceUrl);
  });
  it('collects only the first signature selected by atomic fallback', () => {
    const response = isolatedPrices();const enrichment = response.placeEnrichment!;let signatures = 0;
    const atomic = {...response, placeEnrichment: {...enrichment, summaryItems: [], facts: enrichment.facts.map(f => f.type === 'SIGNATURE_FEATURE' ? {...f, citationIds: [enrichment.citations[signatures++ === 0 ? 0 : 4]!.id]} : f)}};
    const {body, details} = fixture(acceptedVariant(atomic));const ids = collectNativeInformationSources(body, details).map(c => c.id);
    expect(body.webInformation.kind).toBe('ATOMIC_FALLBACK');expect(ids).toContain(enrichment.citations[0]!.sourceUrl);
    expect(ids).not.toContain(enrichment.citations[4]!.sourceUrl);
  });
  it('uses all displayed map-first prices instead of the overridden legacy price', () => {
    const response = isolatedPrices();const enrichment = response.placeEnrichment!;
    const citations = enrichment.citations.slice(2, 4).map(c => ({...c, retrievalMethod: 'TAVILY_EXTRACT' as const}));
    const mapFirstEnrichment = {status: 'PARTIAL' as const, researchedAt: enrichment.researchedAt!,
      facts: citations.map((c, index) => ({id: enrichment.facts.filter(f => f.type === 'PRICE_RANGE')[index]!.id, field: 'PRICE' as const, value: `${index + 1}만원`, citationIds: [c.id]})),
      citations, keywords: [], conflicts: [], warnings: []};
    const {body, details} = fixture({...response, placeEnrichment: {...enrichment, status: 'PARTIAL'}, mapFirstEnrichment});const ids = collectNativeInformationSources(body, details).map(c => c.id);
    expect(body.infoGrid.find(c => c.id === 'PRICE_RANGE')?.value).toBe('1만원 · 2만원');
    expect(ids).toContain(citations[0]!.sourceUrl);expect(ids).toContain(citations[1]!.sourceUrl);
    expect(ids).not.toContain(enrichment.citations[1]!.sourceUrl);expect(ids).toContain(enrichment.citations[0]!.sourceUrl);
  });
  it('keeps all first-menu citations but excludes hidden legacy menus when map-first has no menu', () => {
    const base = isolatedPrices();const retained = base.placeEnrichment!;let menu = 0;
    const response = acceptedVariant({...base, placeEnrichment: {...retained, facts: retained.facts.map(f => f.type === 'REPRESENTATIVE_MENU'
      ? {...f, citationIds: menu++ === 0 ? [retained.citations[0]!.id, retained.citations[1]!.id] : [retained.citations[menu % 2 === 0 ? 2 : 3]!.id]} : f)}});
    const enrichment = response.placeEnrichment!;const source = enrichment.citations[0]!;
    const mapFirstEnrichment = {status: 'PARTIAL' as const, researchedAt: enrichment.researchedAt!,
      facts: [{id: enrichment.facts[0]!.id, field: 'PRICE' as const, value: '새 가격', citationIds: [source.id]}],
      citations: [{...source, retrievalMethod: 'TAVILY_EXTRACT' as const}], keywords: [], conflicts: [], warnings: []};
    const {body, details} = fixture({...response, placeEnrichment: {...enrichment, status: 'PARTIAL'}, mapFirstEnrichment});
    expect(body.menuItems).toEqual([]);expect(body.infoGrid.find(c => c.id === 'REPRESENTATIVE_MENU')?.disclosure).toBeNull();
    const ids = collectNativeInformationSources(body, details).map(c => c.id);
    expect(ids).toContain(enrichment.citations[0]!.sourceUrl);expect(ids).toContain(enrichment.citations[1]!.sourceUrl);
    expect(ids).not.toContain(enrichment.citations[2]!.sourceUrl);expect(ids).not.toContain(enrichment.citations[3]!.sourceUrl);
    // Without the map-first override, the real legacy disclosure still exposes every menu.
    const legacy = fixture(response);const legacyIds = collectNativeInformationSources(legacy.body, legacy.details).map(c => c.id);
    expect(legacyIds).toContain(enrichment.citations[2]!.sourceUrl);expect(legacyIds).toContain(enrichment.citations[3]!.sourceUrl);
  });
  it('retains citations used only by displayed unresolved map-first alternatives', () => {
    const response = isolatedPrices();const enrichment = response.placeEnrichment!;
    const citations = enrichment.citations.slice(2, 4).map(c => ({...c, retrievalMethod: 'TAVILY_EXTRACT' as const}));
    const mapFirstEnrichment = {status: 'PARTIAL' as const, researchedAt: enrichment.researchedAt!, facts: [], citations, keywords: [], warnings: [],
      conflicts: [{field: 'PRICE' as const, selectedValue: null, selectionReason: 'UNRESOLVED' as const,
        alternatives: citations.map((c, index) => ({value: `${index + 1}만원`, citationIds: [c.id]}))}]};
    const {body, details} = fixture({...response, placeEnrichment: {...enrichment, status: 'PARTIAL'}, mapFirstEnrichment});
    expect(body.infoGrid.find(c => c.id === 'PRICE_RANGE')?.unresolvedAlternatives).toEqual(['1만원', '2만원']);
    const ids = collectNativeInformationSources(body, details).map(c => c.id);
    expect(ids).toContain(citations[0]!.sourceUrl);expect(ids).toContain(citations[1]!.sourceUrl);
  });
  it('keeps visible v3/v6 description and three keywords while excluding a hidden fourth keyword source', () => {
    const {body, details, citations} = contextFixture(true);
    expect(body.naturalDescription).toBe('표시되는 장소 소개');expect(body.hero.keywords).toEqual(['혼밥', '데이트', '모임']);
    expect(body.infoGrid.find(c => c.id === 'PRICE_RANGE')?.value).toBe('새 가격');
    const ids = collectNativeInformationSources(body, details).map(c => c.id);
    expect(ids).toContain(citations[1]!.sourceUrl);expect(ids).toContain(citations[2]!.sourceUrl);
    expect(ids).not.toContain(citations[3]!.sourceUrl);expect(ids).toContain(citations[4]!.sourceUrl);
  });
  it('cannot collect hidden keyword-only sources when the v6 description is null', () => {
    const {body, details, citations} = contextFixture(false);expect(body.naturalDescription).toBeNull();
    const ids = collectNativeInformationSources(body, details).map(c => c.id);
    expect(ids).not.toContain(citations[3]!.sourceUrl);expect(ids).not.toContain(citations[4]!.sourceUrl);
    expect(ids).toContain(citations[1]!.sourceUrl);expect(ids).toContain(citations[2]!.sourceUrl);
  });
  it('does not display a retained but currently unused citation', () => {
    const {body, details} = fixture();
    const sources = collectNativeInformationSources(body, {...details,
      citations: [...details.citations, {url: 'https://unused.example.org/post', label: '미사용 출처'}]});
    expect(sources.some(source => source.domain === 'unused.example.org')).toBe(false);
  });
  it('uses existing retained titles or domains without creating a replacement original article link', () => {
    const {body, details} = fixture();
    const sources = collectNativeInformationSources(body, details);
    expect(sources.length).toBeGreaterThan(0);
    for (const source of sources) {
      const retained = details.citations.find(c => c.url === source.id);
      if (retained) expect(source.label).toBe(retained.label);
      expect(source).not.toHaveProperty('action'); expect(source).not.toHaveProperty('url');
    }
  });
  it('cannot restore legacy sources when the current Naver graph is empty or has its own projected list', () => {
    const {body, details} = fixture();
    expect(collectNativeInformationSources(body, {...details, naverDirect: null})).toEqual([]);
    const own = [{id: 'https://search.naver.com', label: '네이버 장소 정보', domain: 'search.naver.com', items: ['주차'], checkedOn: '2026-10-19'}];
    const naverDirect = {informationSources: own, status: 'READY' as const, fields: [], keywords: [], description: null, collectedAt: null, message: null};
    expect(collectNativeInformationSources(body, {...details, naverDirect})).toBe(own);
  });
});

// Keep the DTO valid after every mutation: exact summary groups, unions, no orphan citations.
function acceptedVariant(response: SavedPlaceCardDetailV2Response) {
  const enrichment = response.placeEnrichment!;const facts = enrichment.facts;
  const groups = [] as {topic: 'SIGNATURE' | 'MENU' | 'PARKING' | 'PRICE'; facts: typeof facts}[];
  const signatures = facts.filter(f => f.type === 'SIGNATURE_FEATURE');
  for(let start = 0; start < signatures.length; start += 3) groups.push({topic: 'SIGNATURE', facts: signatures.slice(start, start + 3)});
  for(const [type, topic] of [['REPRESENTATIVE_MENU', 'MENU'], ['PARKING', 'PARKING'], ['PRICE_RANGE', 'PRICE']] as const)
    for(const fact of facts.filter(f => f.type === type)) groups.push({topic, facts: [fact]});
  const summaryItems = enrichment.summaryItems.length === 0 ? [] : groups.map((group, index) => {
    const used = new Set(group.facts.flatMap(f => f.citationIds));
    return {topic: group.topic, text: `표시 정보 ${index + 1}`, factIds: group.facts.map(f => f.id), citationIds: enrichment.citations.filter(c => used.has(c.id)).map(c => c.id)};
  });
  const used = new Set([...facts.flatMap(f => f.citationIds), ...(enrichment.businessHours.status === 'AVAILABLE' ? enrichment.businessHours.citationIds : [])]);
  return parseSavedPlaceCardDetailV2Response({...response, placeEnrichment: {...enrichment,
    status: summaryItems.length === 0 ? 'PARTIAL' : 'READY', summaryItems, keywords: summaryItems.length === 0 ? [] : enrichment.keywords,
    citations: enrichment.citations.filter(c => used.has(c.id)),
  }});
}
function isolatedPrices() {
  const response = createSavedPlaceCardDetailR26Fixtures().maximumKakao.response;
  const enrichment = response.placeEnrichment!;const citations = enrichment.citations;
  let price = 0, signature = 0;
  return acceptedVariant({...response, placeEnrichment: {...enrichment,
    facts: enrichment.facts.map(f => ({...f, citationIds: [citations[f.type === 'PRICE_RANGE' ? ++price : f.type === 'SIGNATURE_FEATURE' && signature++ > 0 ? 4 : 0]!.id]})),
  }});
}

function contextFixture(description: boolean) {
  const response = isolatedPrices();const enrichment = response.placeEnrichment!;
  // Five valid sources remain used by base keywords; only the first three keywords render.
  const citations = enrichment.citations.slice(0, 5).map(c => ({...c, retrievalMethod: 'TAVILY_EXTRACT' as const}));
  const mapFirstEnrichment = {status: 'PARTIAL', researchedAt: enrichment.researchedAt,
    facts: [{id: enrichment.facts[0]!.id, field: 'PRICE', value: '새 가격', citationIds: [citations[0]!.id]}],
    citations, keywords: ['혼밥', '데이트', '모임', '단체', '여유'].map((text, index) => ({text, citationIds: [citations[index]!.id]})), conflicts: [], warnings: [],
    description: description ? {text: '표시되는 장소 소개', citationIds: [citations[4]!.id]} : null};
  const leaf = {...response, placeEnrichment: {...enrichment, status: 'PARTIAL'}};
  const wire = {schemaVersion: 'pinpop-saved-place-card-detail.v6',
    detail: {schemaVersion: 'pinpop-saved-place-card-detail.v3', origin: 'KAKAO_VERIFIED', detail: leaf, sourceInformation: null}, mapFirstEnrichment};
  const parsed = parseSavedPlaceCardDetailDescriptionProjection(wire, 3);
  const started = startSavedPlaceCardDetail(createSavedPlaceCardDetailClientState(7), {cardId: response.card.id, principalEpoch: 7});
  const state = completeSavedPlaceCardDetail(started.state, {fence: started.state.activeRequest!.fence,
    result: {kind: 'DETAIL_RESPONSE', response: parsed}, completedAtEpochMs: Date.parse('2026-09-08T03:00:00Z')}).state;
  return {body: state.presentation!, details: projectNativeDetailPresentation(parsed), citations};
}


describe('owner-local selected-post duplication',()=>{
  it('removes only a complete normalized sentence or displayed feature and preserves the stored input',()=>{
    const selected=[{summary:'야외 좌석이 있어요. 반려동물은 야외석에서만 동반 가능해요.',keywordLine:'ABC 좌석 · 포장 가능'}];
    const before=JSON.stringify(selected);
    expect(excludeSelectedPostDuplicates('야외 좌석이 있어요! 반려동물은 야외석에서만 동반 가능해요. 창가 자리가 있어요.',selected)).toBe('창가 자리가 있어요.');
    expect(excludeSelectedPostDuplicates('ＡＢＣ 좌석!',selected)).toBeNull();
    expect(JSON.stringify(selected)).toBe(before);
  });
  it('retains number, negation, condition, substring and paraphrase differences',()=>{
    const selected=[{summary:'10.5평의 좌석이 있어요. 반려동물은 야외석에서만 가능해요.',keywordLine:'주차 불가 · 야외석'}];
    for(const text of ['11.5평의 좌석이 있어요.','반려동물은 실내에서도 가능해요.','주차 가능','야외석이 있어요.','바깥 자리가 마련되어 있어요.'])
      expect(excludeSelectedPostDuplicates(text,selected)).toBe(text);
    expect(excludeSelectedPostDuplicates('10.5평의 좌석이 있어요. 새 특징이에요.',selected)).toBe('새 특징이에요.');
  });
  it('keeps the original string byte-for-byte when no full duplicate exists',()=>{
    const text='창가가 있어요.\n  야외석도 있어요.';
    expect(excludeSelectedPostDuplicates(text,[{summary:'다른 특징이에요.',keywordLine:null}])).toBe(text);
    expect(excludeSelectedPostDuplicates(text,[])).toBe(text);
  });
});

describe('cells whose value is a sentence the server sent', () => {
  const cells = (subject: ReturnType<typeof fixture>) => [...collectNativeServerTextCells(subject.body, subject.details)].sort();
  /** Shared 표시 모델과 Native 표시 정보를 같은 응답에서 만든다. */
  const mapFirst = (response: ReturnType<typeof mapFirstDetailTestFixture>) => {
    const started = startSavedPlaceCardDetail(createSavedPlaceCardDetailClientState(7), {cardId: response.card.id, principalEpoch: 7});
    const state = completeSavedPlaceCardDetail(started.state, {fence: started.state.activeRequest!.fence,
      result: {kind: 'DETAIL_RESPONSE', response: response as never}, completedAtEpochMs: Date.parse('2026-10-05T03:00:00Z')}).state;
    return {body: state.presentation!, details: projectNativeDetailPresentation(response as never)};
  };
  const text = (value: string) => ({text: value, stale: false, sources: ['example.org']});

  it('counts only the menu name when Shared formats the price, parking and weekday hours', () => {
    const subject = fixture();
    expect(subject.body.businessHours.kind).toBe('KAKAO');
    expect(subject.body.infoGrid.find(cell => cell.id === 'PARKING')?.value).toMatch(/^주차 (가능|불가)$/);
    expect(cells(subject)).toEqual(['REPRESENTATIVE_MENU']);
  });
  it('counts hours quoted from the post caption', () => {
    const subject = fixture(createSavedPlaceCardDetailR26Fixtures().maximumCaption.response);
    expect(subject.body.businessHours.kind).toBe('CAPTION');
    expect(cells(subject)).toContain('BUSINESS_HOURS');
  });
  it('counts every cell that map-first facts replaced, and no cell they left alone', () => {
    const response = mapFirstDetailTestFixture();
    const all = mapFirst(response);
    expect(cells(all)).toEqual(['BUSINESS_HOURS', 'PARKING', 'PRICE_RANGE', 'REPRESENTATIVE_MENU']);
    const priceOnly = mapFirst({...response, mapFirstEnrichment: {...response.mapFirstEnrichment,
      facts: response.mapFirstEnrichment.facts.filter(fact => fact.field === 'PRICE')}});
    expect(priceOnly.body.infoGrid.find(cell => cell.id === 'PARKING')?.value).toMatch(/^주차 (가능|불가)$/);
    expect(cells(priceOnly)).toEqual(['PRICE_RANGE', 'REPRESENTATIVE_MENU']);
  });
  it('follows the Naver direct fields once they are projected onto the cells', () => {
    const {body, details} = fixture();
    const information = {status: 'READY', message: null, collectedAt: null, informationSources: [], keywords: [], description: null,
      fields: [
        {label: '운영시간', values: [text('24시간')], empty: null, partial: false, alternatives: []},
        {label: '메뉴', values: [], empty: '확인된 정보 없음', partial: false, alternatives: []},
        {label: '가격', values: [], summary: text('5,000원'), empty: null, partial: false, alternatives: []},
        {label: '주차', values: [], empty: '해당 없음', partial: false, alternatives: [text('주차 불가')]},
      ]} as unknown as NaverDirectInformationView;
    const projected = projectNativeV22Information(body, information, null);
    expect(projected.infoGrid.find(cell => cell.id === 'PARKING')?.value).toBe('해당 없음');
    expect([...collectNativeServerTextCells(projected, details, information)].sort()).toEqual(['BUSINESS_HOURS', 'PRICE_RANGE']);
  });
  it('counts every cell when the origin is unknown', () => {
    const {body} = fixture();
    expect(collectNativeServerTextCells(body, null).size).toBe(body.infoGrid.length);
  });
});
