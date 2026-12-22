// Runs every case of ../../conformance/cases against this client, with a scripted fetch.
// The Kotlin client runs the same files (kotlin/hub-client/src/test/.../ConformanceTest.kt).
import { readdirSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { describe, expect, it } from 'vitest';
import {
  HubClient, HubError, MemoryRecordStore, pair, parseHubLink, parseSse, RecordSync,
  type HubConnection, type SyncRow,
} from '../src/index';

const ROOT = join(__dirname, '..', '..', 'conformance');
const fixture = (name: string) => readFileSync(join(ROOT, 'fixtures', name), 'utf8');

type Json = any; // eslint-disable-line @typescript-eslint/no-explicit-any

interface Exchange {
  request: { method: string; path: string; headers?: Record<string, string>; body?: Json };
  response: { status?: number; headers?: Record<string, string>; body?: Json; networkError?: boolean };
}

const utf8 = new TextEncoder();
const b64 = (bytes: Uint8Array) => Buffer.from(bytes).toString('base64');

/** A body written in a case: `{"$text"}`, `{"$base64"}`, `{"$fixture"}`, or JSON. */
function bodyBytes(spec: Json): Uint8Array | null {
  if (spec === undefined || spec === null) return null;
  if (typeof spec === 'object' && !Array.isArray(spec)) {
    if ('$text' in spec) return utf8.encode(spec.$text);
    if ('$base64' in spec) return new Uint8Array(Buffer.from(spec.$base64, 'base64'));
    if ('$fixture' in spec) return utf8.encode(fixture(spec.$fixture));
  }
  return utf8.encode(JSON.stringify(spec));
}

const isJsonBody = (spec: Json) => spec !== null && typeof spec === 'object' && !('$text' in spec) && !('$base64' in spec) && !('$fixture' in spec);

/** Media type only: `application/json; charset=utf-8` and `application/json` are the same here. */
const mediaType = (v: string) => v.split(';')[0]!.trim().toLowerCase();

async function sentBytes(body: BodyInit | null | undefined): Promise<Uint8Array> {
  if (body == null) return new Uint8Array();
  if (typeof body === 'string') return utf8.encode(body);
  if (body instanceof Uint8Array) return body;
  return new Uint8Array(await new Response(body).arrayBuffer());
}

/** A fetch that checks each request against the case and answers what it says. */
function scripted(base: string, exchanges: Exchange[]) {
  let i = 0;
  const f = (async (input: RequestInfo | URL, init: RequestInit = {}) => {
    const x = exchanges[i++];
    const url = new URL(String(input));
    expect(x, `unexpected request ${init.method ?? 'GET'} ${url.pathname}${url.search}`).toBeDefined();
    const want = x!.request;
    expect(`${url.origin}`).toBe(base);
    expect(`${init.method ?? 'GET'} ${url.pathname}${url.search}`).toBe(`${want.method} ${want.path}`);
    const headers = new Headers(init.headers);
    for (const [k, v] of Object.entries(want.headers ?? {})) {
      const got = headers.get(k);
      if (k.toLowerCase() === 'content-type') expect(got && mediaType(got), k).toBe(mediaType(v));
      else expect(got, k).toBe(v);
    }
    if (want.body !== undefined) {
      const got = await sentBytes(init.body);
      if (isJsonBody(want.body)) expect(JSON.parse(new TextDecoder().decode(got))).toEqual(want.body);
      else expect(b64(got)).toBe(b64(bodyBytes(want.body)!));
    }
    const r = x!.response;
    if (r.networkError) throw new TypeError('Failed to fetch');
    const resHeaders = new Headers(r.headers ?? {});
    if (isJsonBody(r.body) && !resHeaders.has('content-type')) resHeaders.set('content-type', 'application/json');
    const status = r.status ?? 200;
    const bytes = bodyBytes(r.body);
    return new Response(status === 204 || status === 304 ? null : bytes, { status, headers: resHeaders });
  }) as typeof fetch;
  return { fetch: f, done: () => expect(i, 'requests made').toBe(exchanges.length) };
}

/** Converts what the client returned into JSON for comparing (bytes as base64). */
function normalize(v: unknown): Json {
  if (v instanceof Uint8Array) return { $bytes: b64(v) };
  if (Array.isArray(v)) return v.map(normalize);
  if (v && typeof v === 'object') return Object.fromEntries(Object.entries(v).map(([k, x]) => [k, normalize(x)]));
  return v;
}

/** `expected` is contained in `actual` (objects: only the keys given; arrays: same length, each contained). */
function contains(actual: Json, expected: Json, path = '$'): void {
  if (expected && typeof expected === 'object' && !Array.isArray(expected)) {
    if ('$text' in expected || '$base64' in expected || '$fixture' in expected || '$json' in expected) {
      if (typeof actual === 'string') {
        expect(actual, path).toBe(new TextDecoder().decode(bodyBytes(expected)!));
        return;
      }
      expect(actual?.$bytes, path).toBeDefined();
      const bytes = Buffer.from(actual.$bytes, 'base64');
      if ('$json' in expected) expect(JSON.parse(bytes.toString('utf8')), path).toEqual(expected.$json);
      else expect(actual.$bytes, path).toBe(b64(bodyBytes(expected)!));
      return;
    }
    expect(actual, path).toBeTypeOf('object');
    for (const [k, x] of Object.entries(expected)) contains(actual[k], x, `${path}.${k}`);
    return;
  }
  if (Array.isArray(expected)) {
    expect(Array.isArray(actual), path).toBe(true);
    expect(actual.length, `${path}.length`).toBe(expected.length);
    expected.forEach((x, i) => contains(actual[i], x, `${path}[${i}]`));
    return;
  }
  expect(actual, path).toEqual(expected);
}

/** Each element of `expected` matches exactly one of `actual`, in any order. */
function sameSet(actual: Json[], expected: Json[], what: string) {
  expect(actual.length, `${what}: ${JSON.stringify(actual)}`).toBe(expected.length);
  for (const e of expected) {
    const found = actual.some((a) => {
      try {
        contains(a, e);
        return true;
      } catch {
        return false;
      }
    });
    expect(found, `${what}: ${JSON.stringify(e)} in ${JSON.stringify(actual)}`).toBe(true);
  }
}

const bytesArg = (a: Json) => (a.base64 != null ? new Uint8Array(Buffer.from(a.base64, 'base64')) : (a.text as string));

async function run(call: string, a: Json, conn: HubConnection, f: typeof fetch, onRevoked: () => void): Promise<Json> {
  const hub = new HubClient(conn, { fetch: f, onRevoked });
  switch (call) {
    case 'link.parse': return parseHubLink(a.text);
    case 'pairing.pair': return pair(a.link, a.app, a.deviceName, { fetch: f });
    case 'me': return hub.me();
    case 'files.list': return hub.files.list();
    case 'files.get': return hub.files.get(a.name, { ifNoneMatch: a.ifNoneMatch });
    case 'files.put': return hub.files.put(a.name, bytesArg(a), { ifMatch: a.ifMatch, ifNoneMatch: a.ifNoneMatch });
    case 'files.delete': return hub.files.delete(a.name, { ifMatch: a.ifMatch }).then(() => null);
    case 'files.versions': return hub.files.versions(a.name);
    case 'files.version': return hub.files.version(a.name, a.rev);
    case 'records.pull': return hub.records.pull(a.since, a.limit);
    case 'records.push': return hub.records.push(a.changes, a.force ?? false);
    case 'library.list': return hub.library.list(a.prefix);
    case 'library.read': return hub.library.read(a.path, {
      range: a.range ? (a.range as [number, number?]) : a.suffix != null ? { suffix: a.suffix } : undefined,
      ifNoneMatch: a.ifNoneMatch, head: a.head,
    });
    case 'library.put': return hub.library.put(a.path, bytesArg(a) as Uint8Array, { contentType: a.contentType, ifMatch: a.ifMatch, ifNoneMatch: a.ifNoneMatch });
    case 'library.delete': return hub.library.delete(a.path, { recursive: a.recursive, ifMatch: a.ifMatch }).then(() => null);
    case 'library.move': return hub.library.move(a.from, a.to, a.overwrite ?? false);
    case 'library.entries': return hub.library.entries(a.path);
    case 'library.entry': return hub.library.entry(a.path, a.entry);
    case 'library.ticket': return hub.library.ticket(a.path, a.ttlMinutes);
    case 'relays.request': return hub.relays.request(a.relay);
    case 'relays.list': return hub.relays.list();
    case 'relays.call': return hub.relays.call(a.id, a.method, a.path, { query: a.query, body: a.body });
    case 'activity.publish': return hub.activity.publish(a.text, a.lastSent);
    case 'events.parse': {
      const carry = { buffer: '' };
      return (a.chunks as string[]).flatMap((c) => parseSse(c, carry));
    }
    default: throw new Error(`unknown call ${call}`);
  }
}

const cases = readdirSync(join(ROOT, 'cases')).filter((f) => f.endsWith('.json')).sort();

describe('conformance', () => {
  for (const file of cases) {
    const c = JSON.parse(readFileSync(join(ROOT, 'cases', file), 'utf8'));
    describe(`${file}: ${c.title}`, () => {
      (c.steps as Json[]).forEach((step, n) => {
        it(`${n + 1}. ${step.call}`, async () => {
          const conn: HubConnection = { fingerprint: '', caPem: '', deviceName: 'Test', connectedAt: 0, ...c.connection };
          const s = scripted(conn.baseUrl, step.exchange ?? []);
          let revoked = false;
          let value: Json;
          let error: unknown = null;
          if (step.call === 'sync') {
            const a = step.args;
            const store = new MemoryRecordStore(a.store.collections);
            for (const d of a.store.data) store.data.set(`${d.collection}\u0000${d.id}`, d.data);
            for (const r of a.store.rows as Partial<SyncRow>[]) store.setRow({ changedAt: 0, ...r } as SyncRow);
            const hub = new HubClient(conn, { fetch: s.fetch });
            try {
              value = await new RecordSync(hub.records, store, { clock: () => a.now, pageSize: a.pageSize }).sync(a.hub, a.state);
            } catch (e) {
              error = e;
            }
            if (error) throw error;
            const e = step.expect;
            contains(normalize(value.result), e.result);
            contains(normalize(value.state), e.state);
            sameSet([...store.data.entries()].map(([k, data]) => ({ collection: k.split('\u0000')[0], id: k.split('\u0000')[1], data })), e.store.data, 'data');
            sameSet(store.rows(), e.store.rows, 'rows');
          } else {
            try {
              value = await run(step.call, step.args ?? {}, conn, s.fetch, () => (revoked = true));
            } catch (e) {
              error = e;
            }
            const e = step.expect;
            if (e.error) {
              expect(error, `expected ${e.error.kind}, got ${JSON.stringify(normalize(value))}`).toBeInstanceOf(HubError);
              contains(normalize({ ...(error as HubError), kind: (error as HubError).kind }), e.error);
            } else {
              if (error) throw error;
              if (e.result === null) expect(value ?? null).toBeNull();
              else contains(normalize(value), e.result);
            }
            if (e.revoked !== undefined) expect(revoked).toBe(e.revoked);
          }
          s.done();
        });
      });
    });
  }
});
