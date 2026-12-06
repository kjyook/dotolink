import { SavedPlaceMapHome } from './saved-place-map-home';

export default function Home() {
  return (
    <main
      id="main-content"
      className="flex flex-1 flex-col bg-[var(--pp-color-canvas)] text-[var(--pp-color-content-primary)]"
    >
      <SavedPlaceMapHome />
    </main>
  );
}
