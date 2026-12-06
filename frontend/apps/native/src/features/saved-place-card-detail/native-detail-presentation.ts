import {isSavedPlaceCardDetailCellVisible, projectSavedPlaceCardDetailPresentation, type SocialSavedPlaceDetail, type TikTokSavedPlaceDetail} from '@pinpop/shared/saved-place-card-detail-client';
import type {NaverDirectInformationView} from './naver-direct-presentation';
import type {ClientSavedPlaceDetailResponse} from '@pinpop/shared/saved-place-card-detail-client';
import type { AnySavedPlaceCardDetailResponse } from '@pinpop/shared/saved-place-card-query';
import type {
  SavedPlaceCardDetailBodyPresentation,
  SavedPlaceCardDetailExternalAction,
  SavedPlaceCardDetailDisclosureTarget,
  SavedPlaceCardDetailGridCell,
  SavedPlaceCardDetailWebInformationPresentation,
} from '@pinpop/shared/saved-place-card-detail-client';

export interface NativeDetailPresentation {
  readonly contractKey?: string;
  readonly naverDirect?: NaverDirectInformationView | null;
  readonly addressCopyValue: string | null;
  readonly categoryLabel: string | null;
  readonly citations: readonly { readonly url: string; readonly label: string }[];
  readonly summaryTopics: readonly ('SIGNATURE' | 'MENU' | 'PARKING' | 'PRICE')[];
  readonly atomicFallbackIsSignature: boolean;
  /**
   * Grid cells whose value is a sentence the server sent (map-first facts, menu names) rather than a
   * value Shared formats from numbers or states. Display keeps these as written in every language.
   */
  readonly serverTextCells?: readonly SavedPlaceCardDetailGridCell['id'][];
  /** Citations of the facts actually selected for the visible grid, including map-first overrides. */
  readonly gridCitations?: readonly {
    readonly cellId: SavedPlaceCardDetailGridCell['id'];
    readonly citations: readonly { readonly url: string; readonly label: string }[];
  }[];
  readonly contextCitations?: {
    readonly keywords: readonly {readonly text: string; readonly citations: readonly {readonly url: string; readonly label: string}[]}[];
    readonly description: {readonly text: string; readonly citations: readonly {readonly url: string; readonly label: string}[]} | null;
  };
}

/** Pure owner-local display only; nothing here is sent to a model or persisted. */
export function excludeSelectedPostDuplicates(
  description: string,
  selectedPost: SavedPlaceCardDetailBodyPresentation['sourceInformation'],
): string | null {
  if (selectedPost.length === 0) return description;
  const key = (value: string) => value.normalize('NFKC').replace(/[\p{White_Space}\uFEFF]+/gu, ' ').trim()
    .toLowerCase().replace(/[.!?。！？]+$/gu, '').trim();
  const sentences = (value: string): string[] => {
    const result: string[] = [];let from = 0;
    for (const match of value.matchAll(/[.!?。！？]+(?=[\p{White_Space}\uFEFF]|$)/gu)) {
      result.push(value.slice(from, match.index + match[0].length).trim());from = match.index + match[0].length;
    }
    if (value.slice(from).trim()) result.push(value.slice(from).trim());
    return result;
  };
  const known = new Set<string>();
  for (const block of selectedPost) {
    if (block.summary !== null) for (const item of [block.summary, ...sentences(block.summary)]) if (key(item)) known.add(key(item));
    if (block.keywordLine !== null) for (const item of block.keywordLine.split('·')) if (key(item)) known.add(key(item));
  }
  const input = sentences(description), kept = input.filter(item => !known.has(key(item)));
  if (kept.length === input.length) return description;
  return kept.length === 0 ? null : kept.join(' ');
}

export interface NativeInformationSource {
  readonly id: string;
  readonly label: string;
  readonly domain: string;
  readonly items: readonly string[];
  readonly checkedOn: string | null;
}

