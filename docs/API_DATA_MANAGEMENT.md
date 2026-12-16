# Data Management API

This document describes the **data exchange** part of the Sphynx relay API: how the 1C
accounting system pushes catalog data to devices and pulls documents created on
devices. For device/license lifecycle (registration, approval, settings) see
[API_DEVICE_MANAGEMENT.md](API_DEVICE_MANAGEMENT.md).

## Architecture Overview

```
┌─────────────┐         ┌─────────────────┐         ┌─────────────────┐
│             │  REST   │                 │  REST   │                 │
│  1C System  │◄───────►│  Sphynx Relay   │◄───────►│  Android Device │
│             │  API    │     Server      │         │                 │
└─────────────┘         └─────────────────┘         └─────────────────┘
      │                         │
      │   POST /api/v1/push     │
      │   GET  /api/v1/pull     │
      └─────────────────────────┘
```

**Key Points:**
- Both 1C and the device act as REST clients of the relay server — neither exposes an HTTP service.
- The relay stores messages in per-device queues; delivery is store-and-forward, not real-time.
- Data is pushed to devices via `POST /api/v1/push`.
- Data from devices is retrieved via `GET /api/v1/pull`.

> **Transport note.** WebSocket transport is **deprecated** and removed from the app.
> All device ↔ relay traffic now uses the REST device API (the device polls
> `GET /api/v1/device/pull` and posts to `/api/v1/device/upload`). From the 1C side
> nothing changes — the `push`/`pull` contract below is unchanged. Legacy WebSocket
> specs are kept under [archive/](archive/).

---

## Connection to Relay Server

### Base URL

```
https://lic.nomadus.net
```

### Authentication

```
Authorization: Bearer {api_key}
```

The API key is issued together with the license. It identifies the license (and
therefore the target 1C base) on the relay server. See
[API_DEVICE_MANAGEMENT.md](API_DEVICE_MANAGEMENT.md) for the device/license endpoints
that share the same authentication.

---

## Data Flow

### Sending Data to Device (1C → Device)

1. 1C composes data in the required format
2. 1C calls `POST /api/v1/push` with device UUID and data array
3. Relay server queues the message in the device's incoming queue
4. Device polls `GET /api/v1/device/pull` and receives the message
5. Device acknowledges delivery via `POST /api/v1/device/ack`

### Receiving Data from Device (Device → 1C)

1. Device creates document (order, cash, etc.)
2. Device uploads it via `POST /api/v1/device/upload` to the relay server
3. Relay server stores it in the outgoing queue
4. 1C polls `GET /api/v1/pull` periodically
5. 1C processes received documents

---

## Sync Modes

The mobile app supports two sync modes: **differential** (incremental) and **full** (complete replacement). Both modes use the same `POST /api/v1/push` endpoint with the same data format — the difference is in **what** 1C sends and **how** the app handles it.

### Differential Sync (default)

1C sends only changed data since the last sync. The app upserts received items into the local database. No items are deleted — only new or updated records are applied.

**Use case:** Regular periodic sync (every few minutes).

### Full Sync (complete catalog replacement)

1C sends **all** catalog data for the device. The timestamp-based mechanism ensures stale items are removed:

1. 1C generates a UTC millisecond timestamp `T` before starting the batch
2. 1C embeds `T` as the `timestamp` field in every data element it sends
3. The app saves each item with the `timestamp` value from the data (does not overwrite it)
4. When 1C finishes, it calls `POST /api/v1/push/complete` with the same `T`
5. The app receives the `batch_complete` sentinel and deletes all catalog items where `timestamp < T`

This means any item that was **not** included in the full sync batch gets automatically removed from the device.

**Use case:** Initial setup, periodic full refresh, data corrections.

### What 1C Must Do for Full Sync

1. Generate a UTC millisecond timestamp (`T`) before starting the batch
2. Include `"timestamp": T` in every data element sent via `POST /api/v1/push`
3. Send **all** active catalog records for the device in one or more `POST /api/v1/push` calls
4. If all pushes succeed, call `POST /api/v1/push/complete` with `{"device_uuid": "...", "timestamp": T}`

The critical requirement is **completeness** — every item that should remain on the device must be included. The `push/complete` call tells the device the batch is finished so it can delete items not refreshed in this sync.

Completeness is easy to break silently when building a record needs an external
step that can fail — most often an `image` record, whose URL comes from uploading
the bytes to the relay. If that upload fails and the record is simply skipped,
`push/complete` deletes the image from the device even though the bytes are still
on the relay: the picture "disappears" in the app, and no later sync brings it
back, because a differential sync only resends what changed. **Never drop a
record you failed to refresh** — send it with the last known good value (for an
image, the previously stored URL) and retry the refresh on the next sync. Skip a
record only when it has no usable value at all.

**Required data types to send:**

