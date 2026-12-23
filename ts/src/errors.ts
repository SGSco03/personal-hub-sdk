// Every failure of the SDK is a HubError with a `kind` the app turns into its own text
// (spec/APPS.md §3). Same kinds, and same mapping from the Hub's answers, as the Kotlin client.

export type HubErrorKind =
  /** The app has no connection stored (never paired, or disconnected). */
  | 'notConnected'
  /** The Hub can't be reached: Tailscale off, the Hub stopped, or (in a browser) the CA isn't trusted. */
  | 'unreachable'
  /** The server's CA doesn't match the pairing link: not your Hub, or the link is old. */
  | 'notYourHub'
  /** 401: the token was revoked or expired, or the app was deleted in the Hub. Pair again. */
  | 'revoked'
  | 'noCode'
  | 'badCode'
  | 'badRequest'
  | 'notFound'
  /** 412 (or 409 on a restore): someone else changed it first. `current` has what the Hub has now. */
  | 'conflict'
  /** 409 on a library move: something is already at the destination. */
  | 'exists'
  | 'tooLarge'
  | 'quota'
  | 'noSpace'
  | 'libraryDisabled'
  /** 503 from a relay: the service refused queries; wait `retryAfterSec`. */
  | 'paused'
  /** 502 from a relay: the Hub couldn't reach the service, or its answer was too large. */
  | 'upstream'
  | 'relayUnknown'
  | 'relayPending'
  | 'relayDenied'
  | 'routeNotAllowed'
  | 'relayBlocked'
  | 'server'
  | 'other';

export class HubError extends Error {
  override readonly name = 'HubError';

  constructor(
    readonly kind: HubErrorKind,
    /** HTTP status (0 if there was no answer). */
    readonly status = 0,
    /** The Hub's machine code (`quota`, `conflict`…), if it sent one. */
    readonly code: string | null = null,
    /** The Hub's message (in English since Hub 2.22) or a description of what failed. */
    message: string = kind,
    /** On `conflict`: what the Hub has now (file info, library item), or null if it doesn't exist. */
    readonly current: unknown = undefined,
    /** On `paused`: seconds to wait before asking again. */
    readonly retryAfterSec: number | null = null,
  ) {
    super(message);
  }
}

const BY_CODE: Record<string, HubErrorKind> = {
  no_code: 'noCode',
  bad_code: 'badCode',
  bad_request: 'badRequest',
  bad_json: 'badRequest',
  library_disabled: 'libraryDisabled',
  not_found: 'notFound',
  exists: 'exists',
  conflict: 'conflict',
  too_large: 'tooLarge',
  quota: 'quota',
  no_space: 'noSpace',
  upstream_paused: 'paused',
  upstream_unreachable: 'upstream',
  upstream_too_large: 'upstream',
  relay_unknown: 'relayUnknown',
  relay_pending: 'relayPending',
  relay_denied: 'relayDenied',
  route_not_allowed: 'routeNotAllowed',
  relay_private_address: 'relayBlocked',
  unauthorized: 'revoked',
};

/** The kind for an HTTP status and the Hub's `code`. */
export function kindFor(status: number, code: string | null): HubErrorKind {
  if (status === 401) return 'revoked';
  const byCode = code ? BY_CODE[code] : undefined;
  if (byCode) return byCode;
  if (status === 400 || status === 411 || status === 415 || status === 416) return 'badRequest';
  if (status === 404) return 'notFound';
  if (status === 412) return 'conflict';
  if (status === 413) return 'tooLarge';
  if (status === 507) return 'quota';
  if (status >= 500) return 'server';
  return 'other';
}

/** Builds the error from a Hub answer: `{"error": "...", "code": "...", "current": ...}`. */
export function errorFrom(status: number, body: unknown, retryAfter: string | null = null): HubError {
  const o = (body && typeof body === 'object' ? body : {}) as { error?: unknown; code?: unknown; current?: unknown };
  const code = typeof o.code === 'string' ? o.code : null;
  const message = typeof o.error === 'string' ? o.error : `The Hub answered ${status}`;
  const kind = kindFor(status, code);
  const retry = retryAfter != null && /^\d+$/.test(retryAfter.trim()) ? Number(retryAfter.trim()) : null;
  return new HubError(kind, status, code, message, 'current' in o ? o.current : undefined, kind === 'paused' ? retry : null);
}

/** The kind of any error (`other` for anything that isn't a HubError). */
export const kindOf = (e: unknown): HubErrorKind => (e instanceof HubError ? e.kind : 'other');
