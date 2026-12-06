# Final Testing Report

Date: 2026-12-04

## Baseline

| Check | Result |
|---|---|
| `git status --short` | PASS — clean before changes |
| Branch | PASS — `gg` |
| `:app:compileDebugKotlin` | PASS |
| `:app:assembleDebug` | PASS |
| `:app:testDebugUnitTest` | PASS — 77 tests |
| `:app:lintDebug` | PASS |

## Added automated coverage

Seven tests were added, bringing the source suite to 84 `@Test` cases:

- `AttachmentDraftLifecycleTest.selectionDoesNotUpload_sendUploadsThenSends`
- `AttachmentDraftLifecycleTest.uploadFailurePreservesDraftForIndividualRetry`
- `AttachmentDraftLifecycleTest.expiredPendingBatchIsResetAndReusesClientMessageId`
- `EmojiOnlyTest.recognizesWhitespaceModifiersZwjsAndFlags`
- `EmojiOnlyTest.rejectsEmptyMixedTextAndTextDefaultSymbols`
- `HistoryPagingPolicyTest.loadsNearTopOnlyAfterInitialPositioning`
- `HistoryPagingPolicyTest.preventsDuplicateOrFailedPaginationRequests`

Focused attachment/emoji execution: PASS.  
Complete unit suite execution after implementation: PASS.

## Final parity follow-up (current pass)

Four additional unit tests were added, and one coordinator assertion was tightened to the verified one-attempt React acknowledgement contract:

- `AdaptiveLayoutPolicyTest.compactAndExpandedWidthsUseStableNavigationPolicy`
- `ChatContentIndexTest.linksAreNormalizedFilteredDeduplicatedAndNewestFirst`
- `ChatContentIndexTest.previewsMatchReactGroupOrderAndLimit`
- `NewChatViewModelTest.productionDisabledInvitationPreviewNeverCallsBackend`
- `SessionSignalRCoordinatorTest.failedDeliveryIsRetainedForManualRetryAndClearedOnOwnerChange` (updated)

Two privacy lifecycle instrumentation tests were added for renewal, expiry, revocation, backgrounding, logout/session replacement, and account isolation. They compiled successfully but could not execute in this pass because ADB reported no connected device.

Current complete unit suite: **PASS — 88 tests**.

## Final verification results

The final command results are recorded after implementation:

| Check | Status |
|---|---|
| Kotlin compilation | PASS |
| Debug APK assembly | PASS — `app/build/outputs/apk/debug/app-debug.apk` |
| Unit tests | PASS — 88 tests with `--rerun-tasks` |
| Lint | PASS |
| `git diff --check` | PASS |
| Prior authorized physical-device run | PASS — 2 tests previously completed on Samsung SM-A505F (Android 11) |
| Current device discovery | BLOCKED — `adb devices -l` returned no device |
| Current connected instrumentation | BLOCKED — Gradle failed only with `DeviceException: No connected devices!` after successfully compiling/packaging androidTest |
| Local .NET backend availability | PASS — TCP port 5261 reachable |
| Live authenticated .NET integration | BLOCKED — no connected device and no authorized two-account UI session |
| React↔Android cross-platform scenarios | NOT EXECUTED — require two authorized accounts |
| Production release APK | BLOCKED — production URL/signing not provided |

## Manual physical-device checklist

1. Start the reference .NET backend and confirm its actual port.
2. Run `adb reverse tcp:5261 tcp:5261` only when the backend is listening on 5261.
3. Sign in with a dedicated test account.
4. Select multiple image/document files and verify no network upload occurs until Send.
5. Remove one file, retry a failed file, cancel a draft, and verify order.
6. Force pending attachment expiry, Send again, and verify re-upload without a duplicate message.
7. Interrupt network during upload and during SignalR Send; verify the draft/client ID remains stable.
8. Scroll near the oldest loaded message and verify one automatic page request with stable viewport.
9. Navigate from a reply and search/shared-content result; verify older-page loading and temporary highlight.
10. Test emoji-only, mixed text, modifiers, ZWJ family, flag, and keycap rendering.
11. Open a locked chat, background the app, and verify the grant/content is cleared before return.
12. Re-run session replacement, logout/login, block/unblock, cache restart, and React↔Android receipt scenarios.

Do not treat this checklist as passed until observed on the device and backend logs.