| Data type | value_id | Required | Condition |
|-----------|----------|----------|-----------|
| Options | `options` | Yes | Always — controls device permissions and features |
| Clients | `client` | Yes | All active clients for the agent |
| Products | `item` | Yes | All active products |
| Prices | `price` | Yes | All price records for available price types |
| Debts | `debt` | Yes | All current debt documents |
| Payment types | `payment_type` | Yes | All available payment types |
| Companies | `company` | Conditional | When `useCompanies: true` in options |
| Stores | `store` | Conditional | When `useStores: true` in options |
| Stock levels | `rest` | Conditional | When `useStores: true` in options |
| Client locations | `client_location` | Conditional | When `clientsLocations: true` in options |
| Client directions | `client_direction` | Conditional | When `clientsDirections: true` in options |
| Client products | `client_goods_item` | Conditional | When `clientsProducts: true` in options |
| Product images | `image` | Conditional | When `loadImages: true` in options |
| Discounts | `discount` | Conditional | When `complexDiscounts: true` in options |

**Key parameters in options object:**

| Parameter | Type | Effect |
|-----------|------|--------|
| `write` | boolean | Device can create/send documents |
| `read` | boolean | Device can receive catalog data |
| `useCompanies` | boolean | Send company data |
| `useStores` | boolean | Send store and stock level data |
| `clientsLocations` | boolean | Send client GPS coordinates |
| `clientsDirections` | boolean | Send client address lists |
| `clientsProducts` | boolean | Send the client sales (`client_goods_item`) |
| `clientSalesDays` | number | Days of client sales the app shows (default 30); send sales for at least this period |
| `loadImages` | boolean | Send product images |
| `complexDiscounts` | boolean | Send per-client per-product discount rules (when false, only `Client.discount` is used) |

**Example: full sync push sequence**

```
0. T = current UTC time in milliseconds (e.g. 1710583200000)
1. POST /push → options + clients (each item has "timestamp": T)
2. POST /push → products + prices (each item has "timestamp": T)
3. POST /push → debts + payment_types + companies + stores + rests (each item has "timestamp": T)
4. POST /push → discounts (each item has "timestamp": T) — only if complexDiscounts: true
5. POST /push/complete → { "device_uuid": "...", "timestamp": T }
```

Splitting into multiple push calls is fine — 1C embeds the same timestamp in every data element, so they are consistent regardless of how many push calls are used. The relay server queues each push and delivers them in order. The final `push/complete` call sends a `batch_complete` sentinel to the device so it knows the batch is finished.

**Important:** Options should be sent first or together with the first batch, because `useCompanies`, `useStores`, and other flags determine which catalog types the app expects.

---

## Push Endpoint

### `POST /api/v1/push`

Send data to a specific device.

**Request Fields:**

| Field | Type | Required | Description |
|-------|------|----------|-------------|
| device_uuid | string | Yes | Target device UUID |
| message_uuid | string | No | For message replacement/deduplication |
| data | array | Yes | Array of data objects |

**Response Fields:**

| Field | Type | Description |
|-------|------|-------------|
| success | boolean | Operation result |
| data.queued | boolean | Message queued status |
| data.queue_id | string | MongoDB ObjectID of queued message |
| data.message_uuid | string | Message UUID (provided or auto-generated) |

---

## Pull Endpoint

### `GET /api/v1/pull?limit=50`

Retrieve documents uploaded by devices (orders, cash receipts, …). `limit` is
1–100 (default 50). Pull the queue in a loop until `count` is 0 (or `< limit`)
to drain everything in one run.

**Response Fields:**

| Field | Type | Description |
|-------|------|-------------|
| success | boolean | Operation result |
| data.count | number | Number of items returned |
| data.fetch_token | string | Batch/reservation token; pass it to `pull/ack`. Absent when `count` is 0. |
| data.items | array | Array of document objects |
| data.items[].id | string | Stable queue-row id (used to ack rows that have no `document_guid`) |
| data.items[].document_guid | string | Primary ack key — the document's app guid (present for order/cash) |
| data.items[].device_uuid | string | Source device UUID |
| data.items[].data_type | string | Document type (order, cash, location, etc.) |
| data.items[].data | object | Document payload |
| data.items[].created_at | string | ISO 8601 timestamp |

### `POST /api/v1/pull/ack`

Delivery is **at-least-once**. `GET /pull` does not consume items — it *leases*
them for a while and returns a `fetch_token`. After 1C durably writes/posts a
document, it must confirm it, otherwise the relay re-delivers it on a later pull
(and, after a fixed number of unacknowledged attempts, drops it as a dead-letter).

Because re-delivery is possible, 1C must be **idempotent**: key documents by their
app `guid` and skip ones already posted.

**Request body:**

| Field | Type | Description |
|-------|------|-------------|
| fetch_token | string | Required. The token from the matching `pull` response. |
| document_guids | string[] | Guids of processed documents (primary key, for order/cash). |
| message_ids | string[] | Row `id`s, for items without a `document_guid`. |

At least one of `document_guids` / `message_ids` must be non-empty. Items left
unacknowledged are re-delivered after the lease expires. Confirm only what was
durably processed (a genuinely unprocessable item may also be acked to stop it
from looping). Response: `{ "success": true, "data": { "acked": N } }`.

