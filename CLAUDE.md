# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project Overview

AgentVenta is an Android mobile application for field sales agents and retail points in Ukraine. It enables offline-first order taking, client management, product catalog browsing, cash receipt processing, location tracking, and fiscal receipt generation (Checkbox PRRO integration). The app synchronizes with 1C accounting systems.

**Key Features:**
- Offline-first architecture with bidirectional sync
- Multi-account support (multiple 1C databases)
- Location tracking and map visualization
- Fiscal receipt generation via Checkbox API
- Bluetooth printer support
- Barcode scanner integration
- Product catalog with pricing and stock levels
- Client debt tracking
- Order management with return support

## Build Commands

### Basic Build
```bash
# Clean build
./gradlew clean

# Build debug APK
./gradlew assembleDebug

# Build release APK (minified)
./gradlew assembleRelease

# Build specific flavor
./gradlew assembleStandartDebug
./gradlew assembleBetaDebug
```

### Testing
```bash
# Run unit tests
./gradlew testStandartDebugUnitTest

# Run all unit tests
./gradlew test
```

### Installation
```bash
# Install debug build to connected device
./gradlew installDebug

# Install specific flavor
./gradlew installStandartDebug
./gradlew installBetaDebug
```

### Version Management
Set by hand in `gradle.properties` (`VERSION_MINOR`, `VERSION_PATCH`); nothing auto-increments. `versionName = 3.MINOR.PATCH`:
- MINOR +1 (PATCH back to 0) when features were added since the last Play release;
- PATCH +1 for each release rolled out to Play.

`versionCode = 30000 + MINOR*100 + PATCH` is derived, never set by hand (3.1.0 → 30100); both parts must stay 0..99, the build fails otherwise. The old scheme ended at 3.0.11229 / versionCode 11229.

### Product Flavors
- **standart**: Standard production build (targetSdk 35)
- **beta**: Beta testing build with β suffix (targetSdk 35)

