/** Deliberately plaintext: model output is neither HTML, Markdown nor an automatically linked URL. */
export function NaturalPlaceDescription({
  text,
  sheet = false,
}: {
  readonly text: string | null | undefined;
  readonly sheet?: boolean;
}) {
  if (text == null) return null;
  return (
    <section
      aria-label="장소 설명"
      className={
        sheet
          ? 'flex min-w-0 flex-col gap-3 border-t border-[var(--pp-color-navigation-border)] p-6'
          : 'grid min-w-0 gap-3 border-t border-[#e6e5e2] p-6'
      }
    >
      <h2 className="text-[17px] leading-[25px] font-bold">장소 설명</h2>
      <p className="min-w-0 text-sm leading-6 [overflow-wrap:anywhere] break-words text-[#6a635a]">
        {text}
      </p>
    </section>
  );
}
