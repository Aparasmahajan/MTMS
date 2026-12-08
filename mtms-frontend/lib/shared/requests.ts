/**
 * Requests from the organisation (an Org admin, an Admin or the super admin) to a project's
 * admins: release somebody, give somebody work, or a note. A request changes nothing by itself;
 * the project admin does the work and marks it done. Mirrors `RequestView` on the service.
 */

export type RequestKind = 'release' | 'assign' | 'note';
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

/** Release and assign are about one person; a note need not be. */
export function namesPerson(kind: string): boolean {
  return kind === 'release' || kind === 'assign';
}

export function kindLabel(kind: string): string {
  return REQUEST_KINDS.find((entry) => entry.key === kind)?.label ?? kind;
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
