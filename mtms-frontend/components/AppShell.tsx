'use client';

import { useCallback, useRef, useState, type ReactNode } from 'react';
import Link from 'next/link';
import { usePathname, useRouter } from 'next/navigation';
import { get, send } from '@/lib/client/api';
import { useDismiss } from '@/lib/client/useDismiss';
import type { Snapshot } from '@/lib/shared/views';
import { useTracker } from './TrackerProvider';
import { InboxMenu } from './InboxMenu';
import { ErrorBanner, Notice } from './primitives';
import { urgencyOf } from '@/lib/shared/schedule';
import { isOverdue, todayIso } from '@/lib/shared/tickets';

/**
 * A single sticky header that wraps to a second line when the tabs do not fit.
 * Left of the tabs: the org + project switcher.
 *
 * The design bundle lists "Sign in" as a tenth tab because the prototype had to show
 * every screen from one page. In the real app that screen is reached by not having a
 * session, so its slot here is the signed-in user and a way out.
 */

function tabsFor(
  snapshot: Snapshot,
): { label: string; href: string; match: string; badge?: number }[] {
  // Overdue only: a count of everything open would never be zero and stop being read.
  const overdue = (snapshot.my_work ?? []).filter(
    (item) => urgencyOf(item) === 'overdue',
  ).length;
  // Overdue tickets that are the reader's own — assigned to them — for the same reason.
  const today = todayIso();
  const ticketBadge = (snapshot.tickets ?? []).filter(
    (ticket) => ticket.assignee_id === snapshot.me.user_id && isOverdue(ticket, today),
  ).length;
  return [
    { label: 'Overview', href: '/', match: '/' },
    { label: 'My work', href: '/my-work', match: '/my-work', badge: overdue },
    { label: 'Matrix', href: '/matrix', match: '/matrix' },
    { label: 'Pipeline', href: '/pipeline', match: '/pipeline' },
    { label: 'Schedule', href: '/schedule', match: '/schedule' },
    { label: 'Tickets', href: '/tickets', match: '/tickets', badge: ticketBadge },
    { label: 'Drift', href: '/drift', match: '/drift' },
    // Every project and person, for the company owner and the platform. Held organisation-wide.
    ...(snapshot.me.is_super_admin ||
    (snapshot.me.organisation_permissions ?? []).includes('org.monitor')
      ? [{ label: 'Organisation', href: '/organisation', match: '/organisation' }]
      : []),
  ];
}

/** A count beside a menu entry: dark rather than red, since an open request is not late. */
const COUNT_BADGE = {
  marginLeft: 6,
  minWidth: 18,
  padding: '0 5px',
  fontSize: 11,
  lineHeight: '18px',
  textAlign: 'center',
  fontFamily: 'var(--font-body)',
  background: 'var(--color-text)',
  color: 'var(--color-bg)',
} as const;

/** Setting the project up and seeing who did what: out of the row everybody uses every day. */
const ADMIN_LINKS = [
  { label: 'Configure', href: '/configure', note: 'columns, stages, workflow, wording' },
  { label: 'Access', href: '/access', note: 'people, teams and permissions' },
  { label: 'Requests', href: '/requests', note: 'what the organisation has asked of this project' },
  { label: 'Allocation', href: '/allocation', note: "each person's share of their time, and who is free" },
  { label: 'Audit', href: '/audit', note: 'every change, who and when' },
];

