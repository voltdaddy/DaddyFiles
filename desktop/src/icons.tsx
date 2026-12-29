// Lines only, all drawn on 24 by 24.
const ICONS = {
  phone: "M8 3h8a1 1 0 0 1 1 1v16a1 1 0 0 1-1 1H8a1 1 0 0 1-1-1V4a1 1 0 0 1 1-1zM11 18h2", pc: "M3 5h18v11H3zM8 20h8M12 16v4", file: "M7 3h7l4 4v14H7zM14 3v4h4", folder: "M3 6h6l2 2h10v11H3z",
  up: "M12 20V4M5 11l7-7 7 7", down: "M12 4v16M5 13l7 7 7-7", send: "M12 16V5M7 9.5l5-5 5 5M5 20h14", check: "M5 12.5l4.700 4.700L19 7", close: "M6 6l12 12M18 6L6 18", more: "M6 9.500l6 6 6-6",
  lost: "M3 9a13 13 0 0 1 18 0M6.500 13a8 8 0 0 1 11 0M12 18h.01M4 3l16 18", pause: "M9 6v12M15 6v12", play: "M8 5.500l10 6.500-10 6.500z",
  search: "M10.500 4a6.500 6.500 0 1 0 0 13 6.500 6.500 0 0 0 0-13zM15.500 15.500L20 20", next: "M9 5l7 7-7 7", back: "M20 12H5M11 5l-7 7 7 7",
  grid: "M4 4h7v7H4zM13 4h7v7h-7zM4 13h7v7H4zM13 13h7v7h-7z", list: "M4 5h4v4H4zM4 15h4v4H4zM12 7h8M12 17h8", compact: "M4 5h16M4 9.700h16M4 14.300h16M4 19h16",
  min: "M5 12h14", max: "M6 6h12v12H6z",
};
export type IconName = keyof typeof ICONS;
export const Icon = (p: { of: IconName; size?: number; width?: number }) => (
  <svg width={p.size ?? 22} height={p.size ?? 22} viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width={p.width ?? 1.9} stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d={ICONS[p.of]} /></svg>
);
export const Round = (p: { of: IconName; name: string; onClick: () => void; turned?: boolean }) => (
  <button class="round" classList={{ turned: p.turned }} title={p.name} aria-label={p.name} onClick={p.onClick}><Icon of={p.of} size={19} width={2.1} /></button>
);
