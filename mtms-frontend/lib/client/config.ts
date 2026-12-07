/**
 * Where the API lives.
 *
 * This repository is the UI only. Every `/api/v1/...` path is served by the Spring Boot
 * service in `mtms-backend`, which is a separate program on a separate port and, in any
 * real deployment, a separate host.
 *
 * Two values, because a Next.js app fetches from two places:
 *
 * - {@link API_BASE_URL} is used by the browser. It must be an address the *user's*
 *   machine can reach, and it is inlined at build time — `NEXT_PUBLIC_` is not a naming
 *   convention, it is what makes the value exist in the bundle at all.
 * - {@link SERVER_API_BASE_URL} is used by server components. Inside a container network
 *   the service is often reachable at a name the browser cannot resolve (`http://api:6011`),
 *   so it is configured separately and falls back to the public one.
 *
 * The browser default is empty: every path is relative and goes through this server's
 * `/api` rewrite, so the API never has to be reachable from outside and CORS never applies.
 * Set `NEXT_PUBLIC_API_BASE_URL` only to make the browser call a different host directly.
 */

export const API_BASE_URL = process.env.NEXT_PUBLIC_API_BASE_URL ?? '';

/**
 * Where server components reach the API. Never relative, even when {@link API_BASE_URL} is.
 *
 * An empty base is the right answer for the browser: every call is same-origin, so the
 * Next.js rewrite in `next.config.mjs` proxies it and CORS never applies. Node has no
 * notion of "the current page", so a server component needs a real address. The default is
 * the API on this machine, the same hop the rewrite uses.
 */
export const SERVER_API_BASE_URL =
  process.env.API_BASE_URL || API_BASE_URL || 'http://127.0.0.1:6011';

/** Joins the base to an API path without producing a double slash. */
export function apiUrl(path: string, base: string = API_BASE_URL): string {
  if (!base) return path;
  return `${base.replace(/\/+$/, '')}${path.startsWith('/') ? path : `/${path}`}`;
}