export function AppShell({ children }: { children: ReactNode }) {
  const { snapshot, pending, error, clearError, notice, setNotice, apply, can, signOut } =
    useTracker();
  const pathname = usePathname();
  const router = useRouter();
  const [switcherOpen, setSwitcherOpen] = useState(false);
  const switcherRoot = useRef<HTMLDivElement>(null);
  const closeSwitcher = useCallback(() => setSwitcherOpen(false), []);
  useDismiss(switcherRoot, switcherOpen, closeSwitcher);
  const [adminOpen, setAdminOpen] = useState(false);
  const adminRoot = useRef<HTMLDivElement>(null);
  const closeAdmin = useCallback(() => setAdminOpen(false), []);
  useDismiss(adminRoot, adminOpen, closeAdmin);
  const adminActive = ADMIN_LINKS.some((link) => pathname.startsWith(link.href));
  // Requests are for whoever manages people here; the service counts them only for those.
  const managesPeople =
    can('assignment.manage') || can('project.members.manage') || can('allocation.manage');
  const seesAllocation = can('allocation.view') || snapshot.me.is_super_admin;
  const openRequests = snapshot.me.open_requests ?? 0;
  const adminLinks = ADMIN_LINKS.filter(
    (link) =>
      (link.href !== '/requests' || managesPeople) && (link.href !== '/allocation' || seesAllocation),
  );

  const tabs = tabsFor(snapshot);
  const isActive = (match: string) =>
    match === '/' ? pathname === '/' : pathname.startsWith(match);

  async function pickProject(projectId: string) {
    setSwitcherOpen(false);
    if (projectId === snapshot.project.id) return;
    const switched = await apply(null, () =>
      send<Snapshot>('/api/v1/projects/select', 'POST', { project_id: projectId }),
    );
    // Only on success. On a failure the error banner says why, and moving to the dashboard of
    // the project they were already in reads as though the switch had worked.
    if (switched) router.push('/');
  }

  const otherOrganisations = (snapshot.me.organisations ?? []).filter(
    (organisation) => organisation.id !== snapshot.org.id,
  );

  /**
   * A session belongs to one organisation, so moving to another is a new session there — the
   * service issues it and ends this one — and then a fresh snapshot, from that organisation's
   * default project.
   */
  async function pickOrganisation(tenantId: string) {
    setSwitcherOpen(false);
    const switched = await apply(null, async () => {
      await send('/api/v1/auth/switch-organisation', 'POST', { tenant_id: tenantId });
      return get<Snapshot>('/api/v1/snapshot');
    });
    if (switched) router.push('/');
  }

  return (
    <div style={{ minHeight: '100vh', paddingBottom: 64 }}>
      <header
        style={{
          display: 'flex',
          alignItems: 'center',
          flexWrap: 'wrap',
          padding: '0 var(--space-6)',
          minHeight: 58,
          borderBottom: '1px solid var(--color-divider)',
          background: 'var(--color-bg)',
          position: 'sticky',
          top: 0,
          zIndex: 30,
        }}
      >
        <div ref={switcherRoot} style={{ display: 'contents' }}>
        <button
          type="button"
          onClick={() => setSwitcherOpen((open) => !open)}
          aria-expanded={switcherOpen}
          style={{
            display: 'flex',
            alignItems: 'center',
            gap: 'var(--space-3)',
            paddingRight: 'var(--space-4)',
            flex: 'none',
            border: 0,
            background: 'transparent',
            cursor: 'pointer',
            color: 'inherit',
          }}
        >
          <span
            style={{
              fontFamily: 'var(--font-heading)',
              fontWeight: 600,
              fontSize: 20,
              whiteSpace: 'nowrap',
            }}
          >
            {snapshot.org.name}
          </span>
          <span style={{ width: 1, height: 16, background: 'var(--color-divider)', flex: 'none' }} />
          <span
            style={{
              fontFamily: 'var(--font-heading)',
              fontSize: 15,
              letterSpacing: '.09em',
              textTransform: 'uppercase',
              color: 'var(--color-accent-700)',
              whiteSpace: 'nowrap',
            }}
          >
            {snapshot.project.key}
          </span>
          <span style={{ fontSize: 10, color: 'var(--color-neutral-600)' }}>▼</span>
        </button>

        {switcherOpen ? (
          <div
            className="blueprint"
            style={{
              position: 'absolute',
              top: 58,
              left: 'var(--space-6)',
              width: 330,
              background: 'var(--color-bg)',
              boxShadow: 'var(--shadow-md)',
              zIndex: 40,
            }}
          >
            <i className="corner tl" />
            <i className="corner tr" />
            <i className="corner bl" />
            <i className="corner br" />
            {otherOrganisations.length > 0 ? (
              <>
                <div
                  className="kicker"
                  style={{
                    padding: 'var(--space-3) var(--space-4)',
                    borderBottom: '1px solid var(--color-divider)',
                    letterSpacing: '.13em',
                  }}
                >
                  Other organisations
                </div>
                {otherOrganisations.map((organisation) => (
                  <button
                    key={organisation.id}
                    type="button"
                    onClick={() => pickOrganisation(organisation.id)}
                    className="hoverable"
                    style={{
                      display: 'flex',
                      width: '100%',
                      alignItems: 'baseline',
                      gap: 'var(--space-3)',
                      padding: 'var(--space-3) var(--space-4)',
                      borderBottom: '1px solid var(--color-divider)',
                      border: 0,
                      background: 'transparent',
                      textAlign: 'left',
                      color: 'inherit',
                    }}
                  >
                    <span style={{ flex: 1, fontFamily: 'var(--font-heading)', fontSize: 16 }}>
                      {organisation.name}
                    </span>
                    <span style={{ fontSize: 12, color: 'var(--color-neutral-600)' }}>switch</span>
                  </button>
                ))}
              </>
            ) : null}
            <div
              className="kicker"
              style={{
                padding: 'var(--space-3) var(--space-4)',
                borderBottom: '1px solid var(--color-divider)',
                letterSpacing: '.13em',
              }}
            >
              {snapshot.org.name} — projects
            </div>
            {snapshot.projects.map((project) => (
              <button
                key={project.id}
                type="button"
                onClick={() => pickProject(project.id)}
                className="hoverable"
                style={{
                  display: 'flex',
                  width: '100%',
                  alignItems: 'baseline',
                  gap: 'var(--space-3)',
                  padding: 'var(--space-3) var(--space-4)',
                  borderBottom: '1px solid var(--color-divider)',
                  border: 0,
                  background: 'transparent',
                  textAlign: 'left',
                  color: 'inherit',
                }}
              >
                <span
                  style={{
                    flex: 1,
                    fontFamily: 'var(--font-heading)',
                    fontSize: 16,
                    letterSpacing: '.06em',
                    textTransform: 'uppercase',
                  }}
                >
                  {project.key}
                </span>
                <span style={{ fontSize: 12, color: 'var(--color-neutral-600)' }}>
                  {project.configured
                    ? `${project.sub_module_count} modules`
                    : 'not configured'}
                </span>
              </button>
            ))}
            {/*
              The NEW_PROJECT_KEY box used to be here, and it never worked.

              It sent `{ key }` and nothing else, while the service reads
              `CreateProjectRequest(key, name, description)` — so `name` arrived null against a
              NOT NULL column and the insert failed. Every click was an error, and the audit line
              it would have written reads "project created — null".

              Not repaired in place, because a switcher is the wrong home for it: creating a
              project is an organisation-wide act, and the dropdown for moving between projects
              is where people go to move between projects. It lives on Configure now, for an
              organisation administrator, and on the super admin console per organisation.
            */}

            <div
              style={{
                display: 'flex',
                alignItems: 'center',
                justifyContent: 'space-between',
                padding: 'var(--space-3) var(--space-4)',
                fontSize: 12,
                color: 'var(--color-neutral-600)',
              }}
            >
              <span>Organisations &amp; admins</span>
              {snapshot.me.is_super_admin ? (
                <Link
                  href="/platform"
                  style={{
                    fontFamily: 'var(--font-heading)',
                    letterSpacing: '.1em',
                    textTransform: 'uppercase',
                  }}
                >
                  super admin →
                </Link>
              ) : (
                // Anyone else is told where it lives without being told they cannot reach it.
                <span
                  style={{
                    fontFamily: 'var(--font-heading)',
                    letterSpacing: '.1em',
                    textTransform: 'uppercase',
                  }}
                >
                  super admin
                </span>
              )}
            </div>
          </div>
        ) : null}
        </div>

        <nav style={{ display: 'flex', flexWrap: 'wrap', flex: '1 1 auto', minWidth: 0 }}>
          {tabs.map((tab) => {
            const active = isActive(tab.match);
            return (
              <Link
                key={tab.label}
                href={tab.href}
                className="hoverable"
                style={{
                  position: 'relative',
                  display: 'flex',
                  alignItems: 'center',
                  flex: 'none',
                  whiteSpace: 'nowrap',
                  height: 57,
                  padding: '0 var(--space-3)',
                  fontFamily: 'var(--font-heading)',
                  fontSize: 15,
                  letterSpacing: '.03em',
                  textTransform: 'uppercase',
                  color: active ? 'var(--color-text)' : 'var(--color-neutral-700)',
                }}
              >
                {tab.label}
                {tab.badge ? (
                  <span
                    title={`${tab.badge} overdue`}
                    style={{
                      marginLeft: 6,
                      minWidth: 18,
                      padding: '0 5px',
                      fontSize: 11,
                      lineHeight: '18px',
                      textAlign: 'center',
                      fontFamily: 'var(--font-body)',
                      background: 'var(--color-danger)',
                      color: 'var(--color-bg)',
                    }}
                  >
                    {tab.badge}
                  </span>
                ) : null}
                {active ? (
                  <span
                    style={{
                      position: 'absolute',
                      left: 0,
                      right: 0,
                      bottom: -1,
                      height: 2,
                      background: 'var(--color-accent)',
                    }}
                  />
                ) : null}
              </Link>
            );
          })}
          <div ref={adminRoot} style={{ position: 'relative', flex: 'none' }}>
            <button
              type="button"
              className="hoverable"
              aria-haspopup="menu"
              aria-expanded={adminOpen}
              onClick={() => setAdminOpen((open) => !open)}
              style={{
                position: 'relative',
                display: 'flex',
                alignItems: 'center',
                gap: 4,
                height: 57,
                padding: '0 var(--space-3)',
                border: 0,
                background: 'transparent',
                cursor: 'pointer',
                fontFamily: 'var(--font-heading)',
                fontSize: 15,
                letterSpacing: '.03em',
                textTransform: 'uppercase',
                color: adminActive ? 'var(--color-text)' : 'var(--color-neutral-700)',
              }}
            >
              Admin
              {openRequests ? (
                <span style={COUNT_BADGE} title={`${openRequests} open requests`}>
                  {openRequests}
                </span>
              ) : null}
              <span aria-hidden style={{ fontSize: 10 }}>▾</span>
              {adminActive ? (
                <span
                  style={{
                    position: 'absolute',
                    left: 0,
                    right: 0,
                    bottom: -1,
                    height: 2,
                    background: 'var(--color-accent)',
                  }}
                />
              ) : null}
            </button>
            {adminOpen ? (
              <div
                role="menu"
                style={{
                  position: 'absolute',
                  top: '100%',
                  left: 0,
                  zIndex: 40,
                  minWidth: 260,
                  background: 'var(--color-surface)',
                  border: '1px solid var(--color-divider)',
                  boxShadow: 'var(--shadow-md)',
                }}
              >
                {adminLinks.map((link) => (
                  <Link
                    key={link.href}
                    href={link.href}
                    role="menuitem"
                    className="hoverable"
                    onClick={() => setAdminOpen(false)}
                    style={{
                      display: 'block',
                      padding: 'var(--space-2) var(--space-3)',
                      borderBottom: '1px solid var(--color-divider)',
                      color: 'inherit',
                      fontWeight: pathname.startsWith(link.href) ? 600 : 400,
                    }}
                  >
                    <div style={{ fontSize: 13 }}>
                      {link.label}
                      {link.href === '/requests' && openRequests ? (
                        <span style={COUNT_BADGE}>
                          {openRequests}
                        </span>
                      ) : null}
                    </div>
                    <div style={{ fontSize: 11, color: 'var(--color-neutral-600)' }}>{link.note}</div>
                  </Link>
                ))}
              </div>
            ) : null}
          </div>
        </nav>

        <div
          style={{
            display: 'flex',
            alignItems: 'center',
            gap: 'var(--space-3)',
            fontSize: 13,
            color: 'var(--color-neutral-700)',
            flex: 'none',
            whiteSpace: 'nowrap',
            paddingLeft: 'var(--space-3)',
          }}
        >
          <span style={{ width: 1, height: 18, background: 'var(--color-divider)', flex: 'none' }} />
          <span aria-live="polite" style={{ minWidth: 44, textAlign: 'right', fontSize: 12 }}>
            {pending ? 'saving…' : ''}
          </span>
          <>
              {/*
                In the header rather than on a screen of its own. A notification people have to
                navigate to is one they see on Friday, and two of the three kinds exist because
                somebody is waiting.
              */}
              <InboxMenu />
              {/*
                The name is the link to your own account, rather than a tab of its own. Nobody
                goes looking for a "Profile" tab between Drift and Configure, and everybody
                already knows their own name is the thing in the corner that means "me".
              */}
              <Link
                href="/profile"
                title="Your name and password"
                style={{ color: 'inherit', textDecoration: 'none' }}
              >
                {snapshot.me.display_name}
                {snapshot.me.role_names.length ? ` · ${snapshot.me.role_names.join(', ')}` : ''}
              </Link>
              <button
                type="button"
                onClick={signOut}
                style={{
                  border: 0,
                  background: 'transparent',
                  cursor: 'pointer',
                  fontFamily: 'var(--font-heading)',
                  fontSize: 13,
                  letterSpacing: '.08em',
                  textTransform: 'uppercase',
                  color: 'var(--color-neutral-600)',
                }}
              >
                Sign out
              </button>
          </>
        </div>
      </header>

      {error || notice ? (
        <div style={{ padding: 'var(--space-4) var(--space-6) 0' }}>
          {error ? <ErrorBanner message={error} onDismiss={clearError} /> : null}
          {notice ? <Notice message={notice} onDismiss={() => setNotice(null)} /> : null}
        </div>
      ) : null}

      {children}
    </div>
  );
}
