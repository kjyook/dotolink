import Image from 'next/image';

// Exact Figma exports from public-design, section 1989:6017.
// Inline exact SVG bytes; no generated geometry or remote runtime URL.
const icons = {
  search:
    '<svg preserveAspectRatio="none" overflow="visible" style="display: block;" width="20" height="20" viewBox="0 0 20 20" fill="none" xmlns="http://www.w3.org/2000/svg">\n<g id="dp icons/FiSearch">\n<path id="Vector" d="M9.16667 15.8333C12.8486 15.8333 15.8333 12.8486 15.8333 9.16667C15.8333 5.48477 12.8486 2.5 9.16667 2.5C5.48477 2.5 2.5 5.48477 2.5 9.16667C2.5 12.8486 5.48477 15.8333 9.16667 15.8333Z" stroke="#1E1B18" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"/>\n<path id="Vector_2" d="M17.5 17.5L13.875 13.875" stroke="#1E1B18" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"/>\n</g>\n</svg>\n',
  close:
    '<svg preserveAspectRatio="none" overflow="visible" style="display: block;" width="20" height="20" viewBox="0 0 20 20" fill="none" xmlns="http://www.w3.org/2000/svg">\n<g id="dp icons/FiX">\n<path id="Vector" d="M15 5L5 15" stroke="#6A635A" stroke-width="1.5" stroke-linecap="round" stroke-linejoin="round"/>\n<path id="Vector_2" d="M5 5L15 15" stroke="#6A635A" stroke-width="1.5" stroke-linecap="round" stroke-linejoin="round"/>\n</g>\n</svg>\n',
  chevron:
    '<svg preserveAspectRatio="none" overflow="visible" style="display: block;" width="18" height="18" viewBox="0 0 18 18" fill="none" xmlns="http://www.w3.org/2000/svg">\n<g id="Choice chevron">\n<path id="Vector" d="M6.75 3.75L12 9L6.75 14.25" stroke="#3A2417" stroke-width="1.5" stroke-linecap="round" stroke-linejoin="round"/>\n</g>\n</svg>\n',
  check:
    '<svg preserveAspectRatio="none" overflow="visible" style="display: block;" width="14" height="14" viewBox="0 0 14 14" fill="none" xmlns="http://www.w3.org/2000/svg">\n<g id="Selection check">\n<path id="Vector" d="M2.91667 7.29167L5.54167 9.91667L11.0833 4.375" stroke="white" stroke-width="1.5" stroke-linecap="round" stroke-linejoin="round"/>\n</g>\n</svg>\n',
} as const;

export function CandidateV2Icon({ name }: { readonly name: keyof typeof icons }) {
  const size = name === 'close' || name === 'search' ? 20 : name === 'chevron' ? 18 : 14;
  return (
    <Image
      aria-hidden="true"
      alt=""
      unoptimized
      src={`data:image/svg+xml,${encodeURIComponent(icons[name])}`}
      width={size}
      height={size}
    />
  );
}
