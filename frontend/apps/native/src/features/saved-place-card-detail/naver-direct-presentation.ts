import type {NaverFieldSummaries, NaverPracticalDetails} from '@pinpop/shared/saved-place-card-query';
import {excludeSelectedPostDuplicates} from './native-detail-presentation';
import type {SavedPlaceCardDetailBodyPresentation} from '@pinpop/shared/saved-place-card-detail-client';
import {SHARED_ENRICHMENT_FRESHNESS_SECONDS} from '@pinpop/shared';
import type {NativeDetailPresentation, NativeInformationSource} from './native-detail-presentation';
import type { AnyNaverDirectSavedPlaceDetail as NaverDirectSavedPlaceDetail, SavedPlaceCardDetailClientState, SavedPlaceCardDetailTransition } from '@pinpop/shared/saved-place-card-detail-client';
import { SAVED_PLACE_CARD_DETAIL_COPY as COPY, SAVED_PLACE_CARD_DETAIL_POLL_CEILING_MS, SAVED_PLACE_CARD_DETAIL_MAX_LOGICAL_DISPATCHES, savedPlaceCardDetailConfirmationSeconds } from '@pinpop/shared/saved-place-card-detail-client';
import { NAVER_DIRECT_FIELDS, NAVER_DIRECT_STALE_SECONDS } from '@pinpop/shared/saved-place-card-query';

export interface NaverDirectText {readonly text: string; readonly stale: boolean; readonly sources: readonly string[]}
export interface NaverDirectInformationView {
  readonly snapshotKey?: string;
  readonly informationSources: readonly NativeInformationSource[];
  readonly status: NonNullable<NaverDirectSavedPlaceDetail['enrichment']>['status'];
  readonly message: string | null;
  readonly collectedAt: string | null;
  /** Display-only contributions from the strict graph's at most five referenced citations. */
  readonly collectionContributions?: readonly {readonly sourceOrigin: string; readonly observedAt: string; readonly items: readonly string[]}[];
  readonly fields: readonly {readonly label: string; readonly values: readonly NaverDirectText[]; readonly empty: string | null; readonly partial: boolean; readonly summary?: NaverDirectText | null; readonly alternatives: readonly NaverDirectText[]}[];
  readonly keywords: readonly NaverDirectText[];
  readonly description: NaverDirectText | null;
}
const labels = {MENU: '메뉴', PRICE: '가격', PARKING: '주차', BUSINESS_HOURS: '운영시간'} as const;