/** Only references already projected from validated, currently displayed information. No new link action. */
export function collectNativeInformationSources(
  body: SavedPlaceCardDetailBodyPresentation,
  details?: NativeDetailPresentation | null,
): readonly NativeInformationSource[] {
  if (details?.naverDirect !== undefined) return details.naverDirect?.informationSources ?? [];
  const displayed = {...body, webInformation: projectNativeSignatureWebInformation(body, details)};
  const references = new Map(collectNativeDetailCitations(displayed, details).map(c => [c.url, c.label]));
  const add = (citations: readonly {readonly url: string; readonly label: string}[]) => {
    for (const c of citations) if (!references.has(c.url)) references.set(c.url, c.label);
  };
  const visibleCells = body.infoGrid.filter(cell => isSavedPlaceCardDetailCellVisible(body, cell.id));
  for (const {cellId, citations} of details?.gridCitations ?? []) {
    if (isSavedPlaceCardDetailCellVisible(body, cellId)) add(citations);
  }
  for (const keyword of body.hero.keywords) add(details?.contextCitations?.keywords.find(k => k.text === keyword)?.citations ?? []);
  const description = details?.contextCitations?.description;
  if (description != null && body.naturalDescription === description.text) add(description.citations);
  for (const cell of visibleCells) for (const c of cell.disclosure?.citations ?? [])
    if (!references.has(c.url)) references.set(c.url, details?.citations.find(entry => entry.url === c.url)?.label ?? c.label);
  return [...references].map(([url, label]) => ({id: url, label, domain: new URL(url).hostname, items: [], checkedOn: null}));
}

export interface NativeDetailCitation {
  readonly url: string;
  readonly label: string;
  readonly action: SavedPlaceCardDetailExternalAction | null;
}

/** Preserves the pre-filter source order without creating any new external action. */
export function collectNativeDetailCitations(
  body: SavedPlaceCardDetailBodyPresentation,
  details?: NativeDetailPresentation | null,
): readonly NativeDetailCitation[] {
  const citations = new Map<string, NativeDetailCitation>();
  for (const unit of body.webInformation.units) {
    for (const action of unit.citations) {
      if (!citations.has(action.url)) {
        citations.set(action.url, {
          url: action.url,
          label:
            details?.citations.find((entry) => entry.url === action.url)?.label ?? action.label,
          action,
        });
      }
    }
  }
  return [...citations.values()];
}

/**
 * Selects the summary actually rendered by Native. Shared still owns disclosures, focus targets,
 * and verified external actions; source collection uses this same visible summary selection.
 */
export function projectNativeSignatureWebInformation(
  body: SavedPlaceCardDetailBodyPresentation,
  details: NativeDetailPresentation | null | undefined,
): SavedPlaceCardDetailWebInformationPresentation {
  const web = body.webInformation;
  if (details == null) return web;
  if (web.kind === 'SUMMARY_ITEMS') {
    const units = web.units.filter((_, index) => details.summaryTopics[index] === 'SIGNATURE');
    if (units.length > 0) return Object.freeze({ ...web, units: Object.freeze(units) });
    return Object.freeze({
      ...web,
      kind: 'EMPTY',
      units: Object.freeze([]),
      title: null,
      body: null,
      activity: null,
    });
  }
  if (web.kind === 'ATOMIC_FALLBACK' && !details.atomicFallbackIsSignature) {
    return Object.freeze({
      ...web,
      kind: 'EMPTY',
      units: Object.freeze([]),
      title: null,
      body: null,
      activity: null,
    });
  }
  return web;
}

