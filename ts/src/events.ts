import { failure, query, type Session } from './connection';
import { HubError } from './errors';
import type { HubEvent } from './types';

export interface ListenOptions {
  /** Stops listening. */
  signal?: AbortSignal;
  /** Seconds between pings when nothing happens (15–900). 300 is easy on both batteries. */
  heartbeatSec?: number;
  /** After each (re)connection: pull once, since events are not replayed. */
  onOpen?: () => void;
  /** Each failure before a retry (for a status line). */
  onError?: (e: unknown, retryInMs: number) => void;
  /** Waits (tests replace it). */
  sleep?: (ms: number, signal?: AbortSignal) => Promise<void>;
  /** How long without a byte (not even a ping) before giving up on a connection. Default: 3 heartbeats. */
  silenceMs?: number;
  /** The longest wait between tries (1 s, 2 s, 4 s… up to this). Default 60 s; an app that reads offline for hours may prefer 300 s. */
  maxBackoffMs?: number;
}

const defaultSleep = (ms: number, signal?: AbortSignal) =>
  new Promise<void>((resolve) => {
    const t = setTimeout(resolve, ms);
    signal?.addEventListener('abort', () => { clearTimeout(t); resolve(); }, { once: true });
  });

/** Splits a Server-Sent Events stream into events (only `data:` lines matter: they carry the JSON). */
export function parseSse(chunk: string, carry: { buffer: string }): HubEvent[] {
  carry.buffer += chunk.replace(/\r\n?/g, '\n');
  const out: HubEvent[] = [];
  let i: number;
  while ((i = carry.buffer.indexOf('\n\n')) >= 0) {
    const block = carry.buffer.slice(0, i);
    carry.buffer = carry.buffer.slice(i + 2);
    const data = block.split('\n').filter((l) => l.startsWith('data:')).map((l) => l.slice(5).replace(/^ /, '')).join('\n');
    if (!data) continue; // a ping (comment) or an empty block
    try {
      const e = JSON.parse(data) as HubEvent;
      if (e && typeof e.type === 'string') out.push(e);
    } catch {
      /* not JSON: ignored */
    }
  }
  return out;
}

/**
 * The live channel (spec/APPS.md §6) with reconnection: 1 s, 2 s, 4 s… up to 60 s between tries (`maxBackoffMs`), and
 * a connection that stays silent for three heartbeats is dropped and opened again.
 */
export async function listen(s: Session, onEvent: (e: HubEvent) => void, o: ListenOptions = {}): Promise<void> {
  const heartbeat = Math.min(900, Math.max(15, o.heartbeatSec ?? 300));
  const silence = o.silenceMs ?? heartbeat * 3 * 1000;
  const sleep = o.sleep ?? defaultSleep;
  const maxBackoff = Math.max(1000, o.maxBackoffMs ?? 60_000);
  let backoff = 1000;
  while (!o.signal?.aborted) {
    const local = new AbortController();
    const stop = () => local.abort();
    o.signal?.addEventListener('abort', stop, { once: true });
    let timer: ReturnType<typeof setTimeout> | undefined;
    const arm = () => {
      clearTimeout(timer);
      timer = setTimeout(stop, silence);
    };
    try {
      arm();
      const res = await s.raw(`/events${query({ heartbeat })}`, { headers: { Accept: 'text/event-stream' }, signal: local.signal });
      if (!res.ok || !res.body) throw await failure(res);
      backoff = 1000;
      o.onOpen?.();
      const reader = res.body.getReader();
      const decoder = new TextDecoder();
      const carry = { buffer: '' };
      for (;;) {
        const { done, value } = await reader.read();
        if (done) break;
        arm();
        for (const e of parseSse(decoder.decode(value, { stream: true }), carry)) if (e.type !== 'hello') onEvent(e);
      }
    } catch (e) {
      if (o.signal?.aborted) break;
      if (e instanceof HubError && e.kind === 'revoked') throw e;
      o.onError?.(e, backoff);
    } finally {
      clearTimeout(timer);
      o.signal?.removeEventListener('abort', stop);
    }
    if (o.signal?.aborted) break;
    await sleep(backoff, o.signal);
    backoff = Math.min(maxBackoff, backoff * 2);
  }
}