---

## Data Formats

### Outgoing Data Types (1C → Device)

Data is sent as a **flat array of objects** in the `data` field of the push request. Each object is identified by its `value_id` field. Different data types can be mixed in a single array.

**Example push request:**
```json
{
  "device_uuid": "550e8400-e29b-41d4-a716-446655440000",
  "data": [
    { "value_id": "options", "token": "abc123", "write": true, "read": true, "currency": "грн" },
    { "value_id": "item", "guid": "prod-001", "description": "Молоко 2.5%", "price": 45.50 },
    { "value_id": "item", "guid": "prod-002", "description": "Хліб білий", "price": 22.00 },
    { "value_id": "client", "guid": "client-001", "description": "ТОВ Продукти", "phone": "+380501234567" },
    { "value_id": "price", "item_guid": "prod-001", "price_type": "1", "price_name": "Роздріб", "price": 45.50 },
    { "value_id": "debt", "client_guid": "client-001", "doc_id": "ЗАМ-001", "sum": 1250.75 },
    { "value_id": "discount", "client_guid": "client-001", "item_guid": "prod-001", "discount": -5.0 }
  ]
}
```

**Important:** There are no nested wrappers like `catalog_type` + `items`. Each object is a standalone item with its own `value_id`.

---

#### Options (`value_id: "options"`)

Push user settings to device.

Field order below mirrors the in-app **Settings → Options** screen, which renders these
values read-only in the same groups.

**Session & access**

| Field | Type | Description |
|-------|------|-------------|
| value_id | string | Value: `"options"` |
| token | string | Session authentication token |
| userId | string | Device/user identifier; falls back to the account guid when absent |
| license | string | License key (display only — never used for authorization) |
| read | boolean | Read permissions enabled |
| write | boolean | Write permissions enabled |
| differentialUpdates | boolean | Supports differential data sync |
| sendPushToken | boolean | Send push notification token |
| debugLogsEnabled | boolean | Upload device debug logs to the relay (`POST /api/v1/device/logs`), for either connection mode. Takes effect when the device receives the options: on the next manual sync (`GET check`) in direct-1C mode, on the next pull (up to 15 min) in relay mode. Logs written before that are not collected |
| watchList | string | Observable device list with userID and name. Parsed with `getString`, so a JSON array arrives stringified — send a string |

**General**

| Field | Type | Description |
|-------|------|-------------|
| currency | string | Display currency (e.g., "грн") |
| loadImages | boolean | Download product images |
| printingEnabled | boolean | Enable receipt printing from the order screen |

**Prices & discounts**

| Field | Type | Description |
|-------|------|-------------|
| allowPriceTypeChoose | boolean | Allow price type selection |
| allowPriceEdit | boolean | Allow manual price editing when adding a product to an order |
| showClientPriceOnly | boolean | Display only client-specific prices |
| setClientPrice | boolean | Apply the client's price type to the order when a client is selected |
| complexDiscounts | boolean | Enable per-client per-product discount system |
| allowDiscountEdit | boolean | Allow manual discount editing (percent / amount) in the order product picker; effective only when `complexDiscounts: true` |

**Orders**

| Field | Type | Description |
|-------|------|-------------|
| allowReturn | boolean | Show the return flag switch in the order form |
| allowDelivery | boolean | Show the delivery flag switch in the order form |
| useDeliveryDate | boolean | Show the delivery date field in the order form |
| requireDeliveryDate | boolean | Delivery date is mandatory — an order without `delivery_date` cannot be saved; also shows the field, even without `useDeliveryDate` |
| useDemands | boolean | Use "Need" flag in requests |
| usePackageMark | boolean | Use "Package" flag in requests |
| checkOrderLocation | boolean | Validate location at order entry |
| allowPaymentType | boolean | Allow payment type selection. Defaults to **true** when the key is absent |
| defaultPaymentType | string | Payment type preselected on new orders |

**Clients**

| Field | Type | Description |
|-------|------|-------------|
| defaultClient | string | Client guid preselected on new documents |
| clientsProducts | boolean | Client sales in the product picker + «client's products» filter |
| clientSalesDays | number | Period of client sales shown in the picker, days back from the device's current date. Missing or `0` — 30 |
| clientsLocations | boolean | Load client coordinates |
| clientsDirections | boolean | Additional client location list |
| editLocations | boolean | Client coordinate editing allowed |

**Companies & stores**

| Field | Type | Description |
|-------|------|-------------|
| useCompanies | boolean | Multi-company operation |
| useStores | boolean | Multi-warehouse operation |

**Location tracking**

| Field | Type | Description |
|-------|------|-------------|
| locations | boolean | GPS coordinate recording enabled |
| lastLocationTime | number | Last received coordinate timestamp (seconds) |

**Fiscal**

Sent only for accounts using a fiscal provider; an empty `fiscalProvider` hides the whole
group in the app.

