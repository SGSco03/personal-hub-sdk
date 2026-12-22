import type { Records } from './client';
import type { AppRecord, RecordChange } from './types';

// RecordSync: the records sync engine (spec/APPS.md §5, docs/ARCHITECTURE.md §4). The app keeps its
// data and one bookkeeping row per record in its own storage (a RecordStore); the engine pushes what
// changed here, pulls what changed elsewhere and settles conflicts with a MergePolicy.
// Same algorithm, step by step, as the Kotlin client: conformance/cases/sync-*.json check both.

type Data = Record<string, unknown>;

/** Bookkeeping of one record, next to the app's data. */
export interface SyncRow {
  collection: string;
  id: string;
  /** The Hub's revision this device last saw (0: never sent). */
  rev: number;
  /** Changed here and not sent yet. */
  dirty: boolean;
  /** Deleted here (and not sent yet). */
  gone: boolean;
  /** When it last changed here (ms). Tells "changed again while sending" apart, and feeds newest-wins. */
  changedAt: number;
}

/** Where the app keeps its records. Every method may be async (IndexedDB) or not. */
export interface RecordStore {
  /** The collections this app syncs; anything else on the Hub is ignored. */
  readonly collections: readonly string[];
  /** The local data of a record, or null if it doesn't exist here. */
  get(collection: string, id: string): Data | null | Promise<Data | null>;
  /** Every local record of a collection (for the first sync). */
  all(collection: string): { id: string; data: Data }[] | Promise<{ id: string; data: Data }[]>;
  /** Writes what the Hub has (null: delete it here). Must not mark anything dirty. */
  writeRemote(collection: string, id: string, data: Data | null): void | Promise<void>;
  /** Writes the result of a merge here (to be sent); same as writeRemote but for data the engine will push. */
  writeMerged(collection: string, id: string, data: Data): void | Promise<void>;
  row(collection: string, id: string): SyncRow | null | Promise<SyncRow | null>;
  rows(): SyncRow[] | Promise<SyncRow[]>;
  dirtyRows(): SyncRow[] | Promise<SyncRow[]>;
  setRow(row: SyncRow): void | Promise<void>;
  dropRow(collection: string, id: string): void | Promise<void>;
}

/** What to keep when a record changed here and on the Hub. */
export type Resolution = { keep: 'remote' } | { keep: 'local'; data: Data } | { keep: 'delete' };

/** Settles one record changed in two places. `data` null means deleted on that side. */
export interface MergePolicy {
  resolve(
    collection: string,
    local: { data: Data | null; changedAt: number },
    remote: { data: Data | null; updatedAt: number },
  ): Resolution;
}

/**
 * Newest wins: by the record's `field` (a number of ms, `updatedAt` by default) when it has one,
 * otherwise by when it changed here / on the Hub. On a tie the Hub wins.
 */
export function newestWins(field = 'updatedAt'): MergePolicy {
  const stamp = (d: Data | null, fallback: number) => (d && typeof d[field] === 'number' ? (d[field] as number) : fallback);
  return {
    resolve(_c, local, remote) {
      const l = stamp(local.data, local.changedAt);
      const r = stamp(remote.data, remote.updatedAt);
      if (local.data == null) return remote.data == null || l > r ? { keep: 'delete' } : { keep: 'remote' };
      return l > r ? { keep: 'local', data: local.data } : { keep: 'remote' };
    },
  };
}

/** State the app stores between syncs (per Hub). */
export interface SyncState {
  /** The Hub this belongs to (its base URL): another Hub starts with a first sync again. */
  hub: string;
  cursor: number;
  lastSyncAt: number;
}

export interface SyncResult {
  pushed: number;
  pulled: number;
  /** This round was a first sync with this Hub. */
  first: boolean;
}

/**
 * Before the first sync settles records by id: a chance to map local records onto the Hub's when
 * ids differ between devices (for example, the same book added on two devices before syncing). It
 * may rewrite or drop local records; what's left is settled by id.
 */
