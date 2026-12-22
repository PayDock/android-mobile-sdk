# Changelog

## [5.9.0] - 2026-12-22

### Changed
- Payment attempt telemetry for `PayPalWidget` reads the charge status in the capture response. A finish with the
  status `inreview` or `wallet_initialized` has the new outcome `unconfirmed`, where before it was `success`; `complete`
  and `pending` stay `success`. These four statuses are sent in the new attribute `paydock.charge.status`; any other
  status is a `success` without it. Your results, callbacks and errors are unchanged, and there is no API change (see
  the README's Telemetry section).

### Removed
- **Breaking:** the Coles Pay widget and its public types are removed: `ColesPayWidget`, `ColesPayWidgetConfig`,
  `ColesPayWidgetAppearance`, `ColesPayWidgetAppearanceDefaults`, `ColesPayEventNames`, `ColesPayException` and its
  subclasses, `ErrorModel.ColesPayError` and `WalletType.COLES_PAY`, along with the Coles Pay drawables and string
  resources. If you handle `ErrorModel`, `WalletType` or `SdkException` with an exhaustive `when`, drop its Coles Pay
  branch.

### Fixed
- Card and gift card tokens send the right `type` to `POST /v1/payment_sources/tokens`: `card` for `CardDetailsWidget`
  and `gift_card` for `GiftCardWidget`. Before, `type` held an internal class name and gift cards sent `gift_card` in a
  `card_type` field, so Paydock didn't apply its gift card checks.
- `GiftCardWidget` accepts gift card numbers of 13 to 25 digits. Before, 13-digit numbers were rejected.
- `Standalone3DSWidget` ends with its load error (`WebViewException`, `code` -1) when the script of its page fails,
  e.g. the Client SDK rejects the token's content. Before, the widget kept loading and `completion` was never called.

## [5.8.1] - Unreleased

### Added
- `MobileSDK.sessionId`: the telemetry session ID. Include it when you report an issue so Paydock can find the
  matching records.

## [5.8.0] - 2026-11-24

### Added
- `MobileSDK.Builder.clientSdkVersion(String?)`: optionally pin the exact Client SDK release every web widget loads,
  in every environment (e.g. `"v1.150.1"`). It must be a plain release (`vX.Y.Z`, no `-beta` or other suffix) of the
  Client SDK line this Mobile SDK supports (`v1.150`); otherwise `build()` throws
  `MobileSdkException.InvalidConfiguration`, whose message names the supported line, and the SDK is not initialised.
  Read the pin back as `MobileSDK.clientSdkVersion`. Existing builder calls are unchanged.
- `MobileSDK.loadedClientSdkVersion`: the Client SDK version the most recent widget page reported after loading (e.g.
  `"v1.150.2"`), also logged at debug level. `null` until a page has reported one, e.g. with a Client SDK release
  that does not report its version.
- `MobileSdkException` (a new `SdkException` subclass). If you handle `SdkException` with an exhaustive `when`, add a
  branch for it.
- The SDK sends diagnostics to Paydock in every environment, `PRODUCTION` included: crashes in your app, SDK
  errors, failed Paydock API calls and which SDK widgets are opened. Records carry no card data, message text,
  request bodies or headers, and no credential is sent. Collectors:
  `https://mobile-telemetry.shared.apac.paydock.com/v1/logs` (`PRODUCTION`) and
  `https://mobile-telemetry-dev.shared.apac.paydock.com/v1/logs` (`SANDBOX`, `STAGING`). In Grafana, records are
  queried with `{service_name="paydock-mobile-sdk"}`; a debug build's records carry `paydock_app_debuggable="true"`.
  No setup and no API change. Declare the data in Google Play's data safety form (see the README's Telemetry
  section).
