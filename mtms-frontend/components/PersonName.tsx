'use client';

import Link from 'next/link';
import type { ReactNode } from 'react';
import { useTracker } from '@/components/TrackerProvider';

/**
 * A person's name. For somebody who oversees the organisation (an Org admin, or the super admin)
 * it opens that person's page on the Organisation screen, with everything they are on across
 * projects; for anyone else it is the plain name, since that page is not theirs to open.
 */
export function PersonName({
  userId,
  children,
}: {
  userId: string | null | undefined;
  children: ReactNode;
}) {
  const { snapshot } = useTracker();
  const oversees =
    snapshot.me.is_super_admin ||
    (snapshot.me.organisation_permissions ?? []).includes('org.monitor');
  if (!oversees || !userId) return <>{children}</>;
  return (
    <Link
      href={`/organisation?tab=person&person=${encodeURIComponent(userId)}`}
      title="Everything this person is on, across projects"
      onClick={(event) => event.stopPropagation()}
      style={{ color: 'inherit', textDecoration: 'underline', textDecorationColor: 'var(--color-divider)', textUnderlineOffset: 3 }}
    >
      {children}
    </Link>
  );
}