export type FirstSyncHook = (remote: Map<string, AppRecord>, store: RecordStore) => void | Promise<void>;

export interface RecordSyncOptions {
  merge?: MergePolicy;
  firstSync?: FirstSyncHook;
  clock?: () => number;
  /** Changes per request (the Hub accepts up to 500). */
  batch?: number;
  /** Records per page when pulling. */
  pageSize?: number;
}

const key = (c: string, id: string) => `${c}\u0000${id}`;

/** Marks a record as changed here (call it whenever the app saves one). */
export async function markChanged(store: RecordStore, collection: string, id: string, now = Date.now()): Promise<void> {
  const row = await store.row(collection, id);
  await store.setRow({ collection, id, rev: row?.rev ?? 0, dirty: true, gone: false, changedAt: now });
}

/** Marks a record as deleted here (call it when the app deletes one; keep the row until it's sent). */
export async function markDeleted(store: RecordStore, collection: string, id: string, now = Date.now()): Promise<void> {
  const row = await store.row(collection, id);
  await store.setRow({ collection, id, rev: row?.rev ?? 0, dirty: true, gone: true, changedAt: now });
}

export class RecordSync {
  private readonly merge: MergePolicy;
  private readonly clock: () => number;
  private readonly batch: number;
  private readonly pageSize: number;

  constructor(
    private readonly records: Records,
    private readonly store: RecordStore,
    private readonly options: RecordSyncOptions = {},
  ) {
    this.merge = options.merge ?? newestWins();
    this.clock = options.clock ?? Date.now;
    this.batch = Math.min(500, options.batch ?? 500);
    this.pageSize = options.pageSize ?? 1000;
  }

  private syncs(c: string) {
    return this.store.collections.includes(c);
  }

  /**
   * One round: a first sync if this device never synced with `hub` (or `state` is for another Hub),
   * then push and pull. Returns the state to store. Throws HubError (the state is unchanged then).
   */
  async sync(hub: string, state: SyncState | null): Promise<{ state: SyncState; result: SyncResult }> {
    const first = state == null || state.hub !== hub || state.lastSyncAt === 0;
    let cursor = first ? 0 : state.cursor;
    let pulled = 0;
    if (first) {
      const r = await this.firstSync();
      cursor = r.cursor;
      pulled = r.pulled;
    }
    const pushed = await this.push();
    if (!first) {
      const r = await this.pull(cursor);
      cursor = r.cursor;
      pulled += r.pulled;
    }
    return { state: { hub, cursor, lastSyncAt: this.clock() }, result: { pushed, pulled, first } };
  }

  // ---- settling -----------------------------------------------------------------------------------

  private async writeRemote(r: AppRecord): Promise<void> {
    const live = !r.deleted && r.data != null;
    await this.store.writeRemote(r.collection, r.id, live ? r.data : null);
    if (live) await this.store.setRow({ collection: r.collection, id: r.id, rev: r.rev, dirty: false, gone: false, changedAt: this.clock() });
    else await this.store.dropRow(r.collection, r.id);
  }

  /** A record that exists here (or was deleted here) against the Hub's. Returns the change to send, or null. */
  private async settle(r: AppRecord, row: SyncRow | null): Promise<RecordChange | null> {
    const local = row?.gone ? null : await this.store.get(r.collection, r.id);
    const live = !r.deleted && r.data != null;
    const res = this.merge.resolve(
      r.collection,
      { data: local, changedAt: row?.changedAt ?? 0 },
      { data: live ? r.data : null, updatedAt: r.updatedAt },
    );
    const changedAt = row?.changedAt ?? this.clock();
    if (res.keep === 'remote') {
      await this.writeRemote(r);
      return null;
    }
    if (res.keep === 'delete') {
      if (!live) {
        // Both sides agree it's gone.
        await this.store.writeRemote(r.collection, r.id, null);
        await this.store.dropRow(r.collection, r.id);
        return null;
      }
      await this.store.setRow({ collection: r.collection, id: r.id, rev: r.rev, dirty: true, gone: true, changedAt });
      return { collection: r.collection, id: r.id, baseRev: r.rev, deleted: true };
    }
    await this.store.writeMerged(r.collection, r.id, res.data);
    await this.store.setRow({ collection: r.collection, id: r.id, rev: r.rev, dirty: true, gone: false, changedAt });
    return { collection: r.collection, id: r.id, baseRev: r.rev, data: res.data };
  }

