import type { SavedPlaceCardDetailBodyPresentation } from '@pinpop/shared/saved-place-card-detail-client';
import type { SavedPlaceCardDetailWebInformationPresentation } from '@pinpop/shared/saved-place-card-detail-client';
import { NaturalPlaceDescription } from './natural-place-description';

function Icon({ name, size }: { readonly name: 'alert' | 'sparkles'; readonly size: number }) {
  const common = {
    fill: 'none',
    stroke: 'currentColor',
    strokeLinecap: 'round' as const,
    strokeLinejoin: 'round' as const,
    strokeWidth: 2,
  };
  return (
    <svg aria-hidden="true" focusable="false" width={size} height={size} viewBox="0 0 24 24">
      {name === 'alert' ? (
        <>
          <circle {...common} cx="12" cy="12" r="9" />
          <path {...common} d="M12 7v6M12 17h.01" />
        </>
      ) : (
        <>
          <path {...common} d="m12 3 1.1 3.2L16 8l-2.9 1.8L12 13l-1.1-3.2L8 8l2.9-1.8Z" />
          <path {...common} d="m5 14 .7 2.3L8 17.5l-2.3 1.2L5 21l-.7-2.3L2 17.5l2.3-1.2Z" />
        </>
      )}
    </svg>
  );
}

export function StatusCard({ body }: { readonly body: SavedPlaceCardDetailBodyPresentation }) {
  if (body.statusMessage === null) return null;
  const failed = body.phase === 'FAILED';
  const warning =
    body.phase === 'PREPARING_DELAYED' ||
    body.phase === 'PARTIAL' ||
    body.phase === 'ENRICHMENT_ABSENT';
  return (
    <section
      aria-live="polite"
      className={`relative flex min-h-[72px] items-center gap-2.5 overflow-hidden rounded-[20px] border px-3.5 py-3 ${failed ? 'border-[rgba(181,73,73,.28)] bg-[#fff5f3]' : warning ? 'border-[#d2731f] bg-[#ffeedc]' : 'border-[rgba(44,138,123,.28)] bg-[#effaf7]'}`}
      role="status"
    >
      <span
        className={`flex size-[34px] shrink-0 items-center justify-center rounded-full ${failed ? 'text-[#b54949]' : warning ? 'bg-[#efe9df] text-[#d2731f]' : 'bg-[#e6f3f0] text-[#2c8a7b]'}`}
      >
        <Icon name={failed ? 'alert' : 'sparkles'} size={failed ? 24 : 16} />
      </span>
      <span className="min-w-0 flex-1">
        <strong className="block text-[13px] leading-5">{body.statusMessage.title}</strong>
        <span
          className={`block text-[11px] leading-4 ${failed ? 'text-[#b54949]' : 'text-[#2c8a7b]'}`}
        >
          {body.statusMessage.body}
        </span>
      </span>
      {body.phase === 'PREPARING' || body.phase === 'PREPARING_DELAYED' ? (
        <span
          aria-hidden="true"
          data-testid={
            body.phase === 'PREPARING' && !body.reduceMotion
              ? 'saved-place-detail-shimmer'
              : undefined
          }
          className={`absolute inset-x-[13px] bottom-0 h-[3px] rounded-full ${body.phase === 'PREPARING' && !body.reduceMotion ? 'animate-pulse bg-gradient-to-r from-transparent via-[#2c8a7b] to-transparent' : 'bg-[#efe9df]'}`}
          style={
            body.phase === 'PREPARING' && !body.reduceMotion
              ? { animationDuration: '1200ms' }
              : undefined
          }
        />
      ) : null}
    </section>
  );
}