/** Server time plus monotonic elapsed time; a phone clock change or late response cannot lower it. */
export class NaverFreshnessClock {
  private anchor = 0;
  private anchorMono = 0;
  private highWater = 0;
  accept(evaluatedAt: string | undefined, mono: number): void {
    const previous = this.now(mono);
    this.anchor = Math.max(previous, evaluatedAt === undefined ? 0 : Date.parse(evaluatedAt));
    this.anchorMono = mono;
    this.highWater = this.anchor;
  }
  now(mono: number): number {
    if (this.anchor > 0) this.highWater = Math.max(this.highWater, this.anchor + Math.max(0, mono - this.anchorMono));
    return this.highWater;
  }
}
export function projectNaverDirectInformation(value: {enrichment: (Omit<NonNullable<NaverDirectSavedPlaceDetail['enrichment']>, 'policyVersion'> & {policyVersion: string}) | null; freshness: NaverDirectSavedPlaceDetail['freshness']; fieldSummaries?: NaverFieldSummaries; practicalDetails?: NaverPracticalDetails}, evaluatedMs: number, delayed = false, sharedStale = false, selectedPost: SavedPlaceCardDetailBodyPresentation['sourceInformation'] = []): NaverDirectInformationView | null {
  const graph = value.enrichment;
  if (graph === null || graph.status === 'SKIPPED') return null;
  const referenced = new Set<string>();
  const contributions = new Map<string, Set<string>>();
  const stale = new Set(value.freshness?.staleCitationIds ?? []);
  for (const c of graph.citations) if (evaluatedMs - Date.parse(c.publishedAt ?? c.observedAt) >= (graph.policyVersion==='shared-place-enrichment.v1'?SHARED_ENRICHMENT_FRESHNESS_SECONDS:NAVER_DIRECT_STALE_SECONDS) * 1000) stale.add(c.id);
  const text = (value: string, ids: readonly string[], label: string): NaverDirectText => {
    ids.forEach(id => { referenced.add(id); const items = contributions.get(id) ?? new Set<string>(); items.add(label); contributions.set(id, items); });
    return {text: value, stale: sharedStale || ids.some(id => stale.has(id)), sources: [...new Set(ids.map(id => graph.citations.find(c => c.id === id)!.sourceOrigin.replace('https://', '')))]};
  };
  const fields = NAVER_DIRECT_FIELDS.map(field => {
    const state = graph.fields[field];
    const summary = value.fieldSummaries?.[field];
    const ids = [...new Set(state.factIds.flatMap(id => graph.facts.find(f => f.id === id)!.citationIds))];
    const structured = new Map((value.practicalDetails?.[field] ?? []).map(row => [row.factId, row]));
    const values = state.factIds.map(id => graph.facts.find(f => f.id === id)!).map(f => {
      const row = structured.get(f.id);
      const shown = row == null ? f.value : 'priceText' in row ? `${row.menuName} - ${row.priceText}`
        : 'menuName' in row ? row.menuName : `${row.label}: ${row.value}`;
      return text(shown, f.citationIds, labels[field]);
    });
    const preview = values.slice(0, 3);
    const fallback = (field === 'MENU' || field === 'PRICE') && preview.length ? {
      text: preview.map(row => row.text).join(' · '), stale: preview.some(row => row.stale), sources: [...new Set(preview.flatMap(row => row.sources))],
    } : null;
    return {label: labels[field], summary: summary == null ? fallback : text(summary.text, ids, labels[field]), values,
      empty: state.factIds.length ? null : state.status === 'NOT_APPLICABLE' ? '해당 없음' : '확인된 정보 없음',
      partial: state.status === 'PARTIAL',
      alternatives: graph.conflicts.filter(c => c.field === field && c.selectionReason === 'UNRESOLVED').flatMap(c => c.alternatives.map(a => text(a.value, a.citationIds, labels[field])))};
  });
  const keywords = graph.keywords.filter(k => !sharedStale && !k.citationIds.some(id => stale.has(id))).map(k => text(k.text, k.citationIds, '장소 키워드'));
  const visibleDescription = graph.description === null ? null : excludeSelectedPostDuplicates(graph.description.text, selectedPost);
  // The wire only has an aggregate citation union, so keep that union for any remaining prose.
  const description = visibleDescription === null || graph.description === null ? null : text(visibleDescription, graph.description.citationIds, '장소 소개');
  const collected = graph.citations.filter(c => referenced.has(c.id)).map(c => c.observedAt).sort();
  const sources = new Map<string, {label: string; domain: string; items: Set<string>; observedAt: string}>();
  if (graph.status === 'READY' || graph.status === 'PARTIAL') for (const citation of graph.citations) {
    if (!referenced.has(citation.id)) continue;
    const domain = new URL(citation.sourceOrigin).hostname;
    const label = citation.sourceKind === 'NAVER_PLACE_OBSERVATION' ? '네이버 장소 정보'
      : domain === 'blog.naver.com' || domain === 'm.blog.naver.com' ? '네이버 블로그'
        : domain.endsWith('.tistory.com') ? '티스토리' : '웹 자료';
    const source = sources.get(citation.sourceOrigin) ?? {label, domain, items: new Set<string>(), observedAt: citation.observedAt};
    for (const item of contributions.get(citation.id) ?? []) source.items.add(item);
    if (citation.observedAt > source.observedAt) source.observedAt = citation.observedAt;
    if (citation.sourceKind === 'NAVER_PLACE_OBSERVATION') source.label = label;
    sources.set(citation.sourceOrigin, source);
  }
  const informationSources = [...sources].map(([id, source]) => ({id, label: source.label, domain: source.domain, items: [...source.items],
    checkedOn: new Date(Date.parse(source.observedAt) + 9 * 60 * 60 * 1000).toISOString().slice(0, 10)}));
  const collectionContributions = graph.citations.filter(c => referenced.has(c.id)).map(c => ({
    sourceOrigin: c.sourceOrigin, observedAt: c.observedAt, items: [...(contributions.get(c.id) ?? [])],
  }));
  return {snapshotKey: JSON.stringify([graph.researchedAt, graph.facts.map(f => f.id)]), informationSources, collectionContributions, status: graph.status, fields, keywords, description, collectedAt: collected.at(-1) ?? null,
    message: graph.status === 'READY' ? null : graph.status === 'PARTIAL' ? '확인된 정보부터 보여드려요. 일부 정보는 아직 부족해요.'
      : graph.status === 'FAILED' ? '추가 정보를 가져오지 못했어요. 저장한 장소 정보는 그대로 볼 수 있어요.'
      : delayed ? COPY.preparingDelayed.body : '장소 정보를 확인하고 있어요.'};
}

