import {parseNeutralMapAction, type NeutralMapAction} from '@pinpop/shared';
/** https://guide.ncloud-docs.com/docs/application-maps-url-scheme-vpc
 * Official documented search/coordinate schemes only. Exact listings keep the observed HTTPS link. */
export async function openNativeNaverMap(input: {action: NeutralMapAction; name: string; address: string;
  applicationId?: string | null; isCurrent: () => boolean; canOpen: (url: string) => Promise<boolean>; open: (url: string) => Promise<unknown>}) {
  const action = parseNeutralMapAction(input.action);
  if (!input.isCurrent()) return;
  let applicationId = input.applicationId;
  if (applicationId === undefined) {try {applicationId = (await import('expo-application')).applicationId;} catch {applicationId = null;}}
  if (!input.isCurrent()) return;
  const searchQuery = regionalPlaceQuery(input.name, input.address);
  const web = action.mode === 'SEARCH' ? `https://map.naver.com/p/search/${encodeURIComponent(searchQuery)}` : action.url;
  let native: string | null = null;
  if (applicationId && /^[A-Za-z][A-Za-z0-9_-]*(?:\.[A-Za-z0-9_-]+)+$/u.test(applicationId)) {
    const app = encodeURIComponent(applicationId);
    if (action.mode === 'SEARCH') native = `nmap://search?query=${encodeURIComponent(searchQuery)}&appname=${app}`;
    if (action.mode === 'COORDINATE') {
      const center = new URL(action.url).searchParams.get('c')?.split(',');
      if (center?.length === 2 && center.every(v => /^(?:0|[1-9][0-9]*)(?:\.[0-9]+)?$/u.test(v))
        && Number(center[0]) >= 124 && Number(center[0]) <= 132 && Number(center[1]) >= 33 && Number(center[1]) <= 39)
        native = `nmap://place?lat=${center[1]}&lng=${center[0]}&name=${encodeURIComponent(input.name + ' ' + input.address)}&appname=${app}`;
    }
  }
  if (native) {
    try {const installed = await input.canOpen(native); if (!input.isCurrent()) return;
      if (installed) {try {await input.open(native); return;} catch {if (!input.isCurrent()) return;}}
    } catch {if (!input.isCurrent()) return;}
  }
  if (input.isCurrent()) await input.open(web);
}

/** Use only administrative levels present in the address; omit road, building, town and floor. */
function regionalPlaceQuery(name: string, address: string): string {
  const text = (value: string) => value.normalize('NFC').replace(/[\s\p{Z}\uFEFF]+/gu, ' ').trim();
  const tokens = text(address).split(' ');
  const prefix: string[] = [];
  let index = 0;
  const firstLevel = /^(?:서울(?:특별시|시)?|(?:부산|대구|인천|광주|대전|울산)(?:광역시|시)?|세종(?:특별자치시|시)?|경기(?:도)?|강원(?:특별자치도|도)?|충청[남북]도|충[남북]|전라[남북]도|전[남북]|전북특별자치도|경상[남북]도|경[남북]|제주(?:특별자치도|도)?)$/u;
  if (firstLevel.test(tokens[index] ?? '')) prefix.push(tokens[index++]!.replace(/(?:특별자치시|특별시|광역시|시)$/u, ''));
  if (/^[가-힣0-9]+(?:시|군)$/u.test(tokens[index] ?? '')) prefix.push(tokens[index++]!);
  if (/^[가-힣0-9]+구$/u.test(tokens[index] ?? '')) prefix.push(tokens[index]!);
  return [...prefix, text(name)].filter(Boolean).join(' ');
}
