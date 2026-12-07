/** One choice in a searchable picker. */
export interface SearchOption {
  value: string;
  label: string;
  /** Shown after the label, smaller — "SBC", "3 sub-activities". Also searched. */
  hint?: string;
}

/** Every word typed must appear somewhere in the label or hint, in any order, ignoring case. */
export function matchesQuery(option: SearchOption, query: string): boolean {
  const words = query.toLowerCase().split(/\s+/).filter(Boolean);
  if (words.length === 0) return true;
  const haystack = `${option.label} ${option.hint ?? ''}`.toLowerCase();
  return words.every((word) => haystack.includes(word));
}
