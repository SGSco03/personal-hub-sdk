// The Hub's JSON, as in spec/APPS.md. Unknown fields may appear at any time: the SDK ignores them.

/** The app as the Hub sees it (`GET /me`, and `app` when pairing). */
export interface AppSummary {
  id: string;
  name: string;
  createdAt: number;
  quotaBytes: number;
  maxFileBytes: number;
  maxVersions: number;
  usedBytes: number;
  fileCount: number;
  recordCount: number;
  clients: AppClientInfo[];
  libraryQuotaBytes: number;
  libraryUsedBytes: number;
  libraryCount: number;
  /** The app protocol the Hub speaks (Hub 2.21+; 0 for older Hubs). Above `PROTOCOL`: update the SDK. */
  protocol: number;
}

export interface AppClientInfo {
  id: string;
  name: string;
  createdAt: number;
  lastSeenAt: number;
  listening: boolean;
  /** This device. */
  current: boolean;
}

/** A file (§4). */
export interface FileInfo {
  name: string;
  rev: number;
  size: number;
  sha256: string;
  updatedAt: number;
  updatedBy: string;
  versions: number;
}

export interface FileVersion {
  rev: number;
  size: number;
  sha256: string;
  updatedAt: number;
  updatedBy: string;
}

/** A downloaded file: its bytes, or `notModified` when the rev given with `ifNoneMatch` is current. */
export interface FileDownload {
  rev: number;
  notModified: boolean;
  /** null when `notModified`. */
  bytes: Uint8Array | null;
  contentType: string | null;
}

/** A record as the Hub sends it (§5): `rev` only goes up; `data` is null when deleted. */
export interface AppRecord {
  collection: string;
  id: string;
  rev: number;
  data: Record<string, unknown> | null;
  deleted: boolean;
  updatedAt: number;
}

export interface RecordsPage {
  cursor: number;
  /** A complete copy: anything not in it (and not changed locally) is gone from the Hub. */
  full: boolean;
  more: boolean;
  records: AppRecord[];
}

/** A change to send (§5.2). `baseRev`: the rev it was based on (0 = new); null skips the check. */
export interface RecordChange {
  collection: string;
  id: string;
  baseRev?: number | null;
  data?: Record<string, unknown> | null;
  deleted?: boolean;
}

export interface RecordRef {
  collection: string;
  id: string;
  rev: number;
}

export interface RecordsResult {
  applied: RecordRef[];
  /** What the Hub has for each change whose `baseRev` was stale. */
  conflicts: AppRecord[];
}

/** A library file (§12). */
export interface LibraryItem {
  path: string;
  size: number;
  sha256: string;
  contentType: string;
  rev: number;
  createdAt: number;
  updatedAt: number;
  updatedBy: string;
}

/** A file inside an EPUB, CBZ or ZIP of the library. */
export interface LibraryEntry {
  name: string;
  size: number;
  compressedSize: number;
  contentType: string;
}

/** Part (or all) of a library file. */
export interface LibraryRead {
  /** 200 (whole), 206 (a range) or 304 (`ifNoneMatch` is current). */
  status: number;
  rev: number;
  contentType: string | null;
  /** Total size of the file, when the Hub says (from `Content-Range` or `Content-Length`). */
  total: number | null;
  /** `[first, last]` byte of this part, for a 206. */
  range: [number, number] | null;
  /** null on 304 or HEAD. */
  bytes: Uint8Array | null;
}

/** A signed link to read one library file without the token, until `expiresAt` (§12.7). */
export interface LibraryTicket {
  /** Absolute: the Hub's address plus the signed path. */
  url: string;
  expiresAt: number;
}

/** A route a relay may call: GET or POST, with `{name}` for a whole variable segment (§11). */
export interface RelayRoute {
  method: 'GET' | 'POST';
  path: string;
}

/** What the app asks for (§11.1). Send it every time the app starts: if nothing changed, nothing happens. */
export interface RelayRequest {
  id: string;
  baseUrl: string;
  routes: RelayRoute[];
  reason?: string;
  minIntervalMs?: number;
  cacheSeconds?: number;
}

export type RelayStatus = 'pending' | 'approved' | 'denied';

export interface AppRelay {
  appId: string;
  id: string;
  baseUrl: string;
  routes: RelayRoute[];
  reason?: string | null;
  minIntervalMs: number;
  cacheSeconds: number;
  status: RelayStatus;
  requestedAt: number;
  decidedAt?: number | null;
  lastUsedAt?: number | null;
  calls: number;
}

/** The answer of a service through a relay (§11.2). */
export interface RelayResponse {
  /** The service's status. */
  status: number;
  /** `hit`: from the Hub's cache; `miss`: it went out. */
  cache: 'hit' | 'miss' | null;
  contentType: string | null;
  bytes: Uint8Array;
}

/** An event of the live channel (§6). */
export interface HubEvent {
  id: number;
  type: string;
  atMs: number;
  /** `file:<name>`, `records`, `library:<path>`. */
  key?: string;
  /** New rev, `deleted`, or the records cursor. */
  body?: string;
}