/** The private controller and shared query converge at this owner-local display boundary. */
export function projectNaverDirectSelectedPost(
  information: NaverDirectInformationView,
  selectedPost: SavedPlaceCardDetailBodyPresentation['sourceInformation'],
): NaverDirectInformationView {
  if (information.description === null) return information;
  const visible = excludeSelectedPostDuplicates(information.description.text, selectedPost);
  if (visible === information.description.text) return information;
  // Remaining prose conservatively retains its aggregate contributor union and stale state.
  if (visible !== null) return {...information, description: {...information.description, text: visible}};
  return {...filterNaverDirectContributions(information, item => item !== '장소 소개'), description: null};
}

export function selectNativeDetailVisibleInformation(
  details: NativeDetailPresentation | null | undefined,
  showMenuAndPrice: boolean | undefined,
): NativeDetailPresentation | null | undefined {
  const information = details?.naverDirect;
  if (showMenuAndPrice !== false || details == null || information == null) return details;
  const visible = (item: string) => item !== labels.MENU && item !== labels.PRICE;
  return {
    ...details,
    naverDirect: {
      ...filterNaverDirectContributions(information, visible),
      fields: information.fields.filter(field => visible(field.label)),
    },
  };
}

function filterNaverDirectContributions(
  information: NaverDirectInformationView,
  visible: (item: string) => boolean,
): NaverDirectInformationView {
  const collectionContributions = information.collectionContributions
    ?.map(contribution => ({...contribution, items: contribution.items.filter(visible)}))
    .filter(contribution => contribution.items.length > 0);
  const informationSources = information.informationSources
    .map(source => {
      const latest = collectionContributions?.filter(contribution => contribution.sourceOrigin === source.id)
        .map(contribution => contribution.observedAt).sort().at(-1);
      return {...source, items: source.items.filter(visible),
        checkedOn: latest === undefined ? null : new Date(Date.parse(latest) + 9 * 60 * 60 * 1000).toISOString().slice(0, 10)};
    }).filter(source => source.items.length > 0);
  return {...information, informationSources, collectionContributions,
    collectedAt: collectionContributions?.map(contribution => contribution.observedAt).sort().at(-1) ?? null};
}

/** Extend only the Native display after the strict nested neutral reducer accepted the response. */
export function applyNaverDirectCompletion(previous: SavedPlaceCardDetailClientState, transition: SavedPlaceCardDetailTransition,
  value: Pick<NaverDirectSavedPlaceDetail, 'enrichment'>, completedAt: number): SavedPlaceCardDetailTransition {
  if (transition.state === previous || transition.state.presentation === null) return transition;
  const graph = value.enrichment;
  const pending = graph !== null && ['PENDING', 'PROCESSING', 'RETRY_WAIT'].includes(graph.status);
  const delayed = pending && previous.poll.logicalDispatchCount >= SAVED_PLACE_CARD_DETAIL_MAX_LOGICAL_DISPATCHES;
  const phase = pending ? delayed ? 'PREPARING_DELAYED' : 'PREPARING'
    : graph?.status === 'READY' ? 'READY' : graph?.status === 'PARTIAL' ? 'PARTIAL' : graph?.status === 'FAILED' ? 'FAILED' : 'ENRICHMENT_ABSENT';
  const t0 = previous.poll.t0EpochMs ?? completedAt;
  const poll = pending ? {...previous.poll, t0EpochMs: t0, boundaryEpochMs: previous.poll.boundaryEpochMs ?? t0 + SAVED_PLACE_CARD_DETAIL_POLL_CEILING_MS,
    confirmationElapsedSeconds: savedPlaceCardDetailConfirmationSeconds(t0, completedAt, previous.poll.confirmationElapsedSeconds)} : transition.state.poll;
  return {...transition, state: {...transition.state, phase, poll, presentation: {...transition.state.presentation, phase, statusMessage: null}}};
}