export function projectNativeDetailPresentation(
  detail: ClientSavedPlaceDetailResponse,
): NativeDetailPresentation {
  if (detail.schemaVersion === 'saved-place-detail.neutral.v2') return {contractKey: detail.schemaVersion, addressCopyValue: detail.detail.place.roadAddress ?? detail.detail.place.lotAddress, categoryLabel: detail.detail.place.displayCategoryLabel, citations: [], summaryTopics: [], atomicFallbackIsSignature: false};
  if (detail.schemaVersion === 'pinpop-saved-place-card-detail.v3' && detail.origin === 'USER_CONFIRMED') {
    return Object.freeze({
      contractKey: detail.schemaVersion,
      addressCopyValue: detail.detail.place.address,
      categoryLabel: null,
      citations: Object.freeze([]),
      summaryTopics: Object.freeze([]),
      atomicFallbackIsSignature: false,
    });
  }
  const response = detail.schemaVersion === 'pinpop-saved-place-card-detail.v3' ? detail.detail : detail;
  const enrichment = response.placeEnrichment;
  const facts = enrichment?.facts ?? [];
  const legacySources = new Map((enrichment?.citations ?? []).map(c => [c.id, c]));
  const selected = new Map<SavedPlaceCardDetailGridCell['id'], readonly {readonly url: string; readonly label: string}[]>();
  const retain = (ids: readonly string[], sources: typeof legacySources) => ids.flatMap(id => {
    const c = sources.get(id);
    return c ? [{url: c.sourceUrl, label: c.sourceTitle ?? new URL(c.sourceUrl).hostname}] : [];
  });
  // Match Shared's first PRICE_RANGE/PARKING, all disclosed menu entries, and available hours.
  for (const type of ['PRICE_RANGE', 'PARKING'] as const) {
    const fact = facts.find(f => f.type === type);
    selected.set(type, retain(fact?.citationIds ?? [], legacySources));
  }
  selected.set('REPRESENTATIVE_MENU', retain(facts.filter(f => f.type === 'REPRESENTATIVE_MENU').flatMap(f => f.citationIds), legacySources));
  selected.set('BUSINESS_HOURS', retain(enrichment?.businessHours.status === 'AVAILABLE' ? enrichment.businessHours.citationIds : [], legacySources));
  // Shared shows the first legacy menu name as written; price and parking are formatted by Shared.
  const serverTextCells = new Set<SavedPlaceCardDetailGridCell['id']>(
    facts.some(f => f.type === 'REPRESENTATIVE_MENU') ? ['REPRESENTATIVE_MENU'] : []);
  const mapFirst = detail.mapFirstEnrichment !== undefined ? detail.mapFirstEnrichment : response.mapFirstEnrichment;
  if (mapFirst != null) {
    const sources = new Map(mapFirst.citations.map(c => [c.id, c]));
    for (const [field, cell] of [['PRICE', 'PRICE_RANGE'], ['PARKING', 'PARKING'], ['MENU', 'REPRESENTATIVE_MENU'], ['BUSINESS_HOURS', 'BUSINESS_HOURS']] as const) {
      const visible = mapFirst.facts.filter(f => f.field === field);
      // Shared replaces the cell value with these fact sentences.
      if (visible.length > 0) serverTextCells.add(cell);
      const alternatives = mapFirst.conflicts.filter(c => c.field === field && c.selectionReason === 'UNRESOLVED').flatMap(c => c.alternatives);
      // Shared removes the legacy menu disclosure when this graph has no MENU facts.
      const fallback = field === 'MENU' ? retain(facts.find(f => f.type === 'REPRESENTATIVE_MENU')?.citationIds ?? [], legacySources)
        : selected.get(cell) ?? [];
      selected.set(cell, [...(visible.length > 0 ? retain(visible.flatMap(f => f.citationIds), sources) : fallback),
        ...retain(alternatives.flatMap(a => a.citationIds), sources)]);
    }
  }
  const labels = [response.presentation.categoryLabel, response.presentation.region.label].filter(
    Boolean,
  );
  return Object.freeze({
    contractKey: detail.schemaVersion,
    addressCopyValue: response.place.address.road ?? response.place.address.lot,
    categoryLabel: labels.length > 0 ? labels.join(' · ') : null,
    citations: Object.freeze(
      (response.placeEnrichment?.citations ?? []).map((citation) =>
        Object.freeze({
          url: citation.sourceUrl,
          label: citation.sourceTitle ?? new URL(citation.sourceUrl).hostname,
        }),
      ),
    ),
    summaryTopics: Object.freeze(
      response.placeEnrichment?.summaryItems.map((item) => item.topic) ?? [],
    ),
    serverTextCells: Object.freeze([...serverTextCells]),
    gridCitations: Object.freeze([...selected].map(([cellId, citations]) => ({cellId, citations}))),
    contextCitations: mapFirst == null ? undefined : {
      keywords: mapFirst.keywords.map(k => ({text: k.text, citations: retain(k.citationIds, new Map(mapFirst.citations.map(c => [c.id, c])))})),
      description: mapFirst.description == null ? null : {text: mapFirst.description.text,
        citations: retain(mapFirst.description.citationIds, new Map(mapFirst.citations.map(c => [c.id, c])))},
    },
    atomicFallbackIsSignature:
      response.placeEnrichment?.summaryItems.length === 0 &&
      response.placeEnrichment.facts.some((fact) => fact.type === 'SIGNATURE_FEATURE'),
  });
}

