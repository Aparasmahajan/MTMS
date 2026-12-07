'use client';

import { Suspense, useState } from 'react';
import { useRouter, useSearchParams } from 'next/navigation';
import { ApiError, send } from '@/lib/client/api';
import { Blueprint } from '@/components/primitives';

/**
 * Invitation acceptance.
 *
 * Somebody new sets their password here. Somebody who already has an account — one per email,
 * across organisations — is joining another organisation, and enters the password they already
 * use: the link never replaces an existing password, because it passed through an
 * administrator's hands. The service says which case it is if the wrong form is used.
 */
function AcceptCard() {
  const router = useRouter();
  const token = useSearchParams().get('token') ?? '';

  const [password, setPassword] = useState('');
  const [confirm, setConfirm] = useState('');
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  const [existing, setExisting] = useState(false);

  async function submit() {
    if (!token) {
      setError('That link is missing its token. Ask for a new one.');
      return;
    }
    // The service's rule — AuthenticationService.acceptInvitation. This said 8, so a nine-character
    // password passed here and was then refused with a different number.
    if (!existing && password.length < 10) {
      setError('Use at least 10 characters.');
      return;
    }
    if (!existing && password !== confirm) {
      setError('Those two passwords do not match.');
      return;
    }
    if (existing && !password) {
      setError('Enter the password you already use.');
      return;
    }

    setBusy(true);
    setError('');
    try {
      await send('/api/v1/auth/accept-invite', 'POST', { token, password });
      router.push('/');
      router.refresh();
    } catch (caught) {
      const message = caught instanceof ApiError ? caught.message : 'Could not reach the server.';
      // The account already has a password: switch to asking for it, and keep the explanation.
      if (!existing && message.includes('already have an account')) {
        setExisting(true);
        setPassword('');
        setConfirm('');
      }
      setError(message);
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
        <div className="kicker">Invitation</div>
        <h2 style={{ margin: '0 0 var(--space-2)' }}>
          {existing ? 'Join with your account' : 'Set your password'}
        </h2>
        <div className="lede" style={{ marginBottom: 'var(--space-6)' }}>
          {existing
            ? 'You already have an account with this email address. Enter the password you use now to join — it stays the same everywhere.'
            : 'This link works once and expires after seven days. Choose a password — at least 10 characters — to finish setting up your account, or to replace a password you have forgotten.'}
        </div>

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
            {existing ? 'Your password' : 'New password'}
            <input
              className="input"
              type="password"
              value={password}
              onChange={(event) => setPassword(event.target.value)}
              autoComplete={existing ? 'current-password' : 'new-password'}
            />
          </label>
          {existing ? null : (
          <label
            style={{
              display: 'flex',
              flexDirection: 'column',
              gap: 'var(--space-1)',
              fontSize: 13,
              color: 'var(--color-neutral-700)',
            }}
          >
            Confirm password
            <input
              className="input"
              type="password"
              value={confirm}
              onChange={(event) => setConfirm(event.target.value)}
              autoComplete="new-password"
            />
          </label>
          )}

          {error ? (
            <div className="error-note" role="alert">
              {error}
            </div>
          ) : null}

          <button type="submit" className="btn btn-primary btn-block" disabled={busy}>
            {busy ? 'Signing in…' : existing ? 'Join and sign in' : 'Set password and sign in'}
          </button>
          <button
            type="button"
            className="btn btn-block"
            onClick={() => {
              setExisting((value) => !value);
              setError('');
              setPassword('');
              setConfirm('');
            }}
          >
            {existing ? 'I am new here — set a password' : 'I already have an account'}
          </button>
        </form>
      </Blueprint>
    </div>
  );
}

export default function AcceptInvitePage() {
  return (
    <Suspense fallback={null}>
      <AcceptCard />
    </Suspense>
  );
}
