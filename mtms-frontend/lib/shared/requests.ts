/**
 * Requests from the organisation (an Org admin, an Admin or the super admin) to a project's
 * admins: release somebody, give somebody work, or a note. A request changes nothing by itself;
 * the project admin does the work and marks it done. Mirrors `RequestView` on the service.
 */

export type RequestKind = 'release' | 'assign' | 'note' | 'share';
export type RequestStatus = 'open' | 'accepted' | 'declined' | 'done';

export interface RequestComment {
  author: string;
  body: string;
  at: string;
}

export interface RequestView {
  id: string;
  project_id: string;
  project_key: string;
  kind: RequestKind | string;
  subject_user_id: string | null;
  subject_name: string | null;
  subject_email: string | null;
  note: string;
  due_date: string | null;
  /** A share request: the project wanting the time, how much and when. Null otherwise. */
  share_project_id: string | null;
  share_project_key: string | null;
  share_percent: number | null;
  share_from: string | null;
  share_to: string | null;
  status: RequestStatus | string;
  raised_by: string;
  raised_at: string;
  status_by: string | null;
  status_at: string | null;
  comments: RequestComment[];
  /** The statuses this reader may move it to; empty unless they manage people on the project. */
  next: string[];
  can_reply: boolean;
}

export const REQUEST_KINDS: { key: RequestKind; label: string; hint: string }[] = [
  { key: 'release', label: 'Release', hint: 'Free somebody from this project' },
  { key: 'assign', label: 'Assign', hint: 'Give somebody work on this project' },
  { key: 'note', label: 'Note', hint: 'Anything else' },
];

/** Release, assign and share are about one person; a note need not be. */
export function namesPerson(kind: string): boolean {
  return kind === 'release' || kind === 'assign' || kind === 'share';
}

export function kindLabel(kind: string): string {
  if (kind === 'share') return 'Share';
  return REQUEST_KINDS.find((entry) => entry.key === kind)?.label ?? kind;
}

/** "ALPHA asks for 30% from 2026-12-14 to 2027-01-31" — what a share request wants. */
export function shareLine(request: RequestView): string | null {
  if (request.kind !== 'share' || request.share_percent == null) return null;
  const when = request.share_to
    ? `from ${request.share_from} to ${request.share_to}`
    : `from ${request.share_from}`;
  return `${request.share_project_key ?? 'Another project'} asks ${request.project_key} for ${request.share_percent}% ${when}`;
}

/** The button that moves a request to `status`. */
export function moveLabel(status: string): string {
  switch (status) {
    case 'accepted':
      return 'Accept';
    case 'declined':
      return 'Decline';
    case 'done':
      return 'Mark done';
    default:
      return status;
  }
}

/** Not yet done or declined. */
export function isOpenRequest(request: RequestView): boolean {
  return request.status === 'open' || request.status === 'accepted';
}
