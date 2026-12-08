'use client';

import { Suspense, useEffect, useState } from 'react';
import { useRouter, useSearchParams } from 'next/navigation';
import { ApiError, get, send } from '@/lib/client/api';
import { Blueprint } from '@/components/primitives';

/**
 * Sign in — email and password only. No SSO in this release and no self sign-up:
 * accounts are created by invitation and the invited user sets their own password.
 */
/** Where to go after signing in: only ever a path on this site, never another origin. */
function safeNext(raw: string | null): string {
  return raw && raw.startsWith('/') && !raw.startsWith('//') && !raw.startsWith('/login')
    ? raw
    : '/';
}

function SignInCard() {
  const router = useRouter();
  const params = useSearchParams();
  const denied = params.get('denied') === '1';
  const next = safeNext(params.get('next'));

  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [error, setError] = useState(
    denied
      ? params.get('reason') ?? 'That account cannot open any project in this organisation.'
      : '',
  );
  const [busy, setBusy] = useState(false);
  // True while a silent refresh is being tried; the form is not shown until it has failed.
  const [restoring, setRestoring] = useState(!denied);

  // The forgotten-password panel, opened in place rather than on its own route: it needs the
  // address that is already typed into the field above, and a second page would ask for it again.
  const [forgot, setForgot] = useState(false);
  const [forgotSent, setForgotSent] = useState<string | null>(null);
  const [sendingReset, setSendingReset] = useState(false);

  /**
   * After a denial the session is still good — it is this organisation that has nothing to open.
   * Somebody in several organisations would otherwise be stuck here, because signing in again
   * lands them back in the one they were last in. So offer the others.
   */
  const [elsewhere, setElsewhere] = useState<{ id: string; name: string }[]>([]);
  const [switching, setSwitching] = useState<string | null>(null);

  useEffect(() => {
    if (!denied) return;
    void get<{ current_id: string; organisations: { id: string; name: string }[] }>(
      '/api/v1/auth/organisations',
    )
      .then(({ data }) =>
        setElsewhere(data.organisations.filter((organisation) => organisation.id !== data.current_id)),
      )
      .catch(() => setElsewhere([]));
  }, [denied]);

  async function openOrganisation(tenantId: string) {
    setSwitching(tenantId);
    setError('');
    try {
      await send('/api/v1/auth/switch-organisation', 'POST', { tenant_id: tenantId });
      router.push('/');
      router.refresh();
    } catch (caught) {
      setError(caught instanceof ApiError ? caught.message : 'Could not reach the server.');
      setSwitching(null);
    }
  }

  /**
   * Arriving here usually means the fifteen-minute access cookie ran out during a page load, not
   * that the session is over. The refresh cookie is scoped to /api/v1/auth, so only a request
   * from here can rotate it. Try that first, and go back where they were if it works.
   *
   * Not after a denial: the session is fine there, and refreshing would send them straight back
   * to the page that refused them, in a loop.
   */
  useEffect(() => {
    if (denied) return;
    let cancelled = false;
    void (async () => {
      try {
        await send('/api/v1/auth/refresh', 'POST');
        if (!cancelled) {
          router.replace(next);
          router.refresh();
        }
      } catch {
        if (!cancelled) setRestoring(false);
      }
    })();
    return () => {
      cancelled = true;
    };
    // Once, on arrival.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  /**
   * Asks for a reset link.
   *
   * The message afterwards is the same whatever happened, because the endpoint behaves the same
   * way whatever happened — it will not say whether an address has an account, and a screen that
   * drew a different sentence for the two cases would hand back exactly what the endpoint is
   * refusing to give. See `AuthController.forgotPassword`.
   *
   * So a mistyped address looks identical to a mail delay. That is the cost, and the sentence is
   * written to be honest about it rather than promising an email that may not be coming.
   */
  async function requestReset() {
    const trimmed = email.trim();
    if (!trimmed.includes('@')) {
      setError('Enter your email address first.');
      return;
    }

    setSendingReset(true);
    setError('');
    try {
      await send('/api/v1/auth/forgot-password', 'POST', { email: trimmed });
    } catch {
      // Deliberately ignored. A failure here is either the address being rejected as malformed
      // or the service being unreachable, and distinguishing them on screen is the leak.
    }
    // Frozen at the moment of sending, so the confirmation does not change as the field is edited.
    setForgotSent(trimmed);
    setSendingReset(false);
  }

  async function submit() {
    const trimmed = email.trim();
    // Validated here for the immediate message, and again on the server, which is the
    // only place that decides whether these credentials are real.
    if (!trimmed || !password) {
      setError('Enter your email and password.');
      return;
    }
    if (!trimmed.includes('@')) {
      setError('That does not look like an email address.');
      return;
    }

    setBusy(true);
    setError('');
    try {
      await send('/api/v1/auth/login', 'POST', { email: trimmed, password });
      router.push(next);
      router.refresh();
    } catch (caught) {
      setError(caught instanceof ApiError ? caught.message : 'Could not reach the server.');
      setBusy(false);
    }
  }

  return (
    <div
      style={{
        minHeight: '100vh',
        display: 'flex',
        alignItems: 'center',
        justifyContent: 'center',
        padding: 'var(--space-8)',
      }}
    >
      <Blueprint style={{ width: 400, maxWidth: '100%', padding: 'var(--space-8)' }}>
        <div className="kicker">MTMS · Flow One</div>
        <h2 style={{ margin: '0 0 var(--space-2)' }}>Sign in</h2>
        <div className="lede" style={{ marginBottom: 'var(--space-6)' }}>
          Organization Management System
        </div>

        {restoring ? (
          <div role="status" style={{ fontSize: 13, color: 'var(--color-neutral-700)' }}>
            Restoring your session…
          </div>
        ) : (
        <>

        <form
          onSubmit={(event) => {
            event.preventDefault();
            void submit();
          }}
          style={{ display: 'flex', flexDirection: 'column', gap: 'var(--space-4)' }}
        >
          <label
            style={{
              display: 'flex',
              flexDirection: 'column',
              gap: 'var(--space-1)',
              fontSize: 13,
              color: 'var(--color-neutral-700)',
            }}
          >
            Work email
            <input
              className="input"
              type="email"
              value={email}
              onChange={(event) => setEmail(event.target.value)}
              placeholder="name@mail.com"
              autoComplete="username"
            />
          </label>

          <label
            style={{
              display: 'flex',
              flexDirection: 'column',
              gap: 'var(--space-1)',
              fontSize: 13,
              color: 'var(--color-neutral-700)',
            }}
          >
            Password
            <input
              className="input"
              type="password"
              value={password}
              onChange={(event) => setPassword(event.target.value)}
              placeholder="••••••••"
              autoComplete="current-password"
            />
          </label>

          {error ? (
            <div className="error-note" role="alert">
              {error}
            </div>
          ) : null}

          <button type="submit" className="btn btn-primary btn-block" disabled={busy}>
            {busy ? 'Signing in…' : 'Sign in'}
          </button>
        </form>

        {denied && elsewhere.length > 0 ? (
          <div
            style={{
              marginTop: 'var(--space-4)',
              display: 'flex',
              flexDirection: 'column',
              gap: 'var(--space-2)',
            }}
          >
            <div className="kicker">Your other organisations</div>
            {elsewhere.map((organisation) => (
              <button
                key={organisation.id}
                type="button"
                className="btn btn-secondary btn-block"
                disabled={switching !== null}
                onClick={() => void openOrganisation(organisation.id)}
              >
                {switching === organisation.id ? 'Opening…' : `Open ${organisation.name}`}
              </button>
            ))}
          </div>
        ) : null}

        <div style={{ marginTop: 'var(--space-4)', fontSize: 12 }}>
          {!forgot ? (
            <button
              type="button"
              onClick={() => setForgot(true)}
              style={{
                border: 0,
                background: 'transparent',
                padding: 0,
                cursor: 'pointer',
                fontSize: 12,
                color: 'var(--color-neutral-700)',
                textDecoration: 'underline',
              }}
            >
              Forgotten your password?
            </button>
          ) : forgotSent ? (
            <div
              style={{ color: 'var(--color-neutral-700)', textWrap: 'pretty' }}
              role="status"
            >
              If <span className="mono">{forgotSent}</span> has an account, a reset link is on
              its way. It works once and expires in seven days.
              <div style={{ marginTop: 'var(--space-2)', color: 'var(--color-neutral-600)' }}>
                Nothing arrives if the address was mistyped, and this message looks the same
                either way — check it, and ask an administrator if you are stuck.
              </div>
              <div style={{ display: 'flex', gap: 'var(--space-2)', marginTop: 'var(--space-2)' }}>
                <button
                  type="button"
                  className="btn btn-secondary"
                  style={{ fontSize: 12 }}
                  onClick={() => setForgotSent(null)}
                >
                  Use a different address
                </button>
                <button
                  type="button"
                  className="btn btn-secondary"
                  style={{ fontSize: 12 }}
                  onClick={() => {
                    setForgot(false);
                    setForgotSent(null);
                  }}
                >
                  Close
                </button>
              </div>
            </div>
          ) : (
            <div style={{ textWrap: 'pretty', color: 'var(--color-neutral-700)' }}>
              Enter your work email above, then send yourself a link to choose a new password.
              <div style={{ display: 'flex', gap: 'var(--space-2)', marginTop: 'var(--space-2)' }}>
                <button
                  type="button"
                  className="btn btn-secondary"
                  style={{ fontSize: 12 }}
                  disabled={sendingReset}
                  onClick={() => void requestReset()}
                >
                  {sendingReset ? 'Sending…' : 'Send a reset link'}
                </button>
                <button
                  type="button"
                  className="btn btn-secondary"
                  style={{ fontSize: 12 }}
                  onClick={() => setForgot(false)}
                >
                  Cancel
                </button>
              </div>
            </div>
          )}
        </div>

        <div
          style={{
            marginTop: 'var(--space-6)',
            paddingTop: 'var(--space-4)',
            borderTop: '1px solid var(--color-divider)',
            fontSize: 12,
            color: 'var(--color-neutral-600)',
            textWrap: 'pretty',
          }}
        >
          Email and password only — no SSO in this release. Accounts are created by invitation from a
          project admin; there is no self sign-up.
        </div>
        </>
        )}
      </Blueprint>
    </div>
  );
}

export default function LoginPage() {
  return (
    <Suspense fallback={null}>
      <SignInCard />
    </Suspense>
  );
}
