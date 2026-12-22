/** The pieces of a `hub://app?u=…&c=…&f=…` link (Hub → Apps → Conectar una app), spec/APPS.md §2.1. */
export interface HubLink {
  /** `https://<tailscale-ip>:<port>`, without a trailing slash. */
  baseUrl: string;
  /** One-time pairing code. */
  code: string;
  /** SHA-256 of the Hub CA's DER bytes: 64 lower-case hex characters, no colons. */
  fingerprint: string;
}

/** Reads a pairing link; null if it isn't one (wrong scheme, not https, bad fingerprint, no code). */
export function parseHubLink(text: string): HubLink | null {
  const t = text.trim();
  if (!/^hub:\/\/app\?/i.test(t)) return null;
  const q = new URLSearchParams(t.slice(t.indexOf('?') + 1));
  const code = q.get('c')?.replace(/\s/g, '');
  const fingerprint = q.get('f')?.replace(/[:\s]/g, '').toLowerCase();
  if (!code || !fingerprint || !/^[0-9a-f]{64}$/.test(fingerprint)) return null;
  let url: URL;
  try {
    url = new URL(q.get('u') ?? '');
  } catch {
    return null;
  }
  if (url.protocol !== 'https:') return null;
  return { baseUrl: url.origin, code, fingerprint };
}

/** The same name as in Kotlin: `HubLink.parse(text)`. */
export const HubLink = { parse: parseHubLink };
