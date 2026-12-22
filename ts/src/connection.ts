import { errorFrom, HubError } from './errors';

/** What the app stores after pairing (serializable as is). */
export interface HubConnection {
  /** `https://<tailscale-ip>:<port>`. */
  baseUrl: string;
  /** This device's token for `/api/v1/apps/me/…`. Keep it private. */
  token: string;
  /** SHA-256 of the Hub CA (lower-case hex). */
  fingerprint: string;
  /** The Hub's CA, PEM. A browser can't pin it, but the app can show it or compare it later. */
  caPem: string;
  appId: string;
  deviceName: string;
  connectedAt: number;
}

/** Who the app is (fixed in its code: every device with the same `appId` shares one space). */
export interface AppIdentity {
  appId: string;
  appName?: string;
}

export interface HubOptions {
  /** `fetch` to use (tests pass a scripted one). Default: the global one. */
  fetch?: typeof fetch;
  /** Called once when the Hub answers 401: the app should mark the connection as lost and stop syncing. */
  onRevoked?: (connection: HubConnection) => void;
}

export const API = '/api/v1';
export const ME = `${API}/apps/me`;

/** Percent-encodes each segment of a library path (§12.9). */
export const encodePath = (p: string) => p.split('/').map(encodeURIComponent).join('/');

/** A query string from the defined values, or ''. */
export function query(params: Record<string, string | number | boolean | null | undefined>): string {
  const q = new URLSearchParams();
  for (const [k, v] of Object.entries(params)) if (v !== undefined && v !== null && v !== false) q.set(k, String(v));
  const s = q.toString();
  return s ? `?${s}` : '';
}

export interface SendInit {
  method?: string;
  headers?: Record<string, string>;
  body?: BodyInit | null;
  signal?: AbortSignal;
}

/** One request to the Hub. Network failures become `unreachable`; nothing else is interpreted here. */
export async function reach(f: typeof fetch, url: string, init: SendInit = {}): Promise<Response> {
  try {
    return await f(url, { ...init, credentials: 'omit', cache: 'no-store', redirect: 'error' });
  } catch (e) {
    if ((e as { name?: string })?.name === 'AbortError') throw e;
    throw new HubError('unreachable', 0, null, `Can't reach the Hub at ${new URL(url).host}`);
  }
}

/** Turns an error answer into a HubError (reading the Hub's JSON body if there is one). */
export async function failure(res: Response): Promise<HubError> {
  let body: unknown = null;
  try {
    body = await res.json();
  } catch {
    /* not JSON */
  }
  return errorFrom(res.status, body, res.headers.get('retry-after'));
}

/** The `/api/v1/apps/me` API of one connection: adds the token and handles 401. */
export class Session {
  readonly fetch: typeof fetch;

  constructor(
    readonly connection: HubConnection,
    private readonly options: HubOptions = {},
  ) {
    this.fetch = options.fetch ?? globalThis.fetch.bind(globalThis);
  }

  url(path: string): string {
    return `${this.connection.baseUrl}${ME}${path}`;
  }

  /** Sends to `/api/v1/apps/me<path>`. Throws on 401 (after calling `onRevoked`); returns any other answer. */
  async raw(path: string, init: SendInit = {}): Promise<Response> {
    const res = await reach(this.fetch, this.url(path), {
      ...init,
      headers: { ...init.headers, Authorization: `Bearer ${this.connection.token}` },
    });
    if (res.status === 401) {
      this.options.onRevoked?.(this.connection);
      throw await failure(res);
    }
    return res;
  }

  /** Like [raw], but any status other than 2xx (and the ones in `ok`) is thrown as a HubError. */
  async send(path: string, init: SendInit = {}, ok: number[] = []): Promise<Response> {
    const res = await this.raw(path, init);
    if (!res.ok && !ok.includes(res.status)) throw await failure(res);
    return res;
  }

  async json<T>(path: string, init: SendInit = {}): Promise<T> {
    const res = await this.send(path, init);
    return (await res.json()) as T;
  }

  async postJson<T>(path: string, body: unknown): Promise<T> {
    return this.json<T>(path, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) });
  }
}
