import { encodePath, query, Session, type HubConnection, type HubOptions } from './connection';
import { errorFrom, HubError } from './errors';
import { listen, type ListenOptions } from './events';
import type {
  AppRecord, AppRelay, AppSummary, FileDownload, FileInfo, FileVersion, HubEvent, LibraryEntry, LibraryItem, LibraryRead,
  LibraryTicket, RecordChange, RecordsPage, RecordsResult, RelayRequest, RelayResponse,
} from './types';

/** `"3"` → 3 (from an ETag or X-Hub-Rev). */
const revOf = (res: Response): number => {
  const h = res.headers.get('x-hub-rev') ?? res.headers.get('etag') ?? '';
  const n = Number(h.replace(/^W\//, '').replace(/"/g, ''));
  return Number.isFinite(n) ? n : 0;
};

const bytesOf = async (res: Response) => new Uint8Array(await res.arrayBuffer());

/** `If-Match` / `If-None-Match` values: a rev, or `*`. */
const tag = (v: number | '*') => (v === '*' ? '*' : `"${v}"`);

/** Body and content type for an upload: bytes go as octet-stream, text as JSON or plain text. */
function upload(body: Uint8Array | string, contentType?: string): { body: BodyInit; type: string } {
  if (typeof body === 'string') return { body, type: contentType ?? 'application/json; charset=utf-8' };
  return { body: body as unknown as BodyInit, type: 'application/octet-stream' };
}

export interface PutOptions {
  /** Only write if the current rev is this one (`*`: if the file exists). Recommended for updates. */
  ifMatch?: number | '*';
  /** `*`: only write if the file does not exist yet. */
  ifNoneMatch?: '*';
  /** For text bodies (default JSON). Bytes always go as `application/octet-stream`. */
  contentType?: string;
}

/** Files with versions (spec/APPS.md §4). */
export class Files {
  constructor(private readonly s: Session) {}

  list(): Promise<FileInfo[]> {
    return this.s.json('/files');
  }

  /** The file, or null if it doesn't exist. With `ifNoneMatch` = the rev you have, `notModified` if it's still current. */
  async get(name: string, opts: { ifNoneMatch?: number } = {}): Promise<FileDownload | null> {
    const headers: Record<string, string> = {};
    if (opts.ifNoneMatch != null) headers['If-None-Match'] = tag(opts.ifNoneMatch);
    const res = await this.s.send(`/files/${encodeURIComponent(name)}`, { headers }, [304, 404]);
    if (res.status === 404) return null;
    if (res.status === 304) return { rev: opts.ifNoneMatch ?? revOf(res), notModified: true, bytes: null, contentType: null };
    return { rev: revOf(res), notModified: false, bytes: await bytesOf(res), contentType: res.headers.get('content-type') };
  }

  /** Uploads the whole file. A precondition that fails throws `conflict` with `current` (the file on the Hub, or null). */
  async put(name: string, body: Uint8Array | string, opts: PutOptions = {}): Promise<FileInfo> {
    const u = upload(body, opts.contentType);
    const headers: Record<string, string> = { 'Content-Type': u.type };
    if (opts.ifMatch != null) headers['If-Match'] = tag(opts.ifMatch);
    if (opts.ifNoneMatch) headers['If-None-Match'] = '*';
    const res = await this.s.send(`/files/${encodeURIComponent(name)}`, { method: 'PUT', headers, body: u.body });
    return (await res.json()) as FileInfo;
  }

  /** Deletes the file and all its versions. A missing file is not an error. */
  async delete(name: string, opts: { ifMatch?: number } = {}): Promise<void> {
    const headers: Record<string, string> = {};
    if (opts.ifMatch != null) headers['If-Match'] = tag(opts.ifMatch);
    await this.s.send(`/files/${encodeURIComponent(name)}`, { method: 'DELETE', headers }, [404]);
  }

  versions(name: string): Promise<FileVersion[]> {
    return this.s.json(`/files/${encodeURIComponent(name)}/versions`);
  }

  async version(name: string, rev: number): Promise<Uint8Array> {
    return bytesOf(await this.s.send(`/files/${encodeURIComponent(name)}/versions/${rev}`));
  }
}

/** Records (spec/APPS.md §5). For a full sync engine, see RecordSync. */
export class Records {
  constructor(private readonly s: Session) {}

  /** Changes after `since` (0: everything), up to `limit` per page. */
  pull(since: number, limit = 1000): Promise<RecordsPage> {
    return this.s.json(`/records${query({ since, limit })}`);
  }

  /** Sends changes; stale `baseRev`s come back as conflicts (unless `force`). */
  push(changes: RecordChange[], force = false): Promise<RecordsResult> {
    return this.s.postJson('/records', { changes, force });
  }
}

/** A byte range: `[start, end]` (end included; omit it for "until the end"), or `{ suffix: n }` for the last n bytes. */
export type ByteRange = [number, number?] | { suffix: number };

const rangeHeader = (r: ByteRange) => ('suffix' in r ? `bytes=-${r.suffix}` : `bytes=${r[0]}-${r[1] ?? ''}`);

/** The library: large files read in parts (spec/APPS.md §12). */
export class Library {
  constructor(private readonly s: Session) {}

  list(prefix?: string): Promise<LibraryItem[]> {
    return this.s.json(`/library${query({ prefix })}`);
  }

  /** The address of a file, for readers that fetch by themselves (PDF.js): send `Authorization: Bearer <token>`. */
  url(path: string): string {
    return this.s.url(`/library/${encodePath(path)}`);
  }

  /** Reads all, a part (`range`), or nothing new (`ifNoneMatch` = the rev you have → 304). `head` skips the body. */
  async read(path: string, opts: { range?: ByteRange; ifNoneMatch?: number; head?: boolean } = {}): Promise<LibraryRead> {
    const headers: Record<string, string> = {};
    if (opts.range) headers.Range = rangeHeader(opts.range);
    if (opts.ifNoneMatch != null) headers['If-None-Match'] = tag(opts.ifNoneMatch);
    const res = await this.s.send(`/library/${encodePath(path)}`, { method: opts.head ? 'HEAD' : 'GET', headers }, [304]);
    const cr = res.headers.get('content-range')?.match(/^bytes (\d+)-(\d+)\/(\d+|\*)$/);
    const length = res.headers.get('content-length');
    return {
      status: res.status,
      rev: revOf(res),
      contentType: res.headers.get('content-type'),
      total: cr ? (cr[3] === '*' ? null : Number(cr[3])) : res.status === 200 && length != null ? Number(length) : null,
      range: cr ? [Number(cr[1]), Number(cr[2])] : null,
      bytes: res.status === 304 || opts.head ? null : await bytesOf(res),
    };
  }

  /** Uploads or replaces (no versions). Same preconditions as files; `contentType` is guessed from the extension if not given. */
  async put(path: string, bytes: Uint8Array, opts: Omit<PutOptions, 'contentType'> & { contentType?: string } = {}): Promise<LibraryItem> {
    const headers: Record<string, string> = { 'Content-Type': 'application/octet-stream' };
    if (opts.contentType) headers['X-Hub-Content-Type'] = opts.contentType;
    if (opts.ifMatch != null) headers['If-Match'] = tag(opts.ifMatch);
    if (opts.ifNoneMatch) headers['If-None-Match'] = '*';
    return (await this.s.send(`/library/${encodePath(path)}`, { method: 'PUT', headers, body: bytes as unknown as BodyInit })).json();
  }

  /** Deletes a file, or a folder with `recursive`. A missing path is not an error. */
  async delete(path: string, opts: { recursive?: boolean; ifMatch?: number } = {}): Promise<void> {
    const headers: Record<string, string> = {};
    if (opts.ifMatch != null) headers['If-Match'] = tag(opts.ifMatch);
    await this.s.send(`/library/${encodePath(path)}${query({ recursive: opts.recursive ? 1 : undefined })}`, { method: 'DELETE', headers }, [404]);
  }

  /** Moves or renames a file or a folder; `exists` if something is in the way and not `overwrite`. */
  move(from: string, to: string, overwrite = false): Promise<LibraryItem[]> {
    return this.s.postJson('/library-move', { from, to, overwrite });
  }

  /** The files inside an EPUB, CBZ or ZIP. */
  entries(path: string): Promise<LibraryEntry[]> {
    return this.s.json(`/library-zip/${encodePath(path)}`);
  }

  /** One file inside an EPUB, CBZ or ZIP. */
  async entry(path: string, entry: string): Promise<{ bytes: Uint8Array; contentType: string | null }> {
    const res = await this.s.send(`/library-zip/${encodePath(path)}${query({ entry })}`);
    return { bytes: await bytesOf(res), contentType: res.headers.get('content-type') };
  }

  /** A signed link to read one file without the token (1 minute to 24 hours; 6 hours by default). */
  async ticket(path: string, ttlMinutes?: number): Promise<LibraryTicket> {
    const t = await this.s.postJson<LibraryTicket>('/library-ticket', ttlMinutes == null ? { path } : { path, ttlMinutes });
    return { url: `${this.s.connection.baseUrl}${t.url}`, expiresAt: t.expiresAt };
  }
}

/** Relays: the Hub queries an internet service for the app, once the user approves it (spec/APPS.md §11). */
export class Relays {
  constructor(private readonly s: Session) {}

  /** Asks for a relay (send it on every start: if nothing changed, it stays as it was). */
  request(r: RelayRequest): Promise<AppRelay> {
    return this.s.postJson('/relays', r);
  }

  list(): Promise<AppRelay[]> {
    return this.s.json('/relays');
  }

  /**
   * `GET` or `POST` `path` (from `/`) on the service of relay `id`. The service's own errors (4xx, 5xx)
   * come back as a response; the Hub's (not approved, paused, unreachable…) are thrown.
   */
  async call(id: string, method: 'GET' | 'POST', path: string, opts: { query?: Record<string, string>; body?: unknown } = {}): Promise<RelayResponse> {
    const p = `/relay/${encodeURIComponent(id)}/${path.replace(/^\/+/, '')}${query(opts.query ?? {})}`;
    const init = method === 'POST'
      ? { method, headers: { 'Content-Type': 'application/json' }, body: opts.body === undefined ? '' : JSON.stringify(opts.body) }
      : { method };
    const res = await this.s.raw(p, init);
    const upstream = res.headers.get('x-upstream-status');
    // Without X-Upstream-Status, the answer is the Hub's (an error about the relay itself).
    if (upstream == null && !res.ok) {
      let body: unknown = null;
      try {
        body = await res.json();
      } catch {
        /* not JSON */
      }
      throw errorFrom(res.status, body, res.headers.get('retry-after'));
    }
    // The Hub never passes on a service's 403, 429 or 503: it pauses the relay and answers 503 with Retry-After.
    if (res.status === 503 && res.headers.get('retry-after') != null) {
      throw errorFrom(503, await res.json().catch(() => null), res.headers.get('retry-after'));
    }
    const cache = res.headers.get('x-relay-cache');
    return {
      status: upstream != null ? Number(upstream) : res.status,
      cache: cache === 'hit' || cache === 'miss' ? cache : null,
      contentType: res.headers.get('content-type'),
      bytes: await bytesOf(res),
    };
  }
}

/** The file the Hub shows in Actividad (spec/APPS.md §13). */
export const ACTIVITY_FILE = 'activity.json';

/** The app's weekly summary in the Hub's Actividad section. */
export class Activity {
  constructor(private readonly files: Files) {}

  /**
   * Uploads `activity.json` only if `text` differs from `lastSent` (what the last call returned).
   * Store the returned `sent` and pass it next time. Upload failures are thrown: the app decides
   * whether to ignore them (the next change will try again).
   */
  async publish(text: string, lastSent: string | null = null): Promise<{ uploaded: boolean; sent: string }> {
    if (text === lastSent) return { uploaded: false, sent: text };
    await this.files.put(ACTIVITY_FILE, text, { contentType: 'application/json; charset=utf-8' });
    return { uploaded: true, sent: text };
  }
}

/** The app API of one connection (spec/APPS.md §3–§13). */
export class HubClient {
  readonly session: Session;
  readonly files: Files;
  readonly records: Records;
  readonly library: Library;
  readonly relays: Relays;
  readonly activity: Activity;

  constructor(readonly connection: HubConnection, options: HubOptions = {}) {
    this.session = new Session(connection, options);
    this.files = new Files(this.session);
    this.records = new Records(this.session);
    this.library = new Library(this.session);
    this.relays = new Relays(this.session);
    this.activity = new Activity(this.files);
  }

  /** The app's space: limits, usage and devices. Also a cheap "is the connection still good?". */
  async me(): Promise<AppSummary> {
    const app = await this.session.json<AppSummary>('');
    return { ...app, protocol: typeof app.protocol === 'number' ? app.protocol : 0 };
  }

  /**
   * Listens to the live channel (spec/APPS.md §6) until `signal` aborts: reconnects with backoff, and
   * calls `onOpen` after each (re)connection, when the app should pull once (events are not replayed).
   * Throws `revoked` (and stops) if the Hub stops accepting the token.
   */
  events(onEvent: (e: HubEvent) => void, options: ListenOptions = {}): Promise<void> {
    return listen(this.session, onEvent, options);
  }
}

export type { AppRecord };
export { HubError };
