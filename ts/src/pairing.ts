import { API, failure, reach, type AppIdentity, type HubConnection, type HubOptions } from './connection';
import { HubError } from './errors';
import type { HubLink } from './link';
import type { AppClientInfo, AppSummary } from './types';

/** SHA-256 over the DER bytes of a PEM certificate, lower-case hex (as in the pairing link). */
export async function pemFingerprint(pem: string): Promise<string> {
  const b64 = pem.replace(/-----(BEGIN|END) CERTIFICATE-----/g, '').replace(/\s+/g, '');
  const der = Uint8Array.from(atob(b64), (c) => c.charCodeAt(0));
  const hash = await crypto.subtle.digest('SHA-256', der);
  return [...new Uint8Array(hash)].map((b) => b.toString(16).padStart(2, '0')).join('');
}

export interface PairResult {
  connection: HubConnection;
  app: AppSummary;
  client: AppClientInfo;
}

/**
 * Pairing (spec/APPS.md §2.2): downloads the Hub's CA, checks it against the link's fingerprint
 * (`notYourHub` if it differs: nothing else is sent), then exchanges the code for a token.
 *
 * In a browser the PC must already trust the Hub's CA, or the first request fails as `unreachable`.
 */
export async function pair(link: HubLink, app: AppIdentity, deviceName: string, options: HubOptions = {}): Promise<PairResult> {
  const f = options.fetch ?? globalThis.fetch.bind(globalThis);
  const caRes = await reach(f, `${link.baseUrl}${API}/tls/ca.crt`);
  if (!caRes.ok) throw await failure(caRes);
  const caPem = await caRes.text();
  let fp: string;
  try {
    fp = await pemFingerprint(caPem);
  } catch {
    throw new HubError('notYourHub', caRes.status, null, "The server didn't send a valid certificate");
  }
  if (fp !== link.fingerprint) {
    throw new HubError('notYourHub', caRes.status, null, "The server's certificate doesn't match the link");
  }
  const res = await reach(f, `${link.baseUrl}${API}/apps/pair`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ code: link.code, appId: app.appId, appName: app.appName ?? '', deviceName }),
  });
  if (!res.ok) throw await failure(res);
  const body = (await res.json()) as { token: string; app: AppSummary; client: AppClientInfo };
  return {
    connection: {
      baseUrl: link.baseUrl, token: body.token, fingerprint: link.fingerprint, caPem,
      appId: app.appId, deviceName, connectedAt: Date.now(),
    },
    app: body.app,
    client: body.client,
  };
}

/** The same name as in Kotlin: `HubPairing.pair(link, app, deviceName)`. */
export const HubPairing = { pair, pemFingerprint };
