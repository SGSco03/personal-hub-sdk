import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { describe, expect, it } from 'vitest';
import { HubClient, HubError, SDK_VERSION, type HubConnection, type HubEvent } from '../src/index';

const conn: HubConnection = { baseUrl: 'https://100.64.0.10:8443', token: 't', fingerprint: '', caPem: '', appId: 'demo', deviceName: 'T', connectedAt: 0 };

const sse = (...blocks: string[]) =>
  new ReadableStream<Uint8Array>({
    start(c) {
      for (const b of blocks) c.enqueue(new TextEncoder().encode(b));
      c.close();
    },
  });

describe('events()', () => {
  it('reconnects with backoff, calls onOpen after each connection, and stops on abort', async () => {
    const stop = new AbortController();
    const got: HubEvent[] = [];
    const waits: number[] = [];
    let calls = 0;
    let opened = 0;
    const f = (async (url: string) => {
      calls++;
      expect(String(url)).toBe('https://100.64.0.10:8443/api/v1/apps/me/events?heartbeat=300');
      if (calls === 1) throw new TypeError('offline');
      if (calls === 2) return new Response('{"error":"x","code":"internal"}', { status: 500 });
      if (calls === 3) return new Response(sse('data: {"id":1,"type":"hello","atMs":1}\n\n', 'data: {"id":2,"type":"appdata","atMs":2,"key":"records","body":"9"}\n\n'));
      stop.abort();
      return new Response(sse());
    }) as unknown as typeof fetch;
    await new HubClient(conn, { fetch: f }).events((e) => got.push(e), {
      signal: stop.signal,
      onOpen: () => opened++,
      sleep: async (ms) => void waits.push(ms),
    });
    expect(got.map((e) => e.key)).toEqual(['records']); // hello is not passed on
    expect(waits).toEqual([1000, 2000, 1000]); // reset after a good connection
    expect(opened).toBe(2);
  });

  it('waits up to maxBackoffMs between tries', async () => {
    const stop = new AbortController();
    const waits: number[] = [];
    const f = (async () => {
      throw new TypeError('offline');
    }) as unknown as typeof fetch;
    await new HubClient(conn, { fetch: f }).events(() => {}, {
      signal: stop.signal,
      maxBackoffMs: 300_000,
      sleep: async (ms) => {
        waits.push(ms);
        if (waits.length === 12) stop.abort();
      },
    });
    expect(waits).toEqual([1000, 2000, 4000, 8000, 16000, 32000, 64000, 128000, 256000, 300000, 300000, 300000]);
  });

  it('stops with revoked on 401', async () => {
    let lost = 0;
    const f = (async () => new Response('{"error":"no","code":"unauthorized"}', { status: 401 })) as unknown as typeof fetch;
    const err = await new HubClient(conn, { fetch: f, onRevoked: () => lost++ }).events(() => {}, { sleep: async () => {} }).catch((e) => e);
    expect(err).toBeInstanceOf(HubError);
    expect((err as HubError).kind).toBe('revoked');
    expect(lost).toBe(1);
  });
});

describe('version', () => {
  it('matches version.properties', () => {
    const v = readFileSync(join(__dirname, '..', '..', 'version.properties'), 'utf8').match(/sdk\.version=(.+)/)![1]!.trim();
    expect(SDK_VERSION).toBe(v);
    expect(JSON.parse(readFileSync(join(__dirname, '..', 'package.json'), 'utf8')).version).toBe(v);
  });
});
