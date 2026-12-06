import type { PageStackProps } from '../components/layout/page-navigation';

/** Existing root/feature tests inspect composition; native gestures have separate coverage. */
export function NativePageStack({ pages }: PageStackProps) {
  return (
    <>
      {pages.map((page) => (
        <FragmentPage key={page.id} render={page.render} />
      ))}
    </>
  );
}
function FragmentPage({ render }: { render: PageStackProps['pages'][number]['render'] }) {
  return <>{render()}</>;
}