- Payment attempt telemetry for `CardDetailsWidget`, `GooglePayWidget`, `PayPalWidget`, `Standalone3DSWidget` and
  `MPGS3dsWidget`: one `paydock.payment.started` record when an attempt starts and one `paydock.payment.finished`
  record at every path that ends it, with the outcome (`success`, `declined`, `error`, `cancelled`), the duration in
  ms and, for an error, the code of the exception you receive. Each attempt carries a random UUID; no card data. Your
  results, callbacks and errors are unchanged, and there is no API change (see the README's Telemetry section).
  The 3DS widgets' records also carry `paydock.3ds.charge_id`, the Paydock-issued 3DS charge ID, when known, and a
  `Standalone3DSWidget` success or decline finish carries `paydock.3ds.flow` (`frictionless`, `challenge` or
  `decoupled`).
- `Standalone3DSResult.authenticationFlow` and the new enum `Standalone3DSAuthenticationFlow` (`FRICTIONLESS`,
  `CHALLENGE`, `DECOUPLED`): how a standalone 3DS authentication was reached. Set only on `CHARGE_AUTH_SUCCESS` and
  `CHARGE_AUTH_REJECT` results, worked out from the earlier events of the same `charge3dsId`; `null` on every other
  result. The change is additive: existing Kotlin and Java code, including apps built against 5.7.x, keeps compiling
  and running unchanged (see the README's "Standalone 3DS result" section).

### Changed
- The Mobile SDK no longer compiles an exact Client SDK version in. It supports the Client SDK line `v1.150` and,
  without a pin, loads that line's **stable** alias in production and sandbox and its **candidate** alias in staging,
  so patch releases of the line reach your app without a Mobile SDK update, and sandbox runs exactly what production
  runs.
- Click to Pay, MPGS 3DS and standalone 3DS end with their load error (`WebViewException`) when the Client SDK script
  fails to load or loads without providing the Client SDK (e.g. the address answers with a page that is not a
  script), instead of waiting.
- Built with Jetpack Compose BOM 2026.08.00 (Compose 1.12.0, Material 3 1.4.0, lifecycle 2.9.4). Apps get Compose
  1.12 and Material 3 1.4 transitively, so they must compile against API 37 with Android Gradle Plugin 9.2.0 or
  newer.
- Material 3 1.4 no longer brings `androidx.compose.material:material-icons-core`: apps that use `Icons.*` must
  declare it themselves.
- The SDK's crash handler waits at most 0.5 s to record a crash, then hands the crash to your app's handler as
  before.

### Removed
- SDK development only: the debug telemetry keys in `local.properties` (`paydock.telemetry.otlpEndpoint`,
  `paydock.telemetry.otlpAuth`, `paydock.telemetry.level`, `paydock.telemetry.sendTestRecord` and
  `paydock.telemetry.testCrash`) are no longer read; every build sends to its environment's collector.
- The public `MobileSDK` constructor. Create the SDK with `MobileSDK.Builder`, which also checks a
  `clientSdkVersion` pin; the constructor let an invalid pin through.

### Fixed
- `PayPalDataCollectorUtil.initialise` throws `PayPalDataCollectorException.InitialisationClientIdException`
  (as documented) instead of `UnknownException` when fetching the PayPal client ID fails with an API error; the
  message is unchanged.
- `Standalone3DSWidget` and `MPGS3dsWidget` start a new 3DS attempt when their `config.token` changes: the page,
  the JS bridge and the result handling restart for the new token. Before, a widget already on screen kept the
  first token's page and the retry never ran. Showing a new widget for each token works as before.
- A 3DS retry on the same screen records its own payment attempt with its own `paydock.3ds.charge_id`. Before,
  the screen's shared view model sent no records for any attempt after the first. `MPGS3dsWidget` also reports
  each attempt's first web view failure, not only the screen's first.

### Release
- A release requires the supported line's aliases: the release pipeline's `check_client_sdk_aliases` job refuses it
  until a `v1.150` release has been promoted to the stable alias.

## [5.7.2] - 2026-10-30

### Added
- `Standalone3DSException.WebViewException` now also carries `host` (the failing request's host, no path or query),
  `charge3dsId`, `inBackground` and `networkAvailable`, so a failed session can be looked up in Paydock and its cause
  told apart. All are optional; existing code keeps compiling and running unchanged.
- `Standalone3DSException.RenderProcessGoneException`: returned through `completion` when Android stops the 3DS
  WebView's renderer (`didCrash` is `false` when Android reclaimed it for memory, typically while the app was in the
  background). Carries `charge3dsId` and `inBackground`. If you handle `Standalone3DSException` with an exhaustive
  `when`, add a branch for it.

### Changed
- Client-SDK version to `v1.150.0` — the standalone 3DS result poll now times out hung requests and polls again as
  soon as the app returns to the foreground or the network comes back.

### Fixed
- `Standalone3DSWidget` no longer takes the host app down when Android stops the 3DS WebView's renderer (Android 8+).
  The flow ends with `RenderProcessGoneException` instead, and the widget removes and destroys the dead WebView.
- `Standalone3DSWidget` no longer fails with `WebViewException` when a request made by the 3DS page to Paydock or
  GPayments fails, e.g. because the network changed while the shopper was in their banking app. The Client SDK retries
  those requests and reports a failed flow through its own events. Only failing to load the 3DS page itself or the
  Client SDK script ends the flow with `WebViewException`.

## [5.7.1] - 2026-10-05

### Fixed
- `Standalone3DSWidget` no longer fails with `WebViewException` when a third-party resource on the bank's 3DS page
  fails to load.
- `Standalone3DSWidget` fails immediately with `WebViewException` when a Paydock or GPayments request fails with any
  network error (e.g. blocked by a proxy or firewall), instead of waiting indefinitely.

### Known limitations
- If the bank's own 3DS challenge page can't be loaded, the widget keeps waiting until the 3DS provider times out.
  Keep a way for the shopper to close the 3DS screen.

## [5.7.0] - 2026-09-30

### Added
- Added an optional `onProgress` callback to `Standalone3DSWidget` that receives `Standalone3DSProgress` events
  (`ChallengeStarted`, `ChallengeLoaded`, `ChallengeCompleted`, `Decoupled`) so you can drive your own UI during the
  challenge, e.g. hide your loader once the bank's page is visible, show "Completing verification" once the shopper
  finished the challenge, or show the decoupled approval instructions. `completion` still receives the same events
  as before.
- `Standalone3DSResult` now also carries optional `status` and `resultDescription`, matching the `status` and
  `result.description` fields of the web SDK's `Canvas3ds` events (e.g. `status = "success"`,
  `resultDescription = "frictionless"`). Both are `null` when not reported. Additive: existing code keeps compiling and
  running unchanged, no migration needed.
- See the updated [Standalone 3DS guide](https://github.com/PayDock/mobile-sdk-doc/blob/main/widgets/standalone3ds.md#android)
  for `onProgress`, the new loader behaviour and a recommended integration pattern.

### Changed
- Client-SDK version to `v1.147.0` — faster standalone 3DS authentication
- `Standalone3DSWidget`'s built-in loader now stays visible until the bank's challenge page has loaded, and shows
  again while the result is confirmed after the challenge. A decoupled authentication hides it. If you pass a
  `loadingDelegate`, the same moments are reported through `widgetLoadingDidStart` / `widgetLoadingDidFinish` (now
  always balanced) and no built-in loader is drawn. Combine it with `onProgress` to drive your own UI entirely.

### Fixed
- `Standalone3DSWidget` no longer fails the flow when the 3DS page sends an event it does not recognise (it is now
  logged and ignored), or an event without a `status` (e.g. `chargeAuthInfo`).

## [5.6.1] - 2026-10-05

### Fixed
- `Standalone3DSWidget` no longer fails with `WebViewException` when a third-party resource on the bank's 3DS page
  fails to load.
- `Standalone3DSWidget` fails immediately with `WebViewException` when a Paydock or GPayments request fails with any
  network error (e.g. blocked by a proxy or firewall), instead of waiting indefinitely.
- `Standalone3DSWidget` no longer fails with `EventMappingException` when the bank's 3DS Method is skipped or times
  out (`chargeAuthInfo` event without a `status`).

### Known limitations
- If the bank's own 3DS challenge page can't be loaded, the widget keeps waiting until the 3DS provider times out.
  Keep a way for the shopper to close the 3DS screen.

## [5.6.0] - 2026-08-27

### Added
- Added `showSubmitButton` to `CardDetailsWidgetConfig` and `GiftCardWidgetConfig` (default `true`)
- Added to `CardDetailsWidget` and `GiftCardWidget` a new `state` parameter (`CardDetailsWidgetState`/`GiftCardWidgetState`,
  created via `rememberCardDetailsWidgetState()`/`rememberGiftCardWidgetState()`): call `state.submit()` from your own
  button to trigger validation and tokenisation (a no-op while a request is already in flight).
  `state.isFormValid` reflects form validity.
- Added `showSchemeList` to `SupportedSchemeConfig` (default `true`). When `false`, `CardDetailsWidget`
  hides its row of supported card scheme icons entirely, regardless of `supportedSchemes`
- Added per-field text-field appearance overrides to `GiftCardWidgetAppearance` (`cardNumberTextField`,
  `pinTextField`), matching `CardDetailsWidget`'s existing per-field customisation

### Changed
- Updated AfterPay to version `4.8.3`. **Integration requirement:** this pulls in AfterPay's core
  library desugaring requirement — consuming apps must enable
  `compileOptions.isCoreLibraryDesugaringEnabled = true` and depend on
  `coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.2")` (or newer) in their own app
  module, or the build will fail at the dexing step. See the README's Requirements section.
- `GiftCardWidgetConfig.activePrimaryButton` now defaults to `true` (previously the Add button was
  always gated on form validity), matching `CardDetailsWidgetConfig`'s existing default. Pass
  `activePrimaryButton = false` to keep the button disabled until the form is valid
- `GiftCardWidget`'s empty-field validation errors (card number, PIN) now surface on submit, matching
  `CardDetailsWidget`'s existing "required" error behaviour

### Fixed
- Intermittent threading issue causing immediate `RESULT_CANCELLED` result on Google Pay sheet open
- `GiftCardWidget`'s card number and PIN fields showed inline "invalid" errors while the user was
  still typing (based on a fixed input-debounce timer), instead of only after the field lost focus
  like every field in `CardDetailsWidget`. Both fields now suppress inline errors while focused,
  matching `CardDetailsWidget`'s behaviour

## [5.5.0] - 2026-06-16

### Added
- Added "activePrimaryButton" to 'CardDetailsWidgetConfig' which defaults to "true" to allow submit button to be actionable when fields do not yet have valid entries
- New customisable "hintText" field for textfields in 'CardDetailsWidget'
- Added Talkback readout for 'CardDetailsWidget' for validation errors on submit
- Added Talkback readouts for fields that are required in a form
- Added accessibility options in styles for custom Talkback readouts
- "formState" added to 'CardDetailsWidget' event 'WidgetEvent' on submit action
- 'Standalone3dsWidget' now uses a new overlay loader component
- Added a "loadingDelegate" to 'Standalone3dsWidget' for custom loader control

## [5.4.0] - 2026-04-10

### Added
- New `GooglePayResult` object including token, email, shipping and billing details

### Changed
- Updated `GooglePayWidget` now tokenises result without performing transactions
- Updated `GooglePayWidget` flow with new tokenization result
- Updated GooglePay JSONObjects into data classes

### Fixed
- Minimum card number length for unknown card schemes updated to 13

## [5.3.2] - 2026-03-25

### Fixed
- `build.gradle.kts` _sourcesets_ overriding SDK `AndroidManifest.xml`


## [5.3.1] - 2026-03-13

### Fixed
- `bin-processor` module issue for publishing (moved to sourceSets - WIP)

## [5.3.0] - 2026-03-12

### Added
- Implemented `ZipWidget` for Zip Money support
- Disabled state alpha configurable for image button appearance (`ImageButtonAppearance.disabledImageAlpha`)
- Added config page to sample app (Global Config, Checkout Config, Widgets Config)

### Changed
- Updated bin processing for `CardDetailsWidget` (BIN file loading, validation, and scheme detection)
- Updated form validations for `CardDetailsWidget` and `GiftCardWidget`
- Security code and PIN code entry in `CardDetailsWidget` and `GiftCardWidget` now use secure text fields (`PasswordVisualTransformation`)
- Saving of CVV now configurable for `CardDetailsWidget` via `storeSecurityCode` in `CardDetailsWidgetConfig`
- Removed legacy "Solo" and "AUSBC" from supported card schemes for `CardDetailsWidget`
- Removed autocorrect for cardholder name for `CardDetailsWidget`
- Updated Amex card scheme icon for `CardDetailsWidget`
- Font for widgets now defaults to system font (`MaterialTheme.typography`)
- Improved error mappings to readable strings

### Fixed
- Action buttons disabled state styling
- Gift Card and Card number input field pasting options
- Incorrect fallback validation for unrecognised card schemes

## [5.2.0] - 2025-11-28

### Added
- UnionPay support for card schemes
- Callback for info events to enable analytical collection
- Dependency resolution library for better dependency management
- Customisation options: spacing control for input form widgets (widget + input spacing)
- Updated checkout implementation for ExampleApp (demo app - E2E flows)

### Changed
- Updated internal libraries for `MPGS3dsWidget`, `Standalone3DSWidget` and `ClickToPayWidget`
- Updated PayPal SDK from version `2.0.0` to `2.3.0`
- Configuration improvements: address moved to Config object for Address Widget; 
- Text and Icon customisation moved into appearance objects for SDK button widgets (ie. `PayPalSavePaymentSourceWidget`, `CardDetailsWidget`, `AddressDetailsWidget` and `GiftCardWidget`)
- Updated logic for no card scheme detection - applying default validation

### Fixed
- Accessibility improvements: keyboard navigation focus issues, Large Text support across widgets, Dark Mode input text contrast, button text truncation, and 3DS Widget visibility issues
- Payment methods: PayPal cancellation and state management 
- ColesPay widget closing and back to store cancellation 
- Google Pay cancellation feedback
- UI/UX: input field text vertical centering, disabled button styling, Click to Pay WebView session management, and app theme persistence on device rotation

## [5.1.0] - 2025-10-07

### Changed
- Implemented native PayPal checkout flow using the latest PayPal SDK (`2.0.0`)
- Updated to use PayPal's native compose button; removed reliance on web views for PayPal
- Updated Compose BOM to `2025.06.01`
- Updated internal dependencies (AndroidX, Koin, coroutines, etc.)
- General improvements to `AddressWidget` (input UX and defaults)

### Fixed
- Coles Pay: false positive error shown after entering OTP
- Generic error handling for network failures across payment methods
- Cardholder name validation issues (including hyphen handling and invalid characters)
- Gift Card PIN length validation
- Flows resuming correctly after app interruptions
- Fallback behavior when no external browser is available
- Afterpay webview stuck due to double‑tap during loading
- Click to Pay: repeated "No Internet Connection" toasts
- Address search: "No address found" incorrectly populating input; country name validation; keyboard casing defaults
- Google Pay: misleading setup error messages
- PayPal: activity state management with "Don't keep activities" enabled (prevents re-launch loops)

### Removed
- All WebView dependencies related to PayPal checkout

## [5.0.0] - 2025-07-04

### Added
- New customisations for all Widgets with `Appearance` added to all Widget contracts
- Material Theming inheritance

### Changed
- `Config` param standardised to all Widget contracts
- Handling of token callback results for Wallets now within SDK processing
- Coles Pay redirects to success without showing success landing page

## [4.1.0] - 2025-05-30

### Changed
- Rebranded FlyPay to Coles Pay
- Refactored references from FlyPay to Coles Pay
- Gift Card pin validation logic (minLength 4)

### Fixed
- Google Pay fixed merchant identifier
- Keyboard accessibility navigation with dropdowns
- PayPal redirect cancellation flow from web

## [4.0.0] - 2025-03-28

### Changed
- Split ThreeDSWidget into MPGS 3DS and Standalone3DS widgets
- Updated dependencies and gradle version to `8.8.2`
- SDK theme colours to be accessibility compliant
- Content descriptions for implied buttons (Used by accessibility TalkBack)
- Replaced `HyperlinkText` with `LinkText` composable
- `PayPalDataCollectorUtil` calling function from `collectDeviceInfo()` to `collectDeviceId`

### Fixed
- SDK Theming consistency (removed scale factor, device size)
- `LinkText` tappable area to use `minHeight = 24.dp` for better accessibility
- Updated network version to `1.3.0` containing fix for different API error response mappings

### Removed
- `verticalScroll()` from `AddressDetailsWidget`
- Settings screen from sample app
- `secretKey` functionality in place of `apiAccessToken`

## [3.1.0] - 2025-02-04

### Added
- Card schema file for card number validation
- Logic to validate card number ranges

### Changed
- Card schema regex to use bin file validation
- Client-SDK version to `v1.117.0`
- Compose BOM version to `2024.12.01`
- Refactored `CardScheme` enum to data class
- Refactoring code (package restructure)

## [3.0.0] - 2025-01-14

### Added

- New `CardDetailsWidgetConfig` to manage card details
- Supported card scheme functionality (optional)

### Changed

- `CardDetailsWidget` contract with config
- Card scheme list matching supported schemes
- Card security code to match web (CSC > CID)
- Updated font scaling (input fields and buttons) 
- Internal UI state (state = action) for Google Pay widgets

## [2.3.0] - 2024-12-18

### Added

- Icon to `PayPalVaultConfig` to apply custom icon or none
- Logic to validate card input on empty state

### Changed

- `PayPalPaymentSourceWidget` internal API flow requirements
- `PayPalPaymentSourceWidget` modifier to use default button height
- `PayPalPaymentSourceWidget` button will always have black border and text.
- Internal UI state (state = action) for CardDetails, Gift Card, 3DS, PayPal, FlyPay and Afterpay widgets

### Removed

- Create session auth token flow from PayPalVault flow as well as associated logic, exception etc

## [2.2.0] - 2024-12-06

### Added

- Added `AccountScreen` as an example for collection of PayPal Vault token and creating of Customer

### Changed

- Updated `ThreeDSEvent`s so that `chargeAuthReject` is returned as a succcesful response

### Fixed

- PayPal Vault endpoints updated to work with latest changes

## [2.1.0] - 2024-11-27

### Added

- New `loadingDelegate` field added to `CardDetailsWidget`, `PayPalWidget` and `PayPalSavePaymentSourceWidget`
- New `enabled` flag added to `CardDetailsWidget`, `PayPalWidget` and `PayPalSavePaymentSourceWidget`

## [2.0.0] - 2024-11-22

### Added

- New Widget for PayPal Vault - `PayPalSavePaymentSourceWidget`
- Added `PayPalDataCollectorUtil` utility for PayPal fraud integration

### Changed

- Repackaged project structure (**breaking changes!**)
- Separated `Theme.cornerRadius` into 2 parts (`textFieldCornerRadius` & `buttonCornerRadius`)

### Fixed

- Removed `DisposableEffect` functionality from all widgets causing issues with rotation
- Issue with state not resetting on flow completion (success or failure) - LaunchedEffect re-firing

## [1.3.0] - 2024-10-18

### Added

- `collectCardholderName` flag added to `CardDetailsWidget`

### Changed

- Targeting Compose BOM version `2024.08.00`

## [1.2.0] - 2024-10-01

### Added

- `enableTestMode` flag to `MobileSDK` initialisation
- Autofill feature to `CardDetailsWidget` and `AddressWidget`
- Web Activity for FlyPay and PayPal flows

### Changed

- Updated NetworkLib to `1.1.0`

### Fixed

- FlyPay Url and redirect Url
- PayPal redirect Url

### Removed

- Payment Workflow placeholder
- `SdkBottomSheet` embedded in widgets (3DS, PayPal and FlyPay)

## [1.1.1] - 2024-07-30

### Added

- Initial stages for Payment Workflow
- Access token functionality
- Function to validate if SDK is initialised

### Changed

- Moved network logic into separate dependency module
- Card widget input field error labels
- Consent text (for accessibility)
- Downgraded Compose BOM dependency (2023.10.01)
- Removed `publicKey` functionality, in place of `accessToken`
- Renamed "MastercardSRC" to "ClickToPay"

## [1.1.0] - 2024-06-25

### Added

- Widget based error/exception handling
- Afterpay SDK widget with Sample App integration
- Mastercard SRC SDK widget with Sample App integration
- Set fixed version for client-sdk (v1.108.0)

### Changed

- Card Widget to include save card toggle with consent text
- Minor improvements
- Sample app updates for SDK

### Fixed

- Updated FlyPay url's with other minor changes
- PayPal redirect url's handling
- SSL pinning hashes

## [1.0.1] - 2024-03-15

### Added

- README file with SDK documentation repo references

### Changed

- Minor improvements
- Sample app updates for SDK

### Fixed

- Updated FlyPay sandbox URL
- Widget state issues

## [1.0.0] - 2024-01-29

### Added

- Initial Paydock Android MobileSDK release
- Widgets for checkout integration (Card Tokenisation, PayPal, Google Pay, 3DS, Address, FlyPay)
