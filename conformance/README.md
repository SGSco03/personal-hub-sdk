# Conformance cases

Each file in `cases/` describes behaviours of the SDK without a language: the calls an app makes, the
HTTP requests the client must send, the Hub's scripted answers, and what the call must return or
throw. **Both clients run every file** (`ts/tests/conformance.test.ts`,
`kotlin/hub-client/src/test/.../ConformanceTest.kt`); a case that passes in one and fails in the other
is a bug in one of them.

## Format

```json
{
  "title": "Files with versions",
  "spec": "§4",                                   ← where in spec/APPS.md
  "connection": { "baseUrl": "https://100.64.0.10:8443", "token": "t0k3n", "appId": "demo" },
  "steps": [
    {
      "call": "files.put",                         ← see "Calls" below
      "args": { "name": "config.json", "text": "{\"a\":2}", "ifMatch": 4 },
      "exchange": [                                ← every request, in order; no more, no less
        { "request":  { "method": "PUT", "path": "/api/v1/apps/me/files/config.json",
                        "headers": { "if-match": "\"4\"" }, "body": { "$text": "{\"a\":2}" } },
          "response": { "status": 200, "headers": { "etag": "\"5\"" }, "body": { …JSON… } } }
      ],
      "expect": { "result": { "rev": 5 } }         ← or { "error": { "kind": "conflict", … } }
    }
  ]
}
```

- **Requests:** method and path (with the query string, exactly) must match. Only the headers listed
  are checked; `content-type` is compared by media type (without `; charset=…`). A body written as JSON
  is compared as JSON; `{"$text": …}` and `{"$base64": …}` byte by byte.
- **Responses:** a JSON body gets `Content-Type: application/json` unless headers say otherwise.
  `{"$fixture": "test-ca.crt"}` is a file of `fixtures/`. `"networkError": true` means the request
  fails without an answer.
- **Results** are compared as JSON: objects by the keys given (others are ignored), arrays by
  length and element by element. Bytes are compared with `{"$text"}`, `{"$base64"}` or `{"$json"}`.
- **Errors:** `kind` (and any other field given: `status`, `code`, `current`, `retryAfterSec`).
  `"revoked": true` checks that the client told the app its connection is lost.
- **`sync`** steps build an in-memory store from `args.store` (`collections`, `data`, `rows`), run
  one `RecordSync` round with the clock at `args.now`, and compare `result`, `state` and the store
  afterwards (`data` and `rows` as sets, rows by the fields given).

## Calls

`link.parse`, `pairing.pair`, `me`, `files.list|get|put|delete|versions|version`,
`records.pull|push`, `library.list|read|put|delete|move|entries|entry|ticket`,
`relays.request|list|call`, `activity.publish`, `events.parse`, `sync`.

`fixtures/test-ca.crt` is a certificate made up for these tests (its key was thrown away);
`test-ca.sha256` is its fingerprint.
