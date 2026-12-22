// @personal-hub/client: the Personal Hub app API for browser extensions (spec/APPS.md).
export { HubLink, parseHubLink } from './link';
export { HubPairing, pair, pemFingerprint, type PairResult } from './pairing';
export { encodePath, type AppIdentity, type HubConnection, type HubOptions } from './connection';
export { HubError, kindOf, errorFrom, type HubErrorKind } from './errors';
export { HubClient, Files, Records, Library, Relays, Activity, ACTIVITY_FILE, type PutOptions, type ByteRange } from './client';
export { parseSse, type ListenOptions } from './events';
export {
  RecordSync, MemoryRecordStore, newestWins, markChanged, markDeleted,
  type RecordStore, type SyncRow, type SyncState, type SyncResult, type MergePolicy, type Resolution, type FirstSyncHook, type RecordSyncOptions,
} from './sync';
export * from './types';

/** Version of this SDK (version.properties). */
export const SDK_VERSION = '1.0.1';
/** Version of the Hub's app protocol this SDK speaks (spec/APPS.md). */
export const PROTOCOL = 1;