const NAVER_DIRECT_CELL_LABELS: Partial<Record<SavedPlaceCardDetailGridCell['id'], string>> = {
  BUSINESS_HOURS: '운영시간', REPRESENTATIVE_MENU: '메뉴', PRICE_RANGE: '가격', PARKING: '주차',
};

/**
 * Cells of the displayed body whose value is a sentence the server sent. The rest hold a value Shared
 * or this feature made (a formatted price, a parking state, weekday hours, a no-information notice).
 * Pass the same `information` that `projectNativeV22Information` received, or none for a body it did
 * not project. Without `details` the origin is unknown, so every value counts as server text.
 */
export function collectNativeServerTextCells(
  body: SavedPlaceCardDetailBodyPresentation,
  details: NativeDetailPresentation | null | undefined,
  information?: NaverDirectInformationView | null,
): ReadonlySet<SavedPlaceCardDetailGridCell['id']> {
  const cells = new Set<SavedPlaceCardDetailGridCell['id']>();
  if (information != null && ['READY', 'PARTIAL'].includes(information.status)) {
    for (const cell of body.infoGrid) {
      const field = information.fields.find(entry => entry.label === NAVER_DIRECT_CELL_LABELS[cell.id]);
      if (field?.summary?.text || field?.values.some(value => value.text)) cells.add(cell.id);
    }
    return cells;
  }
  if (details == null) return new Set(body.infoGrid.map(cell => cell.id));
  for (const id of details.serverTextCells ?? []) cells.add(id);
  // Caption hours are post text and map-first hours are fact sentences; Shared formats the rest.
  if (body.businessHours.kind === 'CAPTION' || body.businessHours.kind === 'MAP_FIRST') cells.add('BUSINESS_HOURS');
  else cells.delete('BUSINESS_HOURS');
  return cells;
}