Both flavors support minSdk 24 (Play automatic protection floor), compileSdk 37.2 (maps-utils 8 needs 37.1+), Java 21. (defaultConfig targetSdk is 37; both flavors override to 36 — Play's floor.)

### Build Config Fields
Both debug and release builds expose:
- `WEBSOCKET_API_KEY` — from `local.properties` (relay API key; name retained for compatibility)
- `KEY_HOST` — from `local.properties`

## Architecture

### Clean Architecture (MVVM + Use Cases)

The project follows **Clean Architecture** with four layers:

- **Presentation Layer** (`/presentation/`): Fragments, ViewModels, adapters, UI state
- **Domain Layer** (`/domain/`): Repository interfaces, Use Cases, Result types, domain models
- **Data Layer** (`/data/`): Repository implementations, Room DAOs/entities, Retrofit APIs (1C HTTP + relay REST)
- **Infrastructure Layer** (`/infrastructure/`): Android platform services (location, camera, printer, relay sync worker, remote logging, config)

### MVVM Pattern
- **View Layer**: Fragments with ViewBinding/DataBinding
- **ViewModel Layer**: HiltViewModel-annotated ViewModels with StateFlow/LiveData
- **Domain Layer**: Use Cases encapsulate business logic, return `domain.result.Result<T>`
- **Data Layer**: Repository pattern with Room + Retrofit (1C HTTP + relay REST)

### Domain Layer

#### Use Case Pattern
Base classes in `/domain/usecase/UseCase.kt`:
- `UseCase<P, R>` — interface returning `Result<R>`
- `FlowUseCase<P, R>` — interface returning `Flow<R>`
- `SuspendUseCase<P, R>` — abstract class with error handling and dispatcher
- `FlowUseCaseBase<P, R>` — abstract class with error handling for flows
- `NoParamUseCase<R>` / `NoParamFlowUseCase<R>` — parameterless variants

#### Domain Result Types
Located in `/domain/result/Result.kt`:
- `Result<T>` sealed class: `Success<T>`, `Error(DomainException)`
- `DomainException` sealed class: `NetworkError`, `DatabaseError`, `ValidationError`, `AuthenticationError`, `BusinessError`, `NotFoundError`
- Extension functions: `onSuccess`, `onError`, `map`, `flatMap`

**Note:** There are TWO Result types in the codebase:
- `data.remote.Result` — legacy HTTP sync result (Progress/Success/Error states for Flow<Result>)
- `domain.result.Result<T>` — domain layer result for use cases

#### Current Use Cases
Several classes share one file (not one-file-per-use-case): order create/save/delete/validate/enable-edit live in `SaveOrderUseCase.kt`; the getters in `GetOrdersUseCase.kt`; all cash use cases in `CashUseCases.kt`; all task use cases in `TaskUseCases.kt`. `CopyOrderUseCase`, `GenerateOrderPrintUseCase`, `GetProductDiscountUseCase` have their own files.

**Order:** GetOrdersUseCase, GetOrderUseCase, GetOrderWithContentUseCase, CreateOrderUseCase, SaveOrderUseCase, ValidateOrderUseCase, DeleteOrderUseCase, EnableOrderEditUseCase, CopyOrderUseCase, GenerateOrderPrintUseCase, GetProductDiscountUseCase
**Cash:** CreateCashUseCase, SaveCashUseCase, ValidateCashUseCase, DeleteCashUseCase, EnableCashEditUseCase
**Task:** CreateTaskUseCase, SaveTaskUseCase, ValidateTaskUseCase, DeleteTaskUseCase, MarkTaskDoneUseCase

### Dependency Injection (Hilt)

**Module Locations:** `/di/` package

**GlobalModule** (`SingletonComponent`):
- AppDatabase (Room)
- SharedPreferences
- Glide RequestManager
- GeocodeHelper
- ImageLoadingManager (GlideImageLoadingManager)
- UtilsInterface

**CoroutineModule** (`SingletonComponent`):
- `@IoDispatcher` Dispatchers.IO qualifier

**ResourceProviderModule** (`SingletonComponent`):
- ResourceProvider → ResourceProviderImpl binding

**NetworkModule** (`SingletonComponent`):
- OkHttpClient with HttpAuthInterceptor + TokenRefresh authenticator (direct-1C HTTP)
- Retrofit.Builder with GsonConverterFactory + HttpClientApi service
- `@RelayClient` OkHttpClient/Retrofit + RelayApi (relay device REST; no auth interceptor, longer timeouts, Bearer `apiKey:deviceUuid` per call)
- `@DebugLogClient` OkHttpClient/Retrofit + DebugLogApi (relay debug-log upload; same Bearer auth, no interceptor)
- TokenManager → TokenManagerImpl
- ApiKeyProvider
- Gson instance

**DomainModule** (`SingletonComponent + ViewModelComponent + ServiceComponent`):
- All DAO providers (from AppDatabase)
- `RepositoryBindModule`: Binds all repository interfaces to implementations:
  OrderRepository, UserAccountRepository, ProductRepository, ClientRepository,
  NetworkRepository, LogRepository, DataExchangeRepository, CashRepository,
  CommonRepository, TaskRepository, LocationRepository, FilesRepository, DebugLogRepository

**RepositoryModule** (`ViewModelComponent`):
- DocumentRepository<Order> → OrderRepositoryImpl
- DocumentRepository<Cash> → CashRepositoryImpl
- DocumentRepository<Task> → TaskRepositoryImpl

**UseCaseModule** (`ViewModelComponent`, `@ViewModelScoped`):
- Order, cash and task use cases — 20 of the 21. `GenerateOrderPrintUseCase` has **no** provider here; it reaches `OrderViewModel` through its own `@Inject constructor`

**PrintModule** (`SingletonComponent`):
- BluetoothAdapter (nullable, from BluetoothManager)

**Qualifiers** (`/di/Qualifiers.kt`):
- `@RelayClient` — OkHttpClient/Retrofit for relay device REST sync (status/pull/ack/upload), longer timeouts
- `@DebugLogClient` — OkHttpClient/Retrofit for POSTing debug logs to the relay

**Scope Strategy:**
- Singleton: Database, network clients, preferences, utilities, relay sync, logging
- SingletonComponent + ViewModelComponent + ServiceComponent: DAOs and repository bindings (available across all scopes)
- ViewModelComponent: DocumentRepository<T> providers, use cases (`@ViewModelScoped`)

### Database (Room)

**Database:** AppDatabase (version 36)

**Key Entity Categories:**
- **Documents**: Order, Cash, Task (with isSent, isProcessed flags)
- **Catalogs**: Product, Client, Company, Store, PaymentType, PriceType
- **Content**: OrderContent (order lines)
- **Financial**: Debt, Rest (stock levels), ProductPrice, Discount
- **Location**: LocationHistory, ClientLocation
- **Media**: ProductImage, ClientImage (with isLocal flag for sync)
- **System**: UserAccount, LogEvent, DebugLogEntry (`debug_log_entries`, remote debug-log queue)

**DAOs (15):** OrderDao, ProductDao, ClientDao, LocationDao, UserAccountDao, LogDao, DataExchangeDao, DiscountDao, TaskDao, CashDao, CommonDao, CompanyDao, StoreDao, RestDao, DebugLogDao

**UserAccount Fields (current):**
guid, is_current, extended_id, description, license, data_format, db_server, db_name, db_user, db_password, token, options, relay_server, use_websocket

`data_format` is the transport discriminator (`HTTP_service` → direct-1C; anything else → relay REST). `use_websocket` is a **legacy** column, retained only as the settings auto/manual switch state (WebSocket transport was removed) — see `UserAccount.syncTransport()` / `isRelayRest()`.

**Multi-Account Architecture:**
Most entities use `db_guid` in composite primary keys. Each UserAccount represents a connection to a different 1C database. Current account marked with `is_current=1`. DAOs automatically filter by current account.

**Primary Key Patterns (important nuance):**
- **Composite `db_guid` PKs**: Product, Client, Task, Company, Store, PriceType, PaymentType, ProductPrice, ProductImage, ClientImage, ClientLocation, Rest, Debt, Discount, ClientSale (`client_sales`: db_guid, client_guid, item_guid, doc_guid)
- **Autoincrement `_id` PKs**: Order, Cash, OrderContent, LocationHistory, LogEvent — these have `db_guid` as a regular indexed field, NOT part of the primary key
- **Single PK**: UserAccount (guid only — its guid IS the `db_guid` for other tables)

**Migration Strategy:**
Manual migrations defined: MIGRATION_13_14 through MIGRATION_35_36. Schema location: `app/schemas/`

Key migrations since v20:
- **20→21**: Added performance indexes on orders, clients, products, order_content tables
- **21→22**: Added `relay_server` field to UserAccount for WebSocket support
- **22→23**: Added `sync_email` field to UserAccount
- **23→24**: Added `use_websocket` flag to UserAccount (default: 1)
- **24→25**: Removed `sync_email` column (table recreation)
- **25→26**: Added `discounts` table for complex discount system (PK: db_guid, client_guid, product_guid)
- **26→27**: Added `debug_log_entries` table (remote debug-log queue) + indexes on `sent`, `timestamp`
- **27→28**: Data-only — migrate `data_format='WebSocket_relay'` accounts to `REST_relay`
- **28→29**: Data-only — normalize every non-`HTTP_service` account to `REST_relay` (WebSocket transport removed)
- **29→30**: Added `group_name`/`group_sum` to `debts` for debt-list grouping
- **30→31**: Added `reference` column to `cash` (parent-document presentation text)
- **31→32**: Added `is_delivery` column to `orders` (delivery flag)
- **32→33**: Added `fiscal_state` column to `orders` (fiscal registration progress, local only)
- **33→34**: Added `client_sales` table (`client_goods_item`, one row per sale; picker shows the last `clientSalesDays` days)
- **34→35**: Added `debt_control`, `debt_days`, `debt_overdue` to `clients` (1C-computed debt control flags)
- **35→36**: `client_sales` dropped and recreated with `doc_guid` in the PK (cache, refilled by the next sync)

### Repository Pattern

**Base Interface:** `DocumentRepository<T>` for generic document operations (Order, Cash, Task) — methods: getDocument, newDocument, getDocuments, updateDocument, deleteDocument, getDocumentListTotals.

**Specific Repository Interfaces** (in `/domain/repository/`):
- **OrderRepository**: Extends DocumentRepository<Order> + order-specific operations (content, pricing, company/store)
- **CashRepository**: Cash-specific operations
- **TaskRepository**: Task-specific operations
- **ClientRepository**: Client catalog browsing, search
- **ProductRepository**: Product catalog with filtering, stock levels
- **NetworkRepository**: Data synchronization (differential and full)
- **LocationRepository**: GPS tracking history
- **UserAccountRepository**: Account management with Flow-based current account
- **DataExchangeRepository**: Sync data transformation between Room entities and network models
- **LogRepository**: Logging operations
- **DebugLogRepository**: Queue of `DebugLogEntry` rows drained to the relay by `RemoteLogUploader`
- **FilesRepository**: File operations (images, cache)
- **CommonRepository**: Cross-cutting queries (payment types, price types, companies, stores)

Relay REST sync (`RelaySyncClient`) and 1C HTTP sync (`NetworkRepositoryImpl`) are both concrete in `/data/repository/` — there is no `WebSocketRepository` interface anymore.

**Location:** Interfaces in `/domain/repository/`, implementations in `/data/repository/` and `/infrastructure/location/`

### Presentation Layer

#### Base ViewModels
- **DocumentViewModel<T>** (`/presentation/common/document/`): Base ViewModel for Order/Cash/Task with StateFlow-based document observation, CRUD operations via DocumentRepository<T>, and EventChannel for one-time UI events
- **DocumentListViewModel<T>** (`/presentation/common/document/`): Base list ViewModel with filtering and date-based queries
- **SharedViewModel** (`/presentation/common/viewmodel/`): Cross-fragment state sharing for document GUID selections, barcode scans, progress messages, image loading, file operations
- **AccountStateViewModel** (`/presentation/common/viewmodel/`): Exposes account state (current account, options, price types, payment types, companies, stores) via StateFlows from AccountStateManager singleton
- **AccountStateManager** (`/presentation/common/viewmodel/`): Singleton managing reactive account state, shared across ViewModels
- **SyncManager** (`/presentation/common/viewmodel/`): Manages sync state and operations

#### Feature ViewModels
Order: OrderViewModel, OrderListViewModel
Cash: CashViewModel, CashListViewModel, ParentDocumentListViewModel
Task: TaskViewModel, TaskListViewModel
Client: ClientViewModel, ClientListViewModel, ClientImageViewModel
Product: ProductViewModel, ProductListViewModel, ProductImageViewModel
Maps: ClientsMapViewModel, LocationHistoryViewModel
Settings: SyncViewModel, UserAccountViewModel, UserAccountListViewModel, OptionsViewModel
Other: DebtViewModel, FiscalViewModel, LogViewModel, PrinterViewModel, PickerViewModel, LocationPickupViewModel
Company/Store: ListViewModel (shared name, separate packages)

#### UI State
- `UiState` (`/presentation/common/viewmodel/UiState.kt`): UI state management
- `SharedParameters` (`/presentation/common/viewmodel/SharedParameters.kt`): Shared parameter definitions
- `DocumentEvent` / `EventChannel`: One-time event delivery pattern
- `ImageLoadingManager` interface with `GlideImageLoadingManager` implementation

### Network Layer

**API Service:** HttpClientApi (Retrofit) at `/data/remote/api/`

**Endpoints:**
- `GET check/{id}` - Token validation/refresh
- `GET get/{type}/{token}{more}` - Data download with pagination. Types: `clients`, `goods`, `debts`, `payment_types`, `companies`, `stores`, `rests`, `images`, `clients_locations`, `clients_directions`, `clients_goods`, `discounts`
- `POST post/{token}` - Document upload
- `GET document/{type}/{guid}/{token}` - Document content fetch
- `GET print/{guid}` - PDF receipt generation

**Authentication** (`/data/remote/interceptor/`):
- HttpAuthInterceptor: Adds Basic Auth headers from UserAccount credentials
- TokenRefresh: Automatic token renewal on 401/403 responses

**Token Management** (`/data/remote/`):
- TokenManager interface + TokenManagerImpl: Manages token lifecycle with UserAccountRepository

**HTTP Sync Models** (`/data/remote/`):
- `Result` sealed class: Progress/Success/Error for sync Flow tracking (used by both transports)
- `SyncStats`: per-run `sent`/`received` counters (see Sync Result Notifications)
- `SendResult`: Upload result handling
- `HttpClient`: HTTP client wrapper

**Relay REST Layer** (replaced the removed WebSocket transport):
- **API** (`/data/remote/api/RelayApi.kt`): `GET api/v1/device/status`, `GET api/v1/device/pull`, `POST api/v1/device/ack`, `POST api/v1/device/upload`
- **Engine** (`/data/repository/RelaySyncClient.kt`, `@Singleton`): `checkApproval` → status, `pullCatalog` → pull + ack, `uploadDocuments` → upload. Saves catalog + runs stale-row cleanup off the 1C `batch_complete` timestamp, mirroring the old WebSocket path.
- **Worker** (`/infrastructure/relay/RelayRestSyncWorker.kt`, `@HiltWorker`): periodic background sync for relay accounts; no-ops for direct-1C/demo. WorkManager 15-min floor.
- **Auth**: `Bearer <apiKey>:<deviceUuid>` header per call (no interceptor). `ApiKeyProvider` (`/infrastructure/config/`) exposes the relay API key from BuildConfig (`webSocketApiKey`, legacy name).
- DTOs in `/data/remote/dto/`: RelayStatusData, RelayAckRequest, RelayUploadRequest, RelayUploadDocument.

**Remote Debug Logging** (`/infrastructure/logger/RemoteLogUploader.kt`):
- Drains `DebugLogRepository` (`debug_log_entries` table) to the relay's `POST api/v1/device/logs` via `DebugLogApi`, using the `@DebugLogClient` client and the same Bearer auth.
- Enabled by `DebugLogToggle`: local `debug_logs_force_enabled` OR the `debugLogsEnabled` server option. Upload is identical in both connection modes; the option arrives via `GET check` at the next manual sync (direct-1C) or via pull within ~15 min (relay).
- The uploader must not log through `Logger` (feedback loop through `RemoteLogSink`); it writes its own failures to `LogRepository` only.

**Sync Strategy (direct-1C HTTP mode, `HTTP_service`, manual):**
1. **Full Sync**: Download all catalogs (clients, goods, debts, payment_types, companies, stores, rests, images, discounts) based on UserOptions. Optional catalogs added to sync queue conditionally (e.g., `discounts` only when `complexDiscounts=true`, `companies` only when `useCompanies=true`). Cleans old data via timestamp comparison.
2. **Differential Sync**: Upload unsent documents (orders, cash, images, locations), receive sync results.

**Sync Strategy (relay REST mode, everything else, automatic):**
1. **Upload**: `RelaySyncClient.uploadDocuments` POSTs unsent documents (orders, cash, images, locations) to `api/v1/device/upload`.
2. **Catalog Pull**: `pullCatalog` GETs pushed catalog data (including discounts) from `api/v1/device/pull`, then `POST api/v1/device/ack`. Each data element carries a `value_id` (e.g. `"discount"`, `"item"`, `"client"`) and a UTC-ms 1C `timestamp`. Data routes to the correct loader via `DataExchangeRepository.saveData()` by `value_id`.
3. **Batch Complete / Cleanup**: 1C stamps a `batch_complete` timestamp `T`; the app deletes local catalog rows where `timestamp < T`, removing items not refreshed this batch (discounts included).

**Progress Tracking:** Flow<Result> with Progress/Success/Error states (`data.remote.Result`).

### Navigation

**Pattern:** Single Activity (MainActivity) with NavHostFragment

**Navigation Graph:** `/res/navigation/navigation.xml`

**Start Destination:** OrderListFragment (main screen)

**Safe Args:** Enabled for type-safe argument passing between fragments

**Main Navigation Flows:**
- Order management: OrderList → Order → ProductList/ClientList → Fiscal
- Client management: ClientList → Client → ClientInfo/ClientDebts/ClientImage/Order/Cash/Camera/Location
- Product browsing: ProductList (recursive for groups) → Product → ProductImage
- Settings: SettingsFragment → Sync/UserAccountList/UserAccount/Options/ScannerSettings/ScannerTest/ApplicationSettings/PrinterSettings
- Maps: ClientsMap, LocationHistory
- Picker: PickerFragment (reusable selection UI for price types, payment types, etc.)
- Company/Store: CompanyList, StoreList
- Logger: LogFragment

### Key Business Logic Areas

#### Multi-Account System
Each UserAccount represents a connection to a 1C database with its own data partition. Switch accounts via `is_current=1` flag. All DAOs filter by current account automatically. Sync transport is decided by `data_format` (`HTTP_service` → direct-1C manual; anything else → relay REST automatic); the legacy `use_websocket` flag is now just the settings auto/manual switch state.

#### License Number Usage (IMPORTANT)
**License numbers are used on the backend to identify 1C bases, NOT for device authorization.**

**Architecture:**
- Backend Server: Maintains mapping `device_uuid → license_number → 1C_base`
- License numbers identify which 1C accounting database to use
- Device UUIDs (UserAccount.guid) identify individual devices/accounts

**Android App Behavior:**
- **Receives** license number from backend in UserAccount.options
- **Stores** license in `UserAccount.license` field (for display/reference only)
- **Displays** license number in settings UI (read-only)
- **Does NOT send** license number for authentication/authorization
- **Relay connections**: authenticated by the `Bearer <apiKey>:<deviceUuid>` header (device UUID), NOT license

**Backend Behavior:**
- Links device UUIDs to license numbers server-side
- Uses license numbers to route data to/from correct 1C database
- Validates device access by checking if device UUID is linked to valid license

**Key Point:** Never use `UserAccount.license` for authorization. It's metadata received from backend for display purposes only.

#### Offline-First Sync
All data stored locally in Room. Documents created offline marked with `isSent=0`. Sync uploads unsent documents via direct-1C HTTP or relay REST.

**Direct-1C HTTP mode (`HTTP_service`, manual):** App pulls catalog data from the 1C server, stamps items with a local timestamp, cleans up stale data after download completes.

**Relay REST mode (everything else, automatic):** Catalog data is prepared by 1C and pulled by the app from the relay (`GET api/v1/device/pull` + `POST ack`). 1C generates a UTC-ms timestamp, embeds it in every data element, and marks a `batch_complete` timestamp `T`. The app saves items with the 1C timestamp and cleans up with `DELETE WHERE timestamp < T`. `RelaySyncClient` performs both the save and the cleanup.

**Relay Infrastructure:**
- `RelaySyncClient` (`@Singleton`, `/data/repository/`): the data-exchange engine — status/pull/ack/upload over `RelayApi`, plus catalog save + stale-row cleanup.
- `RelayRestSyncWorker` (`@HiltWorker` CoroutineWorker, `/infrastructure/relay/`): periodic background sync for relay accounts (WorkManager 15-min floor; exponential backoff). No-ops for direct-1C/demo accounts. Sub-15-min freshness would need an FCM doorbell (deferred).

#### Sync Result Notifications
`SyncNotifier` (`@Singleton`, `/infrastructure/notification/`) posts a system notification with the outcome of each sync run. Loudness depends on the account's connection mode:
- **Automatic (relay REST, `isRelayRest()`):** background syncs are unattended, so the notification fires **only when data actually moved** (`sent + received > 0`); silent runs and transport errors stay in the log.
- **Manual (direct 1C, `HTTP_service`):** the user triggered the sync, so **every** outcome is reported — counts, "no new data", and errors.

**Counters:** `SyncStats` (`/data/remote/`) holds two ordered maps — `sent` keyed by document type, `received` keyed by `value_id`. It is created by whoever starts the run (`NetworkRepositoryImpl.updateAll/updateDifferential` wrap the flow in `withSyncNotification()`; `RelayRestSyncWorker` calls `notifyResult` directly) and threaded through the transport. `DataExchangeRepository.saveData()` returns per-`value_id` saved counts (no longer logs a line per batch — the noisy `saved <type>: N` lines were removed). The notifier emits one summary line to the log and the same text to the shade, e.g. `Sent: orders 2; Received: products 253, prices 753`. Type labels are localized `sync_type_*` strings; unknown ids fall through to the raw `value_id`.

**Channel:** `sync_results_v2`, `IMPORTANCE_DEFAULT` (sound + vibration). Channel importance is immutable after creation, so the id carries a version suffix — bump it to change the level. Gated by `POST_NOTIFICATIONS`; `MainActivity` requests it on API 33+, and `SyncNotifier` silently no-ops if denied.

#### Document-Content Pattern
Orders use header-lines structure: Order (header) + OrderContent (lines). Cascade delete operations. Totals calculated via DAO aggregations with real-time Flow<DocumentTotals>.

#### Order Header Flags
Three boolean-ish `Int` columns on `orders`, each gated by its own server option and each disabled once
`isProcessed > 0`. All are rendered in `OrderPageTitle` and uploaded by `Order.toMap()`:

| Column | Option gate | Upload key | Notes |
|--------|-------------|------------|-------|
| `is_return` | `allowReturn` | `is_return` | Also drives the order-list icon, print title, and Checkbox receipt lines |
| `is_delivery` | `allowDelivery` | `is_delivery` | Added in migration 31→32; 1C creates the delivery request from it |
| `is_fiscal` | — | `is_fiscal` | Set by the fiscal flow, not user-toggled |

The delivery **date** (`delivery_date`) is separate from the delivery flag: `useDeliveryDate` shows the
field, `requireDeliveryDate` makes it mandatory (enforced in `ValidateOrderUseCase`) and also shows it, so a base that sends only `requireDeliveryDate` can still save orders.

#### Cash Parent Document
A cash receipt can be linked to one of the client's debt documents (the document being paid). No dedicated selectable flag exists — **selectability = `is_total=0 AND (has_content=1 OR sum>0)`**: any document the client still owes on, plus explicitly content-flagged docs; prepayment/credit lines (`sum<0`, `has_content=0`) are excluded. (`has_content` alone was insufficient — some bases, e.g. Rich Hills, send real invoices with `has_content=0`.) The picker (`ParentDocumentListFragment` + `ParentDocumentListViewModel`, `/presentation/features/cash/`) reuses the client debt list infra (`ClientDebtsAdapter`, `withGroupHeaders`) and queries `ClientDao.getSelectableClientDebts` (client + rule above + optional company match) via `ClientRepository.getSelectableDebts`.

On selection: `Cash.referenceGuid` ← `debt.docGuid` (the ERP identifier, **uploaded** in `Cash.toMap()` under `reference_guid` — pre-existing field), and `Cash.reference` ← `debt.docId` (human-readable presentation, **display-only, not uploaded**; column added in migration 30→31). `CashFragment` opens the picker from the `doc_parent_document` field (guards: client required, disabled when sent) via `SharedViewModel.selectParentDocumentAction`. Legacy cash rows with only a GUID display `referenceGuid` as a fallback. Contract documented in `docs/API_DATA_MANAGEMENT.md` (Debt + Cash sections).

#### Discount System

Two discount modes controlled by `UserOptions.complexDiscounts` (default: `false`):

**Simple Mode (complexDiscounts = false):**
- `Client.discount` value is copied to `Order.discount` when client is selected via `Order.setClient()`.
  Note this copy is **unconditional** — it happens in both modes; only the per-line lookup is gated
- `OrderContent.discount` stays 0 — line sums are `price × quantity`
- Discount is stored at order header level only

**Complex Mode (complexDiscounts = true):**
- Uses `discounts` table synced from 1C with priority-based per-product per-client discount lookup
- Discount is a **percentage** (negative = discount/price reduction, positive = surcharge/price increase)
- Applied automatically when adding products to orders (`OrderViewModel.onProductClick()`)
- Also recalculated when price type changes (`OrderRepositoryImpl.recalculateContentPrices()`)
- NOT applied when copying from previous orders (those are historical snapshots)

**Discount Table Structure:**
```
Table: discounts
PK: (db_guid, client_guid, product_guid)
Fields: discount (REAL, percentage; negative = discount, positive = surcharge), timestamp (INTEGER)
Convention: empty string "" = wildcard (any client / any product)
```

**Lookup Priority** — resolved in Kotlin by `DiscountResolver` (`/extensions/DiscountResolver.kt`),
**not** in SQL. The resolver first builds the product's ancestor chain
(`[product, parent group, grandparent group, …, ""]`, walking up at most 10 levels as a
circular-reference guard), fetches every candidate rule in one query, then ranks them by client
specificity first and ancestor depth second:

| Priority | client_guid | product_guid | Meaning |
|----------|------------|-------------|---------|
| 1 (highest) | exact client | exact product | Product-specific for this client |
| 2 | exact client | parent group | Group-level for this client |
| 3 | exact client | grandparent group (and up) | One step lower per level |
| 4 | exact client | "" (empty) | Client-wide discount |
| 5 | "" (empty) | exact product | Product-wide for all clients |
| 6 | "" (empty) | parent group | Group-wide for all clients |
| 7 | "" (empty) | grandparent group (and up) | One step lower per level |
| 8 (lowest) | "" (empty) | "" (empty) | Global fallback for every client and product |
| — | — | — | No match → no discount (0.0) |

**Key Implementation Details:**
- `DiscountDao.getMatchingDiscounts(dbGuid, clientGuid, ancestors)` — returns **all** candidate rules
  (`client_guid IN (:clientGuid,'')` × `product_guid IN (:ancestors)`); no `ORDER BY`, no `LIMIT`.
  There is no `getDiscount()` method.
- `DiscountResolver.pickBest` ranks with `minByOrNull { clientPriority * 10000 + productPriority }`,
  where `productPriority` is the index in the ancestor chain.
- `DiscountDao.getProductGroupGuid()` — one lookup per level while building the chain.
- `GetProductDiscountUseCase` — thin wrapper; `Params` is `(dbGuid, clientGuid, productGuid)` only.
  It does **not** take a `groupGuid` — the resolver derives the whole hierarchy itself.
- `OrderContent.discount` stores the **monetary adjustment** (not percentage): `lineSum × discountPercent / 100` (negative = price reduced, positive = price increased)
- `OrderContent.sum` = `calculateLineSum(price, quantity) + discount` (adding negative discount reduces the sum)
- `DocumentTotals.discount` = SUM of all `OrderContent.discount` values
- `Order.discountValue` stores the total discount amount across all lines
- Product groups identified by `Product.isGroup = 1`, linked via `Product.groupGuid`. The hierarchy is walked **recursively** (up to 10 levels) — a rule on a top-level group reaches products nested well below it

**Fiscal receipts:** `buildReceipt` (`/presentation/features/fiscal/checkbox/ReceiptBuilder.kt`) sends each line's adjustment as a `DISCOUNT` or `EXTRA_CHARGE` in `VALUE` mode, in kopecks, derived from `price × quantity` vs `OrderContent.sum` rather than the `discount` field. Rounding differences go onto the last adjusted line so the lines add up exactly to `Order.price`. The header `Order.discount` is not sent: it does not change the order total. The kopeck unit is not in the API spec; it was confirmed on a test cash register.

**Field-edit gating (two independent server flags):**
- `UserOptions.allowPriceEdit` — gates the price field (`editPrice`) in `PickerFragment`.
- `UserOptions.allowDiscountEdit` — gates the discount fields (`editDiscountPercent`, `editDiscountPrice`); effective only when `complexDiscounts` is also on (`canEditDiscount = complexDiscounts && allowDiscountEdit`).
- Both default `false`, are display-only checkboxes in `OptionsFragment`, and round-trip through `UserOptions.toJson()` / `UserOptionsBuilder`.

**Sync:** Discount data synced as `DATA_DISCOUNT = "discount"` constant. Direct-1C HTTP mode: added to sync queue when `complexDiscounts` enabled. Relay REST mode: handled automatically via `DataExchangeRepository` routing. Cleanup follows standard timestamp-based pattern.

#### Client Sales in the Product Picker
`client_goods_item` (option `clientsProducts`) = one sale: client_guid, item_guid, doc_guid (1C sale document, required), date (UTC ms), quantity → `client_sales` (`ClientSale`), PK `(db_guid, client_guid, item_guid, doc_guid)` — date is not a key (1C second precision), only window + order (date, then doc_guid), timestamp cleanup like other catalogs. When the picker runs for an order with a client (`SharedParameters.clientGuid`, set by `OrderFragment`), `ProductRepositoryImpl.getProducts` combines the product list with `ProductDao.getClientSales` for the last `UserOptions.clientSalesDays` days (server option, missing/0 → 30; window computed on device from the current date, `extensions/ClientSales.kt`) into `LProduct.clientSales` — e.g. `2 · 4`, shown in `goods_select_list_item`. The menu item `client_goods` (visible with the option and a client) sets `clientProducts` → SQL `clientOnly` filter: flat list of products sold in the window. Not shown in the catalog (no document).

#### Client Debt Control
1C sends `debt_control`, `debt_days`, `debt_overdue` (numbers, missing = 0) on `client`; the app only displays them, never recalculates. `ClientInfoFragment` shows the three lines only when control or overdue is set (bases without control would otherwise show "No" everywhere). `debt_overdue = 1` → red warning «Прострочена заборгованість, N дн.» (`presentation/features/client/ClientDebtControl.kt`) in the client list row and the order header (`OrderViewModel.client` → `OrderPageTitle`). Orders are not blocked.

#### Location Tracking
Foreground-only GPS tracking via `LocationTracker` (`@Singleton`, in-process — not a service). Requests updates from `FusedLocationProviderClient` at 10-second intervals while `MainActivity` is started; stops in `onStop`. Filtering by accuracy threshold and minimum distance. History stored in LocationHistory table. Addresses resolved via GeocodeHelper interface (GeocodeHelperImpl using Geocoding API).

**No background tracking.** The app intentionally does **not** declare `FOREGROUND_SERVICE` / `FOREGROUND_SERVICE_LOCATION` and does not run a foreground service for location. This avoids the Play Console "Location in background" declaration/review requirement. Tracking is gated by `UserOptions.locations` and `ACCESS_FINE_LOCATION` runtime permission, and only runs while the user has the app in the foreground.

**Location Constants:**
- LOCATION_MIN_ACCURACY: Max acceptable GPS error
- LOCATION_MIN_DISTANCE: Min distance between tracked points

#### Fiscal Receipt Integration
Checkbox PRRO system integration for Ukrainian fiscal compliance. Saving an order with `isFiscal=1` registers a receipt whose id is the order guid. The cashier session and shift are set up on `FiscalFragment` and live in memory only (`Checkbox`, held by the activity-scoped `FiscalViewModel`).

**Only an explicit server answer changes state.** A timeout, dropped connection or 5xx says nothing about the server side, so it never clears the session or shift and never counts as "receipt not created". A POST goes out only after the GET on that id returned 404.

Some server behaviour is not in the API spec and was established on a test cash register: a missing receipt is `404` (`base.not_found`), a repeated id is `400` (`receipt.already_exists`), `GET cashier/shift` with no shift is `200` with a `null` body, and `has_shift` in `cash-registers/info` is unreliable (use `cashier/shift`). A register is tied to the first `X-Device-ID` it sees: any other id gets `409 base.device_id`, and signing out does not release it, so never call the API for a register with an id other than its `fiscalDeviceId`. `CheckboxLiveTest` re-checks all this against the real API; it needs `CHECKBOX_PIN`, `CHECKBOX_LICENSE` and `CHECKBOX_DEVICE_ID` in `local.properties`, runs only with `CHECKBOX_LIVE=1`, and refuses a register that is not `is_test`.

`Order.fiscalState` (`OrderFiscalState`) tracks each order; anything but `NONE` makes it non-editable (`isFiscalLocked()`):

| State | Meaning | Way out |
|-------|---------|---------|
| `NONE` | No receipt sent, or the server explicitly refused the request (4xx) or reported none exists | Normal editing |
| `PENDING` | Set **before** the POST; outcome unknown (lost response, 5xx, still `CREATED` after the 90 s poll limit) | Checked once when the order is opened with a live session, or by pressing Save |
| `REGISTERED` | `DONE`; `is_processed=1` set in the same UPDATE by the service itself, so it holds even if the screen is gone | Terminal |
| `FAILED` | Receipt status `ERROR`/`CANCELLATION`/`CANCELLED`; its id cannot be reused, order is not processed | Copy it (swipe left in the list): `CopyOrderUseCase` carries content and totals only for this state, under a new id. May also be deleted |

Service receipts (cash in/out) belong to no order, so their id and sum are kept in prefs until the outcome is known, and a new one is refused while the previous is unresolved.

**Offline scope:** only the case where the device reaches Checkbox and Checkbox has lost the tax service (ДПС). Checkbox then issues receipts from its reserve numbers and sends them later on its own; the app just shows `offline_mode` and tells the cashier when a receipt has `is_created_offline`. With no connection to Checkbox, fiscal orders cannot be processed. `go-offline`, `go-online`, `sell-offline` and the offline-code endpoints are deliberately unused.

`OperationResult.orderGuid` ties a result to its order: fiscal calls outlive the screen and the shared LiveData replays, so `OrderFragment` consumes each result once and ignores other orders' results.

**Fiscal Options:** Provider ID, Device ID, Cashier PIN stored in UserAccount.options.

#### User Options System
Server-controlled feature flags in UserAccount.options JSON. Parsed to UserOptions data class. Controls UI visibility and features: locations tracking, image loading, company/store selection, fiscal provider, complex discounts, etc.

Adding an option requires four edits, all mechanical: the field in `UserOptions`, a `json.put` in
`UserOptions.toJson()`, an `optionsMap.getBoolean/getString` in `UserOptionsBuilder`, and an
`addCheckBox`/`addText` row in `OptionsFragment` (display-only — the screen never writes). Then document
it in `docs/API_DATA_MANAGEMENT.md` (Options table, grouped by function) and, if the reference 1C module
should send it, in `example-1C/AV_Common.bsl`.

**An option that is parsed but never read is invisible dead weight** — `requireDeliveryDate` sat that way
for a long time. Grep the new field name after wiring it and confirm there is a consumer.

#### Local Application Settings
Device-local preferences live in `SharedPreferences`, defined in `res/xml/pref_general.xml` and shown by
`ApplicationSettingsFragment`. They are **not** synced and are independent of `UserOptions`.

The plumbing is: key in `pref_general.xml` → read once in `SharedViewModel`'s init block into
`SharedParameters` → consumed by fragments via `sharedParamsFlow` / `sharedParams`. Live edits also need a
branch in `ApplicationSettingsFragment.onSharedPreferenceChanged`, otherwise the change only takes effect
on next launch.

Current keys and their consumers:

| Key | Consumer |
|-----|----------|
| `show_rests_only` | `SharedParameters.restsOnly` → product list filter |
| `sort_by_name` | `SharedParameters.sortByName` → product list ordering |
| `highlight_goods_in_order` | `SharedParameters.highlightOrderedItems` → `ProductListAdapter` accent for ordered products and their groups |
| `item_editor_short_screen` | `SharedParameters.briefItemEditor` → `PickerFragment` hides price list + stock/package rows |
| `default_item_quantity` | `SharedParameters.defaultQuantity` → `PickerFragment` prefills quantity for products not yet in the document |
| `ignore_sequential_barcodes` | `SharedParameters.ignoreBarcodeReads` → barcode handling in `OrderViewModel` |
| `debug_logs_force_enabled` | `DebugLogToggle` (`Constants.PREF_DEBUG_LOGS_FORCE_ENABLED`) |
| `websocket_idle_interval_minutes` | `RelayRestSyncWorker` reschedule (legacy name) |

Keys **not** in any `PreferenceScreen` — driven by custom UI and read directly, not via
`SharedParameters`:

- Bluetooth printer: `printer_address`, `bluetooth_print_enabled`, `auto_print`, `print_area_width`,
  `use_in_fiscal_service` (`PrinterViewModel`)
- Webhook printer: `webhook_print_enabled|url|method|use_auth|username|password` (`WebhookPrintService`)
- Relay cleanup checkpoint: `pending_cleanup_timestamp`, `pending_cleanup_account` (`RelaySyncClient`)
- Unresolved service receipt: `fiscal_pending_service_id`, `fiscal_pending_service_value` (`Checkbox`)
- Scanner: a **separate** prefs file `scanner_settings` holding `keystroke_timeout`,
  `min_barcode_length`, `terminator_key`, `prefix_to_strip`, `suffix_to_strip` (`ScannerSettings`)

**Caution:** preferences in this area have repeatedly been defined in XML with no Kotlin reader —
purely decorative switches. `use_returns_switch` and `use_package_mark` were removed for that reason
(their equivalents are the `allowReturn` / `usePackageMark` server options). When touching this file,
verify each key is actually read.

There are exactly **two** preference XML resources left: `pref_general.xml`
(`ApplicationSettingsFragment`) and `preference.xml` (`SettingsFragment`, the settings menu).
A third, `pref_options.xml`, was deleted — nothing ever inflated it, because `OptionsFragment` builds
its screen programmatically from `UserOptions`. Do not recreate it: server options belong in
`UserOptions`, not in a `PreferenceScreen`.

#### SharedViewModel Pattern
Cross-fragment state sharing for document GUID selections, barcode scans, progress messages. Provides image loading via ImageLoadingManager, file operations via FilesRepository, and action callbacks for client/product selection.

**AccountStateManager** (singleton) centralizes reactive account state (current account, options, price/payment types, companies, stores) — exposed through AccountStateViewModel for fragments that need account state without depending on SharedViewModel.

#### Barcode Scanner Integration
Hardware scanner input captured in MainActivity.dispatchKeyEvent(). Time-based keystroke grouping (60ms threshold). Barcode broadcasts via SharedViewModel. ViewModels react to scans for product lookup.

#### Image Handling
Glide 5.x with custom auth headers via ImageLoadingManager abstraction. Local cache for captured images. Base64 encoding for upload. `isLocal=1` flag indicates not yet synced. Automatic cleanup after successful sync.

#### Printer Integration
Two independent printing mechanisms in `/infrastructure/printer/`:

**Bluetooth Printer:**
- `PrinterViewModel`, `PrinterSettingsFragment`
- Uses `BluetoothSocket` with SerialPortService UUID. Sends raw bytes to paired device.
- Printer address stored in SharedPreferences as `printer_address`
- `BluetoothModule` provides nullable BluetoothAdapter

**Webhook Printer:**
- `WebhookPrintService` (`@Singleton`, not an Android Service): HTTP-based printing via OkHttp
- Supports GET/POST with optional Basic Auth. Sends `OrderPrintData` as JSON payload.
- Configured via prefs: `webhook_print_enabled`, `webhook_print_url`, `webhook_print_method`, `webhook_print_use_auth`, `webhook_print_username`, `webhook_print_password`

**Print Formatter:**
- `OrderPrintFormatter`: Formats order data to fixed-width text for thermal printing. Width configurable via preference `print_area_width` (default 32 chars).

## Project Structure

```
/agentventa
├── /presentation/                       # UI Layer
│   ├── /main/                           # MainActivity, AgentApplication
│   ├── /common/                         # Shared presentation components
│   │   ├── /adapter/                    # Base/shared adapters
│   │   ├── /document/                   # DocumentViewModel<T>, DocumentListViewModel<T>
│   │   └── /viewmodel/                  # SharedViewModel, AccountStateViewModel,
│   │                                    #   AccountStateManager, SyncManager,
│   │                                    #   ImageLoadingManager, UiState, SharedParameters
│   └── /features/                       # Feature screens
│       ├── /order/                      # OrderFragment, OrderListFragment, OrderViewModel, OrderListViewModel
│       ├── /cash/                       # CashFragment, CashListFragment, ParentDocumentListFragment + ViewModels
│       ├── /task/                       # TaskFragment, TaskListFragment + ViewModels
│       ├── /client/                     # ClientFragment, ClientListFragment, ClientInfoFragment,
│       │                                #   ClientDebtsFragment, ClientImageFragment + ViewModels
│       ├── /product/                    # ProductFragment, ProductListFragment, ProductImageFragment + ViewModels
│       ├── /picker/                     # PickerFragment, PickerViewModel (reusable selection UI)
│       ├── /debt/                       # DebtFragment, DebtViewModel
│       ├── /fiscal/                     # FiscalFragment, FiscalViewModel
│       │   └── /checkbox/               # Checkbox PRRO implementation
│       ├── /map/
│       │   ├── /clients/                # ClientsMapFragment, ClientsMapViewModel
│       │   └── /history/                # LocationHistoryFragment, LocationHistoryViewModel
│       ├── /locations/
│       │   └── /pickup/                 # LocationPickupFragment, LocationPickupViewModel
│       ├── /company/                    # CompanyListFragment, ListViewModel
│       ├── /store/                      # StoreListFragment, ListViewModel
│       ├── /settings/                   # SettingsFragment, SyncFragment, UserAccountFragment,
│       │                                #   UserAccountListFragment, OptionsFragment,
│       │                                #   ScannerSettingsFragment, ScannerTestFragment,
│       │                                #   ApplicationSettingsFragment + ViewModels
│       └── /logger/                     # LogFragment, LogViewModel
│
├── /domain/                             # Domain Layer
│   ├── /repository/                     # Repository interfaces (DocumentRepository, OrderRepository,
│   │                                    #   CashRepository, TaskRepository, ClientRepository,
│   │                                    #   ProductRepository, NetworkRepository, DebugLogRepository,
│   │                                    #   UserAccountRepository, DataExchangeRepository,
│   │                                    #   LocationRepository, LogRepository, FilesRepository,
│   │                                    #   CommonRepository)
│   ├── /usecase/                        # Use case base classes + implementations
│   │   ├── UseCase.kt                  # Base interfaces and abstract classes
│   │   ├── /order/                      # Order use cases (across GetOrdersUseCase.kt, SaveOrderUseCase.kt, +3 files)
│   │   ├── /cash/                       # Cash use cases (CashUseCases.kt)
│   │   └── /task/                       # Task use cases (TaskUseCases.kt)
│   └── /result/                         # Result<T> sealed class, DomainException hierarchy
│
├── /data/                               # Data Layer
│   ├── /local/
│   │   ├── /database/                   # AppDatabase (v36)
│   │   ├── /dao/                        # Room DAOs (15 DAOs)
│   │   └── /entity/                     # Room entities (21 entities)
│   ├── /remote/
│   │   ├── /api/                        # HttpClientApi (1C), RelayApi, DebugLogApi
│   │   ├── /dto/                        # Network DTOs (UserAccountDto, Relay*, DebugLog*, etc.)
│   │   ├── /interceptor/                # HttpAuthInterceptor, TokenRefresh
│   │   ├── HttpClient.kt               # HTTP client wrapper
│   │   ├── TokenManager.kt             # Token management interface
│   │   ├── TokenManagerImpl.kt          # Token management implementation
│   │   ├── Result.kt                    # Sync Result (Progress/Success/Error)
│   │   ├── SyncStats.kt                 # Per-run sent/received counters
│   │   └── SendResult.kt               # Upload result model
│   └── /repository/                     # Repository implementations
│                                        #   (OrderRepositoryImpl, CashRepositoryImpl,
│                                        #   TaskRepositoryImpl, ClientRepositoryImpl,
│                                        #   ProductRepositoryImpl, NetworkRepositoryImpl,
│                                        #   UserAccountRepositoryImpl, DataExchangeRepositoryImpl,
│                                        #   RelaySyncClient, DebugLogRepositoryImpl,
│                                        #   LogRepositoryImpl, FilesRepositoryImpl, CommonRepositoryImpl)
│
├── /infrastructure/                     # Infrastructure Layer
│   ├── /location/                       # LocationTracker (foreground-only), LocationRepositoryImpl,
│   │                                    #   GeocodeHelper, GeocodeHelperImpl
│   ├── /camera/                         # CameraFragment (CameraX photo capture)
│   ├── /printer/                        # PrinterViewModel, PrinterSettingsFragment,
│   │                                    #   OrderPrintFormatter, WebhookPrintService
│   ├── /relay/                          # RelayRestSyncWorker (REST-relay periodic sync)
│   ├── /notification/                   # SyncNotifier (sync result notifications)
│   ├── /logger/                         # Logger interface, RemoteLogUploader
│   └── /config/                         # ApiKeyProvider, CachingDns
│
├── /di/                                 # Hilt DI modules
│   ├── GlobalModule.kt                  # Singleton: DB, prefs, Glide, geocoder, image loading
│   │                                    #   + CoroutineModule + ResourceProviderModule
│   ├── NetworkModule.kt                 # Singleton: 1C HTTP client, relay + debug-log clients, API key
│   ├── DomainModule.kt                  # DAO providers + RepositoryBindModule
│   ├── RepositoryModule.kt              # ViewModelComponent: DocumentRepository<T> providers
│   ├── UseCaseModule.kt                 # ViewModelComponent: Use case providers
│   ├── PrintModule.kt                   # Singleton: BluetoothAdapter
│   └── Qualifiers.kt                    # @RelayClient, @DebugLogClient qualifiers
│
├── /extensions/                         # Kotlin extension functions
└── /utility/                            # Utilities, Constants, ResourceProvider
```

## Development Conventions

### Threading
- Coroutines with Dispatchers.IO for database and network operations (injectable via `@IoDispatcher`)
- Dispatchers.Main for UI updates
- ViewModelScope for ViewModel-scoped coroutines
- Use cases accept CoroutineDispatcher parameter for testability

### State Management
- **StateFlow** for reactive UI state (preferred for new code)
- **LiveData** for legacy UI state (some ViewModels still use asLiveData())
- **EventChannel** (Channel-based) for one-time UI events (navigation, snackbars)
- **MutableStateFlow** for mutable state in ViewModels

### Error Handling
- **Domain layer**: `domain.result.Result<T>` + `DomainException` hierarchy for typed errors
- **Data layer (legacy)**: `data.remote.Result` with Progress/Success/Error for sync operations
- Logger interface injected via Hilt
- LogDao for persistent logs
- Firebase Crashlytics for production crashes
- User ID tracking for support

### Database Queries
- Flow-based queries for real-time UI updates
- @Transaction for atomic operations
- Suspend functions for one-shot queries
- JOIN queries for complex data (e.g., Order with Client, Company)
- Performance indexes on frequently queried columns (since migration 20→21)

### Code Style
- Kotlin coroutines preferred over RxJava
- Data classes for models
- Sealed classes for Result types
- Extension functions in `/extensions/` for reusable logic
- Use Cases for business logic (validate, save, create, delete operations)
- Repository interfaces in domain layer, implementations in data layer

### Testing
- Unit tests in `app/src/test/` with Mockito, Truth, Turbine, Coroutines Test
- Test utilities: MainDispatcherRule, FlowTestExtensions, LiveDataTestExtensions, CoroutineTestExtensions
- Fake repositories in `/test/.../fake/` (FakeOrderRepository, FakeClientRepository, FakeProductRepository, FakeUserAccountRepository, FakeNetworkRepository, FakeTaskRepository, FakeCashRepository)
- Test fixtures in `/test/.../fixtures/TestFixtures.kt`
- Robolectric for Android framework simulation
- Hilt testing support (hilt-android-testing)

## Critical Implementation Notes

### When Adding New Document Types
1. Create entity with `db_guid` composite key in `/data/local/entity/`
2. Create DAO with current account filtering in `/data/local/dao/`
3. Define repository interface in `/domain/repository/` (extend DocumentRepository<T> if applicable)
4. Create repository implementation in `/data/repository/`
5. Create use cases in `/domain/usecase/{type}/`
6. Add DAO provider in DomainModule, repository binding in RepositoryBindModule
7. Add DocumentRepository<T> provider in RepositoryModule
8. Add use case providers in UseCaseModule
9. Update DataExchangeRepository for sync transformation
10. Add sync type to NetworkRepository
11. Create ViewModel (extend DocumentViewModel<T>) and Fragment in `/presentation/features/{type}/`

### When Modifying Database Schema
1. Increment AppDatabase version (currently 36)
2. Create MIGRATION_X_Y in AppDatabase
3. Test migration on existing data
4. Update schema export in `app/schemas/`

### When Adding New Sync Data Types
1. Add type to NetworkRepository.updateAll()
2. Create DTO in `/data/remote/dto/`
3. Add transformation in DataExchangeRepository
4. Update HttpClientApi endpoint if needed
5. For relay REST: route the new `value_id` in `DataExchangeRepository.saveData()` (RelaySyncClient pulls generically)
6. Add progress reporting

### When Adding New Use Cases
1. Create use case class in `/domain/usecase/{feature}/`
2. Extend appropriate base class (SuspendUseCase, FlowUseCaseBase, NoParamUseCase, etc.)
3. Add provider in UseCaseModule with `@ViewModelScoped`
4. Inject into ViewModel constructor

### Security Considerations
- Never commit google-services.json with production credentials
- API credentials stored in UserAccount (encrypted database)
- ProGuard rules in app/proguard-rules.pro for release builds
- local.properties excluded from git (SDK paths, keys, WEBSOCKET_API_KEY, KEY_HOST)
- Relay API key (`WEBSOCKET_API_KEY`, legacy name) loaded via BuildConfig, not hardcoded

### Testing (Demo Mode)
Demo mode available for evaluation:
- Server address: "demo"
- Database name: "demo"
- Connects to test 1C instance at hoot.com.ua/simple

## Key Dependencies

- **Kotlin**: 2.4.21 (2.5.0 blocked: Hilt 2.61 reads Kotlin metadata only up to 2.4)
- **Hilt (Dagger)**: 2.61
- **Room**: 2.8.5
- **Retrofit**: 3.0.0
- **OkHttp Logging**: 5.5.1
- **Navigation Component**: 2.10.2 (needs minSdk 24)
- **CameraX**: 1.7.0
- **Firebase BOM**: 35.3.0 (Messaging, Crashlytics, Firestore, Auth)
- **Glide**: 5.0.10
- **Google Play Services**: Maps 20.1.0, Location 21.4.0; maps-utils 8.0.0
- **WorkManager**: 2.12.0
- **Lifecycle**: 2.11.1
- **Material**: 1.14.0
- **KSP**: 2.3.15
- **AGP**: 9.5.3, Gradle 9.9.4 (compileSdk 37.2, targetSdk 36 in both flavors)

### Test Dependencies
- JUnit 4.13.2, Mockito 5.25.0, Mockito-Kotlin 6.4.0
- Google Truth 1.4.5, Turbine 1.2.1
- Coroutines Test 1.11.0, Robolectric 4.18.1
- AndroidX Test (Core, JUnit, Espresso, Arch Core Testing)

## Key Constants (`Constants.java`)

**Location:** LOCATION_MIN_DISTANCE=30m, LOCATION_MIN_ACCURACY=50m

**Document Types:** `DOCUMENT_ORDER="order"`, `DOCUMENT_CASH="cash"`, `DOCUMENT_TASK="task"`

**Sync Formats:** `SYNC_FORMAT_HTTP="HTTP_service"` (direct 1C, manual), `SYNC_FORMAT_RELAY_REST="REST_relay"` (relay, automatic). Legacy/retained: `SYNC_FORMAT_FTP="FTP_server"`, `SYNC_FORMAT_WEB="Web_service"`, `SYNC_FORMAT_WEBSOCKET="WebSocket_relay"` (transport removed; migrated to `REST_relay`).

**Relay sync worker intervals:** `WEBSOCKET_IDLE_INTERVAL_DEFAULT` = 15 min (legacy name) is the only such constant — there are no `_MIN`/`_MAX`. The selectable values live in the `pref_websocket_interval_values` string array.

**Sync Data Types:** `DATA_DISCOUNT="discount"`, `DATA_GOODS_ITEM="item"`, `DATA_PRICE="price"`, `DATA_COMPETITOR_PRICE="competitor_price"`, `DATA_CLIENT="client"`, `DATA_COMPANY="company"`, `DATA_STORE="store"`, `DATA_REST="rest"`, `DATA_PAYMENT_TYPE="payment_type"`, `DATA_IMAGE="image"`, `DATA_CLIENT_IMAGE="client_image"`, `DATA_DEBT="debt"`, `DATA_DEBT_DOCUMENT="debt_document"`, `DATA_CLIENT_LOCATION="client_location"`, `DATA_CLIENT_DIRECTION="client_direction"`, `DATA_CLIENT_GOODS="client_goods_item"`, `DATA_LOCATION="location"`, `DATA_OPTIONS="options"`

**Device Status Values:** `pending`, `approved`, `denied`

**License Error Codes:** `license_expired`, `license_not_active`, `device_limit_reached`

## Useful File Locations

- **Constants**: `/utility/Constants.java` (Java file, not Kotlin)
- **Extensions**: `/extensions/` package
- **Navigation graph**: `/res/navigation/navigation.xml`
- **Server options**: `/presentation/features/settings/UserOptions.kt` + `UserOptionsBuilder.kt`
- **Local app settings**: `/res/xml/pref_general.xml` + `ApplicationSettingsFragment.kt`
- **Version config**: `VERSION_MINOR` / `VERSION_PATCH` in `gradle.properties`
- **Database migrations**: `/data/local/database/AppDatabase.kt` (MIGRATION_X_Y)
- **ProGuard rules**: `app/proguard-rules.pro`
- **Gradle properties**: `gradle.properties`, `local.properties`
- **Use case base classes**: `/domain/usecase/UseCase.kt`
- **Domain Result types**: `/domain/result/Result.kt`
- **DI modules**: `/di/` package (7 files)
- **Discount entity**: `/data/local/entity/Discount.kt`
- **Discount DAO**: `/data/local/dao/DiscountDao.kt` (priority-based lookup query)
- **Discount use case**: `/domain/usecase/order/GetProductDiscountUseCase.kt`
- **Test utilities**: `app/src/test/.../util/` (MainDispatcherRule, extensions)
- **Test fakes**: `app/src/test/.../fake/` (7 fake repositories)