| Field | Type | Description |
|-------|------|-------------|
| fiscalProvider | string | Fiscal provider id (e.g. `"checkbox"`) |
| fiscalNumber | string | Fiscal cash register number |
| fiscalCashier | string | Fiscal cashier login/PIN |
| fiscalDeviceId | string | Fiscal device id |

> **Note:** the device reads `clientsLocations` (plural). Earlier revisions of this document
> listed it as `clientLocations`, which the app never read.

---

#### Product (`value_id: "item"`)

| Field | Type | Description |
|-------|------|-------------|
| value_id | string | Value: `"item"` |
| guid | string | Product identifier |
| description | string | Product name |
| code1 | string | User-visible code |
| code2 | string | 1C search code |
| sorting | number | Sort order |
| quantity | number | Stock quantity |
| is_group | number | Group flag (1/0) |
| group_guid | string | Parent product GUID |
| price | number | Sale price |
| min_price | number | Minimum sale price |
| base_price | number | Purchase cost |
| package_only | number | Package-only flag (1/0) |
| package_value | number | Items per package |
| weight | number | Weight in kg |
| unit | string | Unit of measure |

---

#### Price (`value_id: "price"`)

| Field | Type | Description |
|-------|------|-------------|
| value_id | string | Value: `"price"` |
| item_guid | string | Product identifier |
| price_type | string | Price type number |
| price_name | string | Price type name |
| price | number | Product price |

---

#### Client (`value_id: "client"`)

| Field | Type | Description |
|-------|------|-------------|
| value_id | string | Value: `"client"` |
| guid | string | Client identifier |
| code1 | string | Visible code |
| code2 | string | 1C search code |
| description | string | Client name |
| is_group | number | Group flag (1/0) |
| group_guid | string | Parent group GUID |
| phone | string | Phone number |
| address | string | Address |
| discount | number | Discount percentage |
| price_type | number | Price type number |
| debt_control | number | Debt control is on for the client (1/0) |
| debt_days | number | Days the client's debt is overdue, as counted by 1C |
| debt_overdue | number | The allowed overdue period is exceeded (1/0) |

**Debt control.** All three values are computed in 1C; the app does not
recalculate anything and only shows them. A missing field reads as `0`, so
sources that do not send them keep working. The client card lists the three
values when `debt_control` or `debt_overdue` is `1` (a base without debt control
shows nothing). When `debt_overdue: 1`, the client list (also when picking a
client for an order) and the order header show a warning «Прострочена
заборгованість, N дн.» (`N` = `debt_days`; omitted when `0`). The order is
**not** blocked.

The client's account balance is **not** part of this object. Send it as a `debt`
record with an empty `doc_id` — the app treats that record as the client's total
and shows it in the client list and client card.

---

#### Company (`value_id: "company"`)

| Field | Type | Description |
|-------|------|-------------|
| value_id | string | Value: `"company"` |
| guid | string | Company identifier |
| description | string | Company name |
| is_default | number | Default flag (1/0) |

---

#### Store (`value_id: "store"`)

| Field | Type | Description |
|-------|------|-------------|
| value_id | string | Value: `"store"` |
| guid | string | Store identifier |
| description | string | Store name |
| is_default | number | Default flag (1/0) |

---

#### Stock Level (`value_id: "rest"`)

| Field | Type | Description |
|-------|------|-------------|
| value_id | string | Value: `"rest"` |
| company_guid | string | Company identifier |
| store_guid | string | Store identifier |
| product_guid | string | Product identifier |
| quantity | number | Stock quantity |

---

#### Debt (`value_id: "debt"`)

| Field | Type | Description |
|-------|------|-------------|
| value_id | string | Value: `"debt"` |
| client_guid | string | Client identifier |
| company_guid | string | Company identifier |
| doc_id | string | Document representation (shown to the agent; also the parent-document presentation on cash) |
| doc_guid | string | Document identifier (echoed back as `reference_guid` when this debt is picked as a cash parent) |
| doc_type | string | Document type |
| has_content | number | Content availability flag (0/1) |
| sum | number | Document sum |
| group_name | string | Optional group title; empty = no grouping |
| group_sum | number | Total of the group, calculated by the source |
| sorting | number | Display sort order |

**Cash parent document.** When creating a cash receipt the agent can link it to
one of the client's debt documents. A record is offered for selection when it is
a document line (`doc_id` non-empty, `is_total` treated as 0) **and** either
`has_content: 1` **or** `sum > 0` — i.e. any document the client still owes on,
plus any explicitly content-flagged document. Prepayments/credit lines (`sum < 0`,
`has_content: 0`) are not offered. On selection the app stores the debt's
`doc_guid` in the cash `reference_guid` (uploaded, the ERP identifier) and its
`doc_id` as the readable presentation shown in the form (local only, not
uploaded). No dedicated flag is required.

A record with an empty `doc_id` is the client's **total balance**, not a document
line: the app stores it separately and shows it as the client's debt. Send one
such record per client on every sync — including a zero one, otherwise a
previously synced balance stays on the device. Positive sums mean the client owes
money, negative sums mean a prepayment. `company_guid` must match the company
selected on the device (send an empty string when `useCompanies` is off).

