# Changed Files

## Modified

| Path | Purpose |
|---|---|
| `app/src/main/java/com/example/sandesh/MainActivity.kt` | Wires attachment transfer, fails closed on background privacy transitions, fences renewals, and adds compact/expanded list-chat navigation. |
| `app/src/main/java/com/example/sandesh/data/attachments/AttachmentClient.kt` | Adds local metadata/type/size/count validation and draft upload overload. |
| `app/src/main/java/com/example/sandesh/data/auth/SessionSignalRClient.kt` | Classifies the server's exact expired-pending-attachment Hub error. |
| `app/src/main/java/com/example/sandesh/data/messages/MessageSendResult.kt` | Adds a non-uncertain pending-attachment rejection result. |
| `app/src/main/java/com/example/sandesh/ui/chats/ChatScreen.kt` | Automatic pagination, older-page target navigation, 1.4-second highlight, emoji-only rendering, draft UI types. |
| `app/src/main/java/com/example/sandesh/ui/chats/ChatViewModel.kt` | Upload-on-Send orchestration, per-file state, retry, expired batch recovery, stable client message ID. |
| `app/src/main/java/com/example/sandesh/ui/chats/MediaComposerTools.kt` | Selection now creates validated local drafts and previews without uploading; cleans abandoned app-private camera drafts and exposes transfer cancellation. |
| `app/src/main/java/com/example/sandesh/data/auth/SessionSignalRCoordinator.kt` | Retains failed delivery acknowledgements per active owner and supports explicit retry without reconnect-driven duplication. |
| `app/src/main/java/com/example/sandesh/model/ChatActivity.kt` | Exposes non-blocking receipt recovery error state. |
| `app/src/main/java/com/example/sandesh/data/privacy/PrivacyClient.kt` | Adds exact session/token/foreground renewal fencing. |
| `app/src/main/java/com/example/sandesh/ui/auth/SendOtpViewModel.kt` | Routes manual delivery retry through the owned SignalR coordinator. |
| `app/src/main/java/com/example/sandesh/ui/chats/ChatActivityEffects.kt` | Tracks failed MarkRead keys and combines manual read/delivery retry behavior. |
| `app/src/main/java/com/example/sandesh/ui/chats/ChatContentIndex.kt` | Adds React-equivalent URL normalization, deduplication, ordering and combined mini-preview selection. |
| `app/src/main/java/com/example/sandesh/ui/chats/ContactDetailsUi.kt` | Displays latest media/document/link mini previews and secure image thumbnails. |
| `app/src/main/java/com/example/sandesh/ui/chats/NewChatViewModel.kt` | Gates invitation preview behind explicit debug configuration and keeps the working equivalent user-search API. |
| `app/src/main/java/com/example/sandesh/ui/chats/NewChatScreen.kt` | Hides invitation UI when preview configuration is disabled. |
| `app/src/main/java/com/example/sandesh/ui/chats/ChatListScreen.kt` | Accepts a pane modifier for adaptive composition without changing dashboard behavior. |
| `app/build.gradle.kts` | Adds disabled-by-default `SANDESH_ENABLE_INVITATION_PREVIEW` BuildConfig flag; no dependency/version change. |
| `app/src/test/java/com/example/sandesh/ui/chats/AdvancedMessagingTest.kt` | Adapts the existing attachment retry test to local drafts. |
| `app/src/test/java/com/example/sandesh/SessionSignalRCoordinatorTest.kt` | Verifies one-attempt failed delivery retention, explicit retry and owner-change cleanup. |
| `app/src/test/java/com/example/sandesh/NewChatViewModelTest.kt` | Verifies disabled production invitation preview never calls the backend. |
| `app/src/test/java/com/example/sandesh/ui/chats/ChatContentIndexTest.kt` | Verifies normalization, deduplication, ordering and React preview grouping. |

## Created

| Path | Purpose |
|---|---|
| `app/src/main/java/com/example/sandesh/data/attachments/AttachmentDraft.kt` | Local attachment draft model and lifecycle states. |
| `app/src/main/java/com/example/sandesh/ui/chats/EmojiOnly.kt` | Unicode emoji-only classification shared by UI and tests. |
| `app/src/test/java/com/example/sandesh/ui/chats/AttachmentDraftLifecycleTest.kt` | Deferred upload, retry, expiry, and idempotency tests. |
| `app/src/test/java/com/example/sandesh/ui/chats/EmojiOnlyTest.kt` | Emoji sequence and mixed-text tests. |
| `app/src/test/java/com/example/sandesh/ui/chats/HistoryPagingPolicyTest.kt` | Automatic pagination guard tests. |
| `app/src/test/java/com/example/sandesh/AdaptiveLayoutPolicyTest.kt` | Compact/expanded breakpoint regression test. |
| `app/src/androidTest/java/com/example/sandesh/PrivacyLifecycleInstrumentedTest.kt` | Renewal, expiry, revocation, background, replacement and account-isolation tests. |
| `docs/android/FINAL-LOGIC-PARITY-REPORT.md` | Audit, contracts, defect report, and parity matrix. |
| `docs/android/FINAL-TESTING-REPORT.md` | Executed checks and pending live/device checklist. |
| `docs/android/CHANGED-FILES.md` | This file-level change log. |

## Deleted

None.

## Backend/database

No React, ASP.NET Core, SQL Server, EF Core migration, or extracted reference file was modified.