  // ---- push ---------------------------------------------------------------------------------------

  private async push(): Promise<number> {
    // In a fixed order (collection, id), so that both clients send the same batches.
    const rows = (await this.store.dirtyRows())
      .filter((r) => this.syncs(r.collection))
      .sort((a, b) => (a.collection < b.collection ? -1 : a.collection > b.collection ? 1 : a.id < b.id ? -1 : a.id > b.id ? 1 : 0));
    let pushed = 0;
    for (let i = 0; i < rows.length; i += this.batch) {
      let changes: { row: SyncRow; change: RecordChange }[] = [];
      for (const row of rows.slice(i, i + this.batch)) {
        const data = row.gone ? null : await this.store.get(row.collection, row.id);
        if (data == null && row.rev === 0) {
          await this.store.dropRow(row.collection, row.id); // created and removed before it reached the Hub
          continue;
        }
        changes.push({
          row,
          change: data == null
            ? { collection: row.collection, id: row.id, baseRev: row.rev, deleted: true }
            : { collection: row.collection, id: row.id, baseRev: row.rev, data },
        });
      }
      // Two rounds at most: what the local side won in a conflict is sent again on top of the Hub's rev.
      for (let round = 0; round < 2 && changes.length; round++) {
        const res = await this.records.push(changes.map((c) => c.change), round === 1);
        const sent = new Map(changes.map((c) => [key(c.row.collection, c.row.id), c]));
        for (const a of res.applied) {
          const c = sent.get(key(a.collection, a.id));
          if (!c) continue;
          const now = await this.store.row(a.collection, a.id);
          const again = now != null && now.changedAt !== c.row.changedAt; // changed again while sending
          if (c.row.gone && !again) await this.store.dropRow(a.collection, a.id);
          else await this.store.setRow({ ...c.row, rev: a.rev, dirty: again, gone: again ? (now?.gone ?? false) : false, changedAt: now?.changedAt ?? c.row.changedAt });
          pushed++;
        }
        const retry: typeof changes = [];
        for (const r of res.conflicts) {
          const c = sent.get(key(r.collection, r.id));
          if (!c) continue;
          const change = await this.settle(r, c.row);
          if (!change) continue;
          retry.push({ row: (await this.store.row(r.collection, r.id)) ?? { ...c.row, rev: r.rev }, change });
        }
        changes = retry;
      }
    }
    return pushed;
  }

  // ---- pull ---------------------------------------------------------------------------------------

  private async pages(since: number, onPage: (records: AppRecord[], full: boolean) => Promise<void>): Promise<number> {
    let cursor = since;
    for (;;) {
      const page = await this.records.pull(cursor, this.pageSize);
      await onPage(page.records, page.full);
      cursor = page.cursor;
      if (!page.more) return cursor;
    }
  }

  private async pull(since: number): Promise<{ cursor: number; pulled: number }> {
    let pulled = 0;
    let full = false;
    const seen = new Set<string>();
    const cursor = await this.pages(since, async (records, isFull) => {
      if (isFull) full = true;
      for (const r of records) {
        if (full) seen.add(key(r.collection, r.id));
        if (!this.syncs(r.collection)) continue;
        const row = await this.store.row(r.collection, r.id);
        if (row?.dirty) continue; // changed here: the next push settles it
        if (row && row.rev === r.rev) continue; // our own write coming back
        await this.writeRemote(r);
        pulled++;
      }
    });
    if (full) {
      // A complete copy (this device was away for months): what the Hub no longer has is gone.
      for (const row of await this.store.rows()) {
        if (!this.syncs(row.collection) || row.dirty || row.rev === 0 || seen.has(key(row.collection, row.id))) continue;
        await this.store.writeRemote(row.collection, row.id, null);
        await this.store.dropRow(row.collection, row.id);
        pulled++;
      }
    }
    return { cursor, pulled };
  }