The app always orders the document list by `sorting` **ascending**, so the value
itself must carry the direction. Negative values are allowed: to put the newest
documents on top, send an inverted document date — for example the number of
seconds from the document date back to a fixed base date.

**Grouping.** The document list can be split into named groups — by company, by
contract, by any rule the source decides. Put the same `group_name` on every
document of a group; the app draws a header above each group. The header shows
`group_sum` **exactly as sent** — the app does not add the rows up, so the total
may legitimately cover more than the documents on screen (e.g. the full-period
balance of a group while the rows are only the last N days). Leave `group_name`
empty on every record to keep a flat list (the previous behaviour). Records are
grouped by exact `group_name` match; within a group they follow `sorting`, and
groups themselves are ordered by `group_name`. The empty-`doc_id` balance record
must keep `group_name` empty and is never placed in a group. Both fields are
optional — a source that omits them behaves exactly as before.

Headers are drawn only when there are **two or more** distinct groups. If every
document falls under a single `group_name`, the app shows a flat list and no
header — a lone header would only repeat the client's total shown above the list.
So a source may safely tag every row with its group; single-group clients still
read cleanly.

---

#### Client Location (`value_id: "client_location"`)

| Field | Type | Description |
|-------|------|-------------|
| value_id | string | Value: `"client_location"` |
| client_guid | string | Client identifier |
| latitude | number | Latitude coordinate |
| longitude | number | Longitude coordinate |

---

#### Client Direction (`value_id: "client_direction"`)

| Field | Type | Description |
|-------|------|-------------|
| value_id | string | Value: `"client_direction"` |
| client_guid | string | Client identifier |
| direction_guid | string | Location list element identifier |
| description | string | Location name |
| is_group | number | Group flag (1/0) |
| area | string | Region/district name |
| city | string | City name |
| city_type | string | City type |
| notes | string | Notes |
| info | string | Additional information |

---

#### Client Product (`value_id: "client_goods_item"`)

One record = one sale of a product to a client. Sent when `clientsProducts: true`.

| Field | Type | Description |
|-------|------|-------------|
| value_id | string | Value: `"client_goods_item"` |
| client_guid | string | Client identifier |
| item_guid | string | Product identifier |
| doc_guid | string | **Required.** GUID of the 1C sale document. Records without it are dropped |
| date | number | Date-time of the sale document, UTC milliseconds (same unit as `timestamp`) |
| quantity | number | Quantity sold in this document |

- Send every sale to the client for at least the last `clientSalesDays` days
  (option, default 30). Several documents — even with the same date-time — are
  separate records; lines of one document for the same product are summed into
  one record.
- `client_guid` + `item_guid` + `doc_guid` identify a sale: a record sent again
  with the same three values replaces the stored one. `date` is not part of the
  key (1C dates have one-second precision, two documents can share one); it is
  used for the window and ordering only.
- The app counts the `clientSalesDays` window itself from the device's current
  date, so the marks do not go stale between syncs. Older records are simply not
  shown.
- Data is replaced as a whole like the other catalogs: on a full sync the
  `push/complete` cleanup (direct-1C: the end-of-sync cleanup) removes every
  record not sent in this batch.

**In the app.** When products are picked into an order that has a client, each
product sold to that client in the window shows the quantities of those sales,
oldest first (same date: by `doc_guid`), joined with `" · "` (U+00B7), e.g. `2 · 4` — two sales of 2 and 4.
Quantities have no trailing zeros (`2`, `1.5`). No sales in the window — nothing
is shown. The picker menu item «Асортимент клієнта» (visible with
`clientsProducts` and a client in the order, off by default) narrows the list to
those products only.

---

#### Product Image (`value_id: "image"`)

| Field | Type | Description |
|-------|------|-------------|
| value_id | string | Value: `"image"` |
| item_guid | string | Product identifier |
| image_guid | string | Image identifier |
| default | string | Default image flag ("1"/"0") |
| time | number | File timestamp |
| url | string | Image file URL (absolute; used verbatim by the device, already versioned via `?v=`) |
| description | string | File description |
| type | string | File type |

The `url` is produced by first uploading the image bytes to the relay (below);
the relay returns the ready-to-use absolute URL that goes into this record.

##### Image upload — `PUT /api/v1/images/{image_guid}`

1C stores image bytes in its own database, so it uploads them to the relay, which
serves them to devices.

- **Auth:** `Authorization: Bearer {license_api_key}` (same as other 1C endpoints).
- **Body:** raw image bytes. `Content-Type` must be `image/jpeg`, `image/png` or
  `image/webp` (otherwise 415). Max size 10 MB (otherwise 413).
- **`X-Image-Time`** header (optional): image version in ms; changes the `?v=` in
  the returned URL so devices re-fetch when the image changes.
- Uploading the same `image_guid` again overwrites it (new version). A separate,
  higher rate limit applies to image endpoints.