/** V22's existing information rows/sheets, projected only for Native display. Wire data stays intact. */
export function projectNativeV22Information(
  body: SavedPlaceCardDetailBodyPresentation,
  information: NaverDirectInformationView | null | undefined,
  expanded: SavedPlaceCardDetailDisclosureTarget | null,
): SavedPlaceCardDetailBodyPresentation {
  if (information == null) return body;
  if (!['READY', 'PARTIAL'].includes(information.status)) return {...body, expandedDetail: null};
  const labels = NAVER_DIRECT_CELL_LABELS;
  const project = (cell: SavedPlaceCardDetailGridCell): SavedPlaceCardDetailGridCell => {
    const label = labels[cell.id];
    if (label === undefined) return cell;
    const field = information.fields.find(entry => entry.label === label);
    const values = field?.values ?? [];
    const alternatives = field?.alternatives ?? [];
    const notice = [field?.partial ? '일부만 확인됐어요' : null,
      alternatives.length ? '출처마다 정보가 달라요' : null,
      [...values, ...alternatives].some(value => value.stale) ? '오래된 정보일 수 있어요' : null].filter(Boolean).join(' · ');
    const target = ['BUSINESS_HOURS', 'REPRESENTATIVE_MENU', 'PRICE_RANGE', 'PARKING'].includes(cell.id) ? cell.id as SavedPlaceCardDetailDisclosureTarget : null;
    const disclosure = target === null || values.length === 0 ? null : {
      target,
      panelId: target === 'BUSINESS_HOURS' ? 'saved-place-detail-business-hours-panel' as const : target === 'REPRESENTATIVE_MENU' ? 'saved-place-detail-representative-menu-panel' as const : target === 'PRICE_RANGE' ? 'saved-place-detail-price-panel' as const : 'saved-place-detail-parking-panel' as const,
      accessibilityLabel: target === 'BUSINESS_HOURS'
        ? expanded === target ? '영업시간 접기' as const : '영업시간 전체 보기' as const
        : target === 'REPRESENTATIVE_MENU' ? expanded === target ? '메뉴 정보 접기' as const : '메뉴 정보 펼치기' as const
          : target === 'PRICE_RANGE' ? expanded === target ? '가격 정보 접기' as const : '가격 정보 펼치기' as const
            : expanded === target ? '주차 정보 접기' as const : '주차 정보 펼치기' as const,
      expanded: expanded === target,
      overlayLines: [...values.map(value => value.text), ...(notice ? [notice] : []), ...alternatives.map(value => `미해결 후보: ${value.text}`)],
      citations: [], fieldLocalOverlay: true as const, affectsGridLayout: false as const,
    };
    return {...cell, value: field?.summary?.text || values.map(value => value.text).join(' · ') || field?.empty || '확인된 정보 없음',
      confirmationProgress: null, activity: null, disclosure, notice: notice || undefined,
      unresolvedAlternatives: alternatives.map(value => value.text)};
  };
  // Mapping the six existing cells retains their fixed order and cardinality.
  const infoGrid = body.infoGrid.map(project) as unknown as SavedPlaceCardDetailBodyPresentation['infoGrid'];
  const hoursField = information.fields.find(field => field.label === labels.BUSINESS_HOURS);
  const hours = hoursField?.values ?? [];
  return {...body, infoGrid, captionProvenance: null,
    expandedDetail: infoGrid.find(cell => cell.disclosure?.expanded)?.disclosure?.target ?? null,
    businessHours: {kind: 'MAP_FIRST', compactValue: hoursField?.summary?.text ?? hours.map(value => value.text).join(' · '), fullLines: hours.map(value => value.text),
      exceptionNotice: null, disclosable: hours.length > 0, nextSeoulMidnightEpochMs: null}};
}


// The negotiated reader has validated the whole detail. Reuse the provider-only layout,
// then add the original and personal description using their separately validated provenance.
export function projectNativeSocialDetail(response: TikTokSavedPlaceDetail | SocialSavedPlaceDetail, reduceMotion: boolean): SavedPlaceCardDetailBodyPresentation {
  const {detail, sourceInformation: selected} = response;
  const source = detail.sources.items.find(item => item.url !== null);
  const original = detail.sources.items.find(item => item.platform === 'YOUTUBE' && item.url !== null) ?? source;
  const neutral = {
    ...response, schemaVersion: 'saved-place-detail.neutral.v2' as const,
    detail: {...detail, sources: {...detail.sources, items: detail.sources.items.filter(item => item.platform !== 'TIKTOK' && item.platform !== 'YOUTUBE')}},
    sourceInformation: null,
  };
  const body = projectSavedPlaceCardDetailPresentation(neutral, {reduceMotion});
  const representativeSourceAction = original?.url ? {
    id: 'OPEN_REPRESENTATIVE_SOURCE' as const, target: 'REPRESENTATIVE_SOURCE' as const, url: original.url,
    label: original.platform === 'YOUTUBE' ? 'YouTube 원본 영상 열기' : original.platform === 'TIKTOK' ? 'TikTok 원본 게시물 열기' : '게시글 보기',
  } : body.representativeSourceAction;
  const preview = source && (source.platform === 'TIKTOK' || source.platform === 'YOUTUBE') && 'previewUrl' in source && typeof source.previewUrl === 'string' ? source.previewUrl : null;
  return {...body, representativeSourceAction,
    sourceInformation: selected ? [{summary: selected.summary, keywordLine: selected.displayTexts.join(' · ') || null}] : [],
    hero: {...body.hero, keywords: selected?.displayTexts.slice(0, 3) ?? [],
      media: preview === null ? body.hero.media : {kind: 'REMOTE', url: preview,
        accessibilityLabel: source?.platform === 'YOUTUBE' ? 'YouTube 영상 썸네일' : 'TikTok 게시글 썸네일', fallbackAccessibilityLabel: '대표 이미지 없음'}},
  };
}
