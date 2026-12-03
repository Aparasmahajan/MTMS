/**
 * Where this server forwards `/api/*`.
 *
 * **Fixed at build time**, not at run time: Next.js evaluates `rewrites()` during the build
 * and writes the result into `routes-manifest.json`, so setting `API_PROXY_TARGET` on
 * `next start` has no effect. Set it on the build, or leave the default.
 *
 * The default is loopback. The point of the proxy is that the *public* address is never
 * compiled in, only this private hop is, and it is the same on every machine, so one build
 * works on localhost, on an IP and on a domain.
 */
const apiProxyTarget = process.env.API_PROXY_TARGET ?? 'http://127.0.0.1:6011';

/** @type {import('next').NextConfig} */
const nextConfig = {
  reactStrictMode: true,

  /**
   * A self-contained build, the same shape as the backend's JAR.
   *
   * `.next/standalone` gets its own `server.js` and only the `node_modules` actually reached
   * at run time. The server then needs nothing installed but Node itself, so deploying is
   * copying one directory rather than running `npm ci` on a machine that may have no network.
   */
  output: 'standalone',

  /**
   * Serve the API under the web app's own origin.
   *
   * 1. **CORS.** Same origin, so `mtms.cors.allowed-origins` never has to match whatever
   *    address the user typed.
   * 2. **Cookies.** `lib/client/api.ts` sends `credentials: 'include'`, and a cross-origin
   *    cookie needs `SameSite=None; Secure`, which means HTTPS. Same origin needs none of
   *    that, so sign-in works over plain HTTP.
   * 3. **One open port.** Only this server is exposed; the API binds to localhost.
   */
  async rewrites() {
    return [{ source: '/api/:path*', destination: `${apiProxyTarget}/api/:path*` }];
  },
};

export default nextConfig;