const DOTS = ['#ef8ebb', '#a895ea', '#d97519'];
export function WebInformation({
  body,
  webInformation,
  sheet = false,
}: {
  readonly body: SavedPlaceCardDetailBodyPresentation;
  readonly webInformation?: SavedPlaceCardDetailWebInformationPresentation;
  readonly sheet?: boolean;
}) {
  if (body.origin === 'USER_CONFIRMED') return null;
  if (body.naturalDescription !== undefined)
    return <NaturalPlaceDescription text={body.naturalDescription} sheet={sheet} />;
  const web = webInformation ?? body.webInformation;
  if (web.kind === 'EMPTY' || web.kind === 'ABSENT') return null;
  return (
    <section
      className={
        sheet
          ? 'flex min-w-0 flex-col gap-3 border-t border-[var(--pp-color-navigation-border)] p-6'
          : 'flex max-w-full min-w-0 flex-col gap-3 rounded-3xl border border-[#ede6dc] bg-white p-4'
      }
    >
      <div className="flex flex-wrap items-center gap-2">
        <h2
          className={
            sheet ? 'text-[17px] leading-[25px] font-bold' : 'text-base leading-6 font-normal'
          }
        >
          {sheet ? '웹에서 찾은 정보' : web.heading}
        </h2>
        {web.badge ? (
          <span className="flex items-center gap-1 rounded-full bg-[#effaf7] px-2 py-[3px] text-[11px] leading-4 tracking-[.055px] text-[#2c8a7b]">
            <Icon name="sparkles" size={12} />
            {web.badge}
          </span>
        ) : null}
      </div>
      {web.kind === 'LOADING' ? (
        <div aria-label="웹 정보 확인 중" className="grid gap-3 py-1">
          {['94%', '77%', '88%'].map((width) => (
            <span
              aria-hidden="true"
              data-testid={web.activity === 'SHIMMER' ? 'saved-place-detail-shimmer' : undefined}
              className={`h-3 rounded-full bg-[#efe9df] ${web.activity === 'SHIMMER' ? 'animate-pulse' : ''}`}
              key={width}
              style={{
                width,
                animationDuration: web.activity === 'SHIMMER' ? '1200ms' : undefined,
              }}
            />
          ))}
        </div>
      ) : null}
      {web.title ? <strong className="text-xs leading-[18px]">{web.title}</strong> : null}
      {web.body ? (
        <p
          className={`max-w-full min-w-0 [overflow-wrap:anywhere] break-words text-[#6a635a] ${sheet ? 'text-sm leading-6' : 'text-xs leading-[18px]'}`}
        >
          {web.body}
        </p>
      ) : null}
      {web.units.length ? (
        <ul className="grid gap-[7px]">
          {web.units.map((unit, index) => (
            <li
              className={
                sheet
                  ? 'min-w-0'
                  : 'grid max-w-full min-w-0 grid-cols-[7px_minmax(0,1fr)] items-start gap-[7px]'
              }
              data-testid="saved-place-detail-web-unit"
              key={`${index}-${unit.text}`}
            >
              <span
                aria-hidden="true"
                className={sheet ? 'hidden' : 'mt-[5.5px] size-[7px] rounded-full'}
                style={{ background: DOTS[index % 3] }}
              />
              <span
                className={`max-w-full min-w-0 [overflow-wrap:anywhere] break-words text-[#6a635a] ${sheet ? 'text-sm leading-6' : 'text-xs leading-[18px]'}`}
                data-testid="saved-place-detail-web-unit-copy"
              >
                <span className="whitespace-pre-wrap">{unit.text}</span>
              </span>
            </li>
          ))}
        </ul>
      ) : null}
    </section>
  );
}

export function SourceInformation({
  body,
  platform,
  sheet = false,
}: {
  readonly body: SavedPlaceCardDetailBodyPresentation;
  readonly platform?: 'TikTok' | 'Instagram';
  readonly sheet?: boolean;
}) {
  if (body.sourceInformation.length === 0 || body.sourceInformationHeading === null) return null;
  return (
    <section
      className={
        sheet
          ? 'flex min-w-0 flex-col gap-3 border-t border-[var(--pp-color-navigation-border)] p-6'
          : 'flex max-w-full min-w-0 flex-col gap-3 rounded-3xl border border-[#ede6dc] bg-white p-4'
      }
    >
      <h2
        className={
          sheet ? 'text-[17px] leading-[25px] font-bold' : 'text-base leading-6 font-normal'
        }
      >
        {body.origin === 'USER_CONFIRMED'
          ? '장소 메모'
          : sheet
            ? platform
              ? platform + ' 게시글 속 이곳'
              : '게시글 속 이곳'
            : body.sourceInformationHeading}
      </h2>
      {body.sourceInformation.map((block, index) => (
        <div
          className={`grid max-w-full min-w-0 gap-[7px] ${index ? 'border-t border-[#ede6dc] pt-3' : ''}`}
          data-testid="saved-place-detail-source-block"
          key={`${index}-${block.summary}`}
        >
          {block.summary !== null ? (
            <div className="flex max-w-full min-w-0 items-start gap-2">
              <strong
                aria-hidden="true"
                className={sheet ? 'hidden' : 'text-[22px] leading-[30px] text-[#dcd3c6]'}
              >
                ❝
              </strong>
              <p
                className={`max-w-full min-w-0 flex-1 [overflow-wrap:anywhere] break-words whitespace-pre-wrap text-[#6a635a] ${sheet ? 'text-sm leading-6' : 'text-xs leading-[18px]'}`}
              >
                {block.summary}
              </p>
            </div>
          ) : null}
          {block.keywordLine ? (
            <p className="max-w-full min-w-0 text-[11px] leading-4 [overflow-wrap:anywhere] break-words whitespace-pre-wrap text-[#2c8a7b]">
              {block.keywordLine}
            </p>
          ) : null}
        </div>
      ))}
    </section>
  );
}