- **Response:** standard envelope; the payload is in `data`:
  ```json
  { "success": true, "data": { "stored": true, "url": "https://.../api/v1/images/{guid}?v={time}" } }
  ```
  1C takes `data.url` **as is** for the `url` field of the `image` record above.

Devices download the image by that URL with their own device auth
(`Authorization: Bearer {app_key}:{device_uuid}`); the relay keeps images with a
TTL and refreshes it on upload/access. An integrator that caches "already
uploaded" URLs on the 1C side must expire that cache faster than the relay TTL
and re-upload the bytes — otherwise an image dropped by the relay is never
restored and devices keep receiving a dead URL (see `UploadedImageTrustDays` in
the reference module).

##### Image check — `POST /api/v1/images/check`

Asks the relay which images it actually holds, so the accounting system can
repair its own state instead of trusting a local "already uploaded" cache.

- **Auth:** `Authorization: Bearer {license_api_key}`.
- **Body:** `{"image_guids": ["...", "..."]}` — at most 1000 guids per request;
  walk the catalog in batches.
- **Response:** standard envelope; `data` holds:
  ```json
  {
    "checked": 2,
    "present": [{ "image_guid": "...", "image_time": 1700000000000, "size": 51234, "expires_at": "2026-10-06T09:00:00Z" }],
    "missing": ["..."]
  }
  ```
- Everything in `missing` has to be uploaded again via PUT. An image in
  `present` whose `image_time` differs from the file version in the accounting
  system is a stale copy and should also be re-uploaded.
- Images are license-scoped: a guid stored under another license is reported
  missing, never leaked.
- A malformed guid fails the whole batch with 400 — that is a serialization bug
  on the caller side, not a missing image.

The reference module implements this walk in `AV_Common.ImagesRefresh`: check in
batches, re-upload what is gone, then push `image` records to the devices without
`push/complete` (upsert only, no deletions).

Push the records for **every checked product**, not only for the ones re-uploaded.
A `present` answer proves the bytes are on the relay; it says nothing about
whether the device still holds the matching `image` row — it may have been pruned
by an earlier `push/complete` (see the full-sync completeness note above). Since
this push carries no `push/complete`, resending a record the device already has
costs traffic and nothing else, while a record left out stays lost forever.

---

#### Payment Type (`value_id: "payment_type"`)

| Field | Type | Description |
|-------|------|-------------|
| value_id | string | Value: `"payment_type"` |
| payment_type | string | Payment type identifier |
| description | string | Payment type name |
| is_fiscal | number | Fiscal flag (1/0) |
| is_default | number | Default flag (1/0) |

---

#### Discount (`value_id: "discount"`)

Per-client per-product discount rules. Only sent when `complexDiscounts: true` in options. Replaces the simple `Client.discount` field with a priority-based lookup system.

| Field | Type | Description |
|-------|------|-------------|
| value_id | string | Value: `"discount"` |
| client_guid | string | Client identifier (empty string `""` = applies to all clients) |
| item_guid | string | Product or product group identifier (empty string `""` = applies to all products) |
| discount | number | Discount percentage. Negative = discount (price reduction), positive = surcharge (price increase) |

**Wildcard convention:** Empty string `""` in `client_guid` or `item_guid` means "any". This allows defining discounts at different specificity levels.

**Priority resolution on device** (highest to lowest):