  // ---- first sync ---------------------------------------------------------------------------------

  /** Everything from the Hub, then each local record settled against it by id. */
  private async firstSync(): Promise<{ cursor: number; pulled: number }> {
    const remote = new Map<string, AppRecord>();
    const cursor = await this.pages(0, async (records) => {
      for (const r of records) if (this.syncs(r.collection)) remote.set(key(r.collection, r.id), r);
    });
    await this.options.firstSync?.(remote, this.store);
    let pulled = 0;
    const now = this.clock();
    const local = new Set<string>();
    for (const c of this.store.collections) {
      for (const { id } of await this.store.all(c)) {
        local.add(key(c, id));
        const r = remote.get(key(c, id));
        const row = await this.store.row(c, id);
        if (!r) {
          await this.store.setRow({ collection: c, id, rev: 0, dirty: true, gone: false, changedAt: row?.changedAt || now });
          continue;
        }
        const change = await this.settle(r, row ?? { collection: c, id, rev: r.rev, dirty: true, gone: false, changedAt: 0 });
        if (!change) pulled++;
      }
    }
    for (const [k, r] of remote) {
      if (local.has(k) || r.deleted || r.data == null) continue;
      const row = await this.store.row(r.collection, r.id);
      if (row?.dirty && row.gone) {
        // Deleted here before the first sync: the removal against the Hub's copy.
        if (!(await this.settle(r, row))) pulled++;
        continue;
      }
      await this.writeRemote(r);
      pulled++;
    }
    // Rows of records that are neither here nor on the Hub.
    for (const row of await this.store.rows()) {
      if (row.dirty || !this.syncs(row.collection)) continue;
      if (!local.has(key(row.collection, row.id)) && !remote.has(key(row.collection, row.id))) await this.store.dropRow(row.collection, row.id);
    }
    return { cursor, pulled };
  }
}

/** A RecordStore in memory: for tests, and as a reference for writing one. */
export class MemoryRecordStore implements RecordStore {
  readonly data = new Map<string, Data>();
  readonly bookkeeping = new Map<string, SyncRow>();

  constructor(readonly collections: readonly string[]) {}

  get(c: string, id: string) {
    return this.data.get(key(c, id)) ?? null;
  }
  all(c: string) {
    return [...this.data.entries()].filter(([k]) => k.startsWith(`${c}\u0000`)).map(([k, data]) => ({ id: k.slice(c.length + 1), data }));
  }
  writeRemote(c: string, id: string, d: Data | null) {
    if (d == null) this.data.delete(key(c, id));
    else this.data.set(key(c, id), d);
  }
  writeMerged(c: string, id: string, d: Data) {
    this.data.set(key(c, id), d);
  }
  row(c: string, id: string) {
    return this.bookkeeping.get(key(c, id)) ?? null;
  }
  rows() {
    return [...this.bookkeeping.values()];
  }
  dirtyRows() {
    return this.rows().filter((r) => r.dirty);
  }
  setRow(r: SyncRow) {
    this.bookkeeping.set(key(r.collection, r.id), r);
  }
  dropRow(c: string, id: string) {
    this.bookkeeping.delete(key(c, id));
  }

  /** What the app does when the user saves a record. */
  save(c: string, id: string, d: Data, now = Date.now()) {
    this.data.set(key(c, id), d);
    const row = this.row(c, id);
    this.setRow({ collection: c, id, rev: row?.rev ?? 0, dirty: true, gone: false, changedAt: now });
  }

  /** What the app does when the user deletes a record. */
  remove(c: string, id: string, now = Date.now()) {
    this.data.delete(key(c, id));
    const row = this.row(c, id);
    this.setRow({ collection: c, id, rev: row?.rev ?? 0, dirty: true, gone: true, changedAt: now });
  }
}