The device builds the product's **ancestor chain** — `[product, parent group, grandparent
group, …, ""]`, walking up to 10 levels — then ranks every matching rule by *client
specificity first, ancestor depth second*:

| Priority | client_guid | item_guid | Meaning |
|----------|------------|-----------|---------|
| 1 | exact client | exact product | Product-specific discount for this client |
| 2 | exact client | parent group | Group-level discount for this client |
| 3 | exact client | grandparent group (and further up) | Each level up ranks one step lower |
| 4 | exact client | `""` | Client-wide discount (all products) |
| 5 | `""` | exact product | Product-wide discount (all clients) |
| 6 | `""` | parent group | Group-wide discount (all clients) |
| 7 | `""` | grandparent group (and further up) | Each level up ranks one step lower |
| 8 | `""` | `""` | Global fallback — applies to every client and every product |

The device selects the **best matching** rule by this ranking. If no rule matches, no discount
is applied (0%). Group nesting is **not** limited to one level: a rule on a top-level group
applies to products several levels below it, provided no more specific rule exists.

**Examples:**

```json
[
  { "value_id": "discount", "client_guid": "client-001", "item_guid": "prod-001", "discount": -10.0, "timestamp": 1710583200000 },
  { "value_id": "discount", "client_guid": "client-001", "item_guid": "group-dairy", "discount": -5.0, "timestamp": 1710583200000 },
  { "value_id": "discount", "client_guid": "client-001", "item_guid": "", "discount": -3.0, "timestamp": 1710583200000 },
  { "value_id": "discount", "client_guid": "", "item_guid": "prod-expensive", "discount": 2.0, "timestamp": 1710583200000 }
]
```

In this example:
- Client "client-001" gets 10% off product "prod-001" (negative value = discount, priority 1)
- Client "client-001" gets 5% off all dairy products in group "group-dairy" (priority 2)
- Client "client-001" gets 3% off everything else (priority 3)
- All other clients pay 2% **more** for product "prod-expensive" (positive value = surcharge, priority 4)

**Note:** `item_guid` can reference either a product GUID or a product group GUID (products with
`is_group: 1`). The device follows `group_guid` recursively to build the ancestor chain, so a rule
on any ancestor group matches. A rule with both `client_guid: ""` and `item_guid: ""` is a valid
global default.

---

### Incoming Data Types (Device → 1C)

Retrieved via `GET /api/v1/pull`. The `data_type` field indicates the document type.

#### Order - `data_type: "order"`

The field list below matches what the app actually serializes (`Order.toMap`).
Header flags are sent as integers `1`/`0`; **line-item flags are JSON booleans** (see the
items table). Timestamps are numbers in the app's own epoch base — the reference 1C module
treats `time`/`time_saved` as seconds.

| Field | Type | Description |
|-------|------|-------------|
| type | string | Value: `"order"` |
| guid | string | Document identifier (idempotency / ack key) |
| userID | string | Device/account identifier |
| number | number | Document number |
| date | string | Human-readable date-time (locale-formatted; not machine-parsable) |
| time | number | Created timestamp |
| time_saved | number | Last-saved timestamp (used as the document date by the reference impl) |
| delivery_date | string | Requested delivery date (locale-formatted string) |
| notes | string | Free-text order comment |
| company_guid | string | Company identifier (empty unless companies are exchanged) |
| company | string | Company name |
| store_guid | string | Store/warehouse identifier (empty unless stores are exchanged) |
| store | string | Store name |
| client_guid | string | Client identifier |
| client_id | string | Client code (source: client `code2`) |
| client_description | string | Client name |
| discount | number | Document/client discount, percent |
| discount_value | number | Discount amount (money) |
| next_payment | number | Promised next-payment sum |
| price_type | string | Price-type identifier |
| payment_type | string | `"CASH"` or `"CREDIT"` |
| is_fiscal | number | Fiscal flag (1/0) |
| is_return | number | Return flag (1/0) |
| is_delivery | number | Delivery flag (1/0) |
| is_processed | number | Locally finalized/locked flag (1/0) — device-local meaning, not "accepted by 1C" |
| is_sent | number | Sent flag (1/0) |
| status | string | Display status |
| price | number | Document total sum |
| quantity | number | Total quantity |
| weight | number | Total weight |
| latitude | number | Capture latitude |
| longitude | number | Capture longitude |
| distance | number | Distance to client (m) |
| location_time | number | Location capture timestamp |
| rest_type | string | Balance/stock selector |
| items | array | Array of line items |

**Order Line Item Fields** (`items[]`):

| Field | Type | Description |
|-------|------|-------------|
| order_guid | string | Parent order guid |
| item_guid | string | Product identifier |
| code1 | string | Product code — currently carries the same value as `code2` |
| code2 | string | Product code2 |
| description | string | Product name |
| unit_code | string | Unit — currently the unit **display name**, not a numeric code |
| quantity | number | Quantity |
| weight | number | Line weight |
| price | number | Unit price |
| sum | number | Line sum |
| sum_discount | number | Line discount amount |
| is_demand | boolean | Demand/backorder flag. **JSON `true`/`false`**, not 1/0 — line-item flags are Kotlin `Boolean`, unlike the order header flags |
| is_packed | boolean | Packed flag. **JSON `true`/`false`**, not 1/0 |

---

#### Cash - `data_type: "cash"`

A cash receipt (payment from a client). Header-only, no line items. Field list
matches `Cash.toMap`.

| Field | Type | Description |
|-------|------|-------------|
| type | string | Value: `"cash"` |
| guid | string | Document identifier (idempotency / ack key) |
| userID | string | Device/account identifier |
| number | number | Document number |
| date | string | Human-readable date-time |
| time | number | Timestamp |
| company_guid | string | Company identifier |
| company | string | Company name |
| client_guid | string | Client (payer) identifier |
| client | string | Client name |
| reference_guid | string | Parent/paid document identifier — the `doc_guid` of the debt document the agent linked (see Debt); empty for an advance |
| sum | number | Payment amount |
| notes | string | Notes |
| fiscal_number | number | Fiscal receipt number |
| is_fiscal | number | Fiscal flag (1/0) |

The parent document's presentation (the debt `doc_id`) is stored on the device
for display only and is **not** uploaded — `reference_guid` alone identifies the
parent for the ERP.

---

#### Location history - `data_type: "location"`

| Field | Type | Description |
|-------|------|-------------|
| data | array | Array of coordinate records |

**Coordinate Record Fields:**

| Field | Type | Description |
|-------|------|-------------|
| time | number | Timestamp (milliseconds) |
| accuracy | number | Accuracy value |
| altitude | number | Altitude |
| bearing | number | Direction |
| latitude | number | Latitude |
| longitude | number | Longitude |
| speed | number | Speed |
| distance | number | Distance from previous point |
| provider | string | Provider name |
| point_name | string | Point name |

---

#### Clients Locations - `data_type: "clients_locations"`

| Field | Type | Description |
|-------|------|-------------|
| data | array | Array of coordinate records |

**Record Fields:**

| Field | Type | Description |
|-------|------|-------------|
| client_guid | string | Client identifier |
| client_id | string | Client code (code2) |
| latitude | number | Latitude |
| longitude | number | Longitude |

---

## 1C Implementation Requirements

### What 1C Needs to Implement

1. **REST Client Module** - HTTP client for calling relay server API
2. **Data Composer** - Functions to format catalog/order data as JSON
3. **Data Parser** - Functions to parse incoming documents from JSON
4. **Scheduled Jobs**:
   - Push catalog updates (on change or scheduled)
   - Pull device data (every 5-10 minutes recommended)
5. **Message Queue Handler** - Process incoming documents sequentially

### Processing Flow

```
┌─────────────────────────────────────────────────────────────┐
│                     1C Processing                           │
├─────────────────────────────────────────────────────────────┤
│                                                             │
│  ┌─────────────────┐                                        │
│  │ Catalog Changed │──► Compose JSON ──► POST /push         │
│  └─────────────────┘                                        │
│                                                             │
│  ┌─────────────────┐                                        │
│  │ Scheduled Timer │──► GET /pull ──► Parse JSON ──► Create │
│  │   (5-10 sec)    │                               Documents│
│  └─────────────────┘                                        │
│                                                             │
└─────────────────────────────────────────────────────────────┘
```

## Related Documentation

- [README.md](README.md) - Documentation index and integration overview
- [API_DEVICE_MANAGEMENT.md](API_DEVICE_MANAGEMENT.md) - Device & license lifecycle (register, list, settings, status)
- [archive/](archive/) - Deprecated WebSocket transport specs

---

## Changelog

| Version | Date | Changes |
|---------|------|---------|
| 3.12 | 2026-12-14 | `client_goods_item`: added the required `doc_guid` (1C sale document GUID); a sale is now identified by `client_guid` + `item_guid` + `doc_guid`, so documents with the same date-time no longer overwrite each other. |
| 3.11 | 2026-12-14 | Client: added `debt_control`, `debt_days`, `debt_overdue` (computed by 1C) — shown in the client card, overdue warning in the client list and order header. |
| 3.10 | 2026-12-14 | Added the `clientSalesDays` option: the period of client sales shown in the product picker (default 30). |
| 3.9 | 2026-12-14 | `client_goods_item` redefined as one record per sale (`client_guid`, `item_guid`, `date` in UTC ms, `quantity`); `sort_order`, `no_shipment`, `shipment_*` removed. The app shows the client's sales for the last 30 days in the order product picker and restores the «client's products» filter. |
| 3.8 | 2026-07-27 | Corrected the discount priority table: resolution is a recursive ancestor walk (8 levels incl. a global `""`/`""` rule), not a flat 5-level SQL lookup. Added the missing `notes` field to the order upload table; `watchList` retyped `array` → `string`; documented that line-item `is_demand`/`is_packed` are JSON booleans, not `1`/`0`. |
| 3.7 | 2026-07-27 | Options table regrouped by function (session, general, prices & discounts, orders, clients, companies & stores, location, fiscal) and completed — documented `userId`, `allowReturn`, `printingEnabled`, `setClientPrice`, `defaultClient`, `allowPaymentType`, `defaultPaymentType`, `debugLogsEnabled` and the fiscal group; corrected `clientLocations` → `clientsLocations`. |
| 3.6 | 2026-07-27 | Added order `is_delivery` flag (upload) with the `allowDelivery` option, and the `useDeliveryDate` option gating delivery date visibility; `requireDeliveryDate` is now enforced on save (previously accepted but ignored). |
| 3.5 | 2026-07-24 | Split field-edit gating: added `allowDiscountEdit` option; `allowPriceEdit` now gates the price field only (discount fields gate on `allowDiscountEdit`). |
| 3.4 | 2026-07-24 | Documented `allowPriceEdit` option (manual price editing in the order product picker). |
| 3.3 | 2026-07-07 | Renamed to Data Management API; device ↔ relay transport switched from WebSocket to REST device API; fixed cross-links. |
| 3.2 | 2026-03-24 | Added Discount data type (`value_id: "discount"`) with priority-based lookup, `complexDiscounts` option. |
| 3.1 | 2026-03-16 | Added Sync Modes section: full sync flow, required data types, key options parameters. |
| 3.0 | 2026-03-16 | Fixed data format: flat array with value_id, removed nested catalog_type+items wrappers. Added payment_type. |
| 2.1 | 2025-01-15 | Converted to table format with exact field specifications |
| 2.0 | 2025-01-15 | Rewritten for relay server architecture |
| 1.0 | 2025-01-15 | Initial HTTP service specification |
