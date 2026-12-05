# Final Logic Parity Report

Date: 2026-12-04  
Android branch: `gg`  
Reference: extracted `Two-Way-Com.zip` (React/Vite and ASP.NET Core/.NET 10), read-only.

## Executive summary

The current native Android application already contains the major authentication, conversation, SignalR, privacy, blocking, advanced-message, offline-cache, media, emoji, and contact-info implementations. This audit verified both source trees and corrected the highest-risk confirmed parity gaps without modifying the reference frontend, backend, database, Gradle versions, manifest contracts, or authentication flow.

Implemented in this pass:

- Deferred local attachment drafts: selection no longer uploads.
- Per-file attachment states and retryable failures.
- Upload-on-Send with ordered server attachment IDs.
- Explicit `pending_attachments_unavailable` recovery using the same client message ID.
- Automatic history pagination near the top, retaining the manual retry control.
- Reply/contact search navigation that loads older pages and highlights the target for 1.4 seconds.
- Emoji-only rendering for presentation emoji, modifiers, ZWJ sequences, flags, variation sequences, and keycaps.
- Fail-closed privacy locking when the Android activity leaves the foreground.
- Native compact/expanded navigation: compact screens retain single-pane behavior; widths at or above 840dp show the conversation dashboard and selected chat together.
- React-equivalent Contact Info mini previews (media, documents, then links), normalized/deduplicated URLs, newest-first ordering, counts, and loaded-history pagination.
- Explicit failed delivery/read acknowledgement retention with a visible manual retry action; reconnect alone no longer silently repeats a known failure.
- Stable privacy-renewal fencing across foreground, token, login-session, and account boundaries.
- Production-safe invitation preview gating through an explicit debug Gradle property (disabled by default).
- App-private camera draft cleanup after removal, successful send, abandoned capture, or later composer reconciliation.

## Remaining-work status

| Requested area | Status | Source/test evidence |
|---|---|---|
| Expanded-width two-pane layout | COMPLETE | `MainActivity` 840dp policy and shared list/chat ViewModels; breakpoint unit test |
| Contact Info previews/counts/navigation | COMPLETE | `ChatContentIndex`, `ContactDetailsUi`, normalization/preview unit tests |
| Failed delivery/read recovery | COMPLETE | Session-owned failed ID/key tracking, manual retry UI, coordinator regression test |
| Privacy renewal/background protection | COMPLETE | Renewal fence plus fail-closed lifecycle; source tests added |
| Privacy physical lifecycle verification | BLOCKED | No device connected in this pass |
| Invitation preview and user-search verification | COMPLETE | Explicit disabled-by-default preview flag; both server search routes verified equivalent for exact normalized input |
| Shared-content pagination parity | COMPLETE | Uses the loaded message-history cursor, matching React; no unsupported endpoint |
| Attachment lifecycle second audit | COMPLETE | Local URI persistence, app-private camera cleanup, cancellation, partial retry, expiry reset and stable operation ID |
| Automatic pagination/highlight/emoji-only | COMPLETE | Existing policy/Unicode tests and verified 1.4-second navigation code |
| Unit/build/lint verification | COMPLETE | 88 unit tests, Kotlin compile, APK assembly and lint passed |
| Current connected instrumentation | BLOCKED | Gradle androidTest packaging passed; execution stopped at “No connected devices” |
| Live two-account React↔Android verification | BLOCKED | Backend reachable, but device and authorized accounts unavailable |
| Missing source implementation found in final audit | COMPLETE | No additional verified React business-logic gap remains in the requested scope; runtime-only items remain explicitly blocked |

## Verified contracts

### SignalR

| Contract | Server signature | Android |
|---|---|---|
| SendMessage | `SendMessage(SendMessageDto)` | Existing connection; text, reply ID, ordered attachment IDs, location, clientMessageId |
| GetMessages | conversation ID, page, page size | Existing paged history path |
| MarkDelivered | message ID | Existing coordinator-owned acknowledgement |
| MarkRead | conversation ID | Android correctly passes conversation ID |
| AuthorizePrivacy | token | Existing coordinator connection |
| Edit/Delete/Typing/Presence | Existing hub methods | Existing single SignalR client/coordinator |

The server translates expired pending files to the exact Hub error `pending_attachments_unavailable`. Android now classifies this separately from an uncertain transport outcome.

### REST

Both user-search routes exist and call the same service:

- `GET /api/users/search?q=...`
- `GET /api/conversations/search?mobileNumber=...`

Android retains the working users route because input is normalized and validated before the request and no behavioral difference was proven for valid exact mobile-number searches. Attachments use the existing capabilities/upload/delete/download endpoints only.

## Confirmed defect report

| ID | Problem and root cause | Correction | Verification |
|---|---|---|---|
| PAR-ATT-01 | Picker callback uploaded immediately; local selection and server upload were coupled. | Added local draft metadata/state and moved upload into the Send operation. | Unit tests plus compile/build |
| PAR-ATT-02 | Generic SignalR failure handling could not recover an expired pending batch. | Added exact error classification, clears all stale IDs, retains URIs/text/reply/order, and retries with the same clientMessageId. | Unit tests |
| PAR-ATT-03 | Per-file upload failure had no persistent retry state. | Added Selected/Uploading/Uploaded/Failed/RetryRequired/Cancelled states and preserves failed drafts. | Unit tests |
| PAR-HIST-01 | Older history required a button. | Added threshold-driven loading with duplicate/loading/error guards; button remains as fallback. | Policy unit tests; device UI pending |
| PAR-NAV-01 | Reply navigation only worked for loaded messages and had no highlight. | Loads older pages until found/end and highlights for the React-verified 1.4 seconds. | Source/unit policy review; device UI pending |
| PAR-EMOJI-01 | Emoji-only messages used normal text typography. | Added Unicode-aware detection and larger native typography without removing actions/timestamps/receipts. | Unit tests |
| PAR-PRIV-01 | A valid privacy grant could remain in Compose state after Android backgrounding. | Foreground transition now fails closed through the existing revoke/clear path. | Lifecycle source review and instrumentation tests; live background test pending |
| PAR-PRIV-02 | A delayed renewal response could publish after background, logout, account replacement, expiry, or revocation. | Added an owner/token/foreground renewal fence before publishing renewed expiry. | New instrumentation tests compile; execution currently blocked by no device |
| PAR-REC-01 | Android immediately retried delivery/read acknowledgements, unlike React's retained failed-operation state. | One attempt is made, the failed key/IDs remain session-bound, and the dashboard exposes explicit retry. | Coordinator regression test; Compose read path source verification |
| PAR-UI-01 | Expanded devices still used compact navigation. | Added a native 40/60 dashboard/chat pane at 840dp+, preserving the same ViewModels and privacy gates. | Width-policy unit test; tablet device verification pending |
| PAR-CONTACT-01 | Contact Info lacked React's latest combined mini previews and URL canonicalization. | Added grouped three-item preview selection, secure image thumbnails, canonical URLs, deduplication, ordering, counts, and load-older control. | Shared-content unit tests |
| PAR-CFG-01 | Debug invitation preview was enabled by every debug build. | Added explicit `SANDESH_ENABLE_INVITATION_PREVIEW`; default remains false. | Unit test and build variant compilation |

## Feature parity matrix

| Feature group | React/backend source | Android status | Evidence / limitation |
|---|---|---|---|
| OTP, registration, JWT, session replacement, logout | Auth provider/controllers | COMPLETE MATCH | Existing tests and baseline build; live re-test pending |
| Conversation list, sections, pagination, actions | Conversation pages/controllers | COMPLETE/PARTIAL | Core paths implemented; tablet two-pane requires device verification |
| User search/new chat | Both backend search routes | COMPLETE MATCH | Existing ViewModel tests |
| SignalR ownership/reconnect/stale callback protection | MessageHistoryService/ChatHub | COMPLETE MATCH | Coordinator tests |
| Message history/send/receive/dedup | Chat hooks/Hub | COMPLETE MATCH | Existing tests |
| Reply/edit/delete/copy/info/receipts | ChatPanel/Hub | COMPLETE MATCH | Existing advanced messaging tests |
| Deferred attachments and expired recovery | useAttachmentDraft/Attachments/ChatService | COMPLETE MATCH after this pass | New tests; live upload pending |
| Delivery/read recovery | conversation activity/Hub | COMPLETE MATCH | Failed delivery IDs and read keys are retained, shown to the user, manually retried, and cleared on owner/session retirement; reconnect alone does not retry a known React-style failure |
| Privacy renewal and locked state | privacy hooks/controllers | COMPLETE, PENDING RUNTIME VERIFICATION | Renewal is fenced by exact session instance/token/foreground/expiry and background fails closed; new device tests are compiled but not executed this pass |
| Automatic history pagination | ChatPanel threshold | COMPLETE MATCH after this pass | Policy tests; scroll anchoring device test pending |
| Emoji picker/shortcodes/emoji-only | React picker and emoji-regex | COMPLETE MATCH after this pass | Catalog and emoji tests |
| Reply/search/shared-content navigation | ChatPanel/contact info | COMPLETE, PENDING RUNTIME VERIFICATION | Targets load older history until found/end and receive a 1.4-second highlight; shared content intentionally derives from loaded history like React |
| Contact info/shared media/links/docs | React Contact Info | COMPLETE, PENDING RUNTIME VERIFICATION | Latest combined previews, counts, normalized links, deduplication, ordering, loaded-history paging and secure image retrieval implemented |
| Responsive layouts | React breakpoints | COMPLETE, PENDING TABLET VERIFICATION | Compact single-pane retained; expanded 840dp+ list/chat two-pane implemented with shared state, archived/locked sections and privacy checks |
| Offline encrypted cache/account isolation | Android-specific retained feature | COMPLETE MATCH | 2 physical-device instrumentation tests passed |
| Release security/config | HTTPS release manifest/origin validation | COMPLETE MATCH | Baseline lint/build; production URL/signing intentionally not invented |

## Security notes

- No token, PIN, OTP, message content, or private attachment URI is logged.
- Local camera drafts stay in the app-private cache.
- Persistable document read access is requested only for selected content URIs.
- Upload operations are session/conversation bound and cancellation-aware.
- Locked-chat drafts remain excluded from the normal draft map/cache.
- Backend authorization remains authoritative for membership, blocks, privacy, edit/delete windows, and pending attachments.

## Remaining limitations

- Live React↔Android, backend restart, upload expiry, blocked-user, and privacy lifecycle scenarios require dedicated accounts and manual execution.
- Expanded/tablet two-pane behavior, resizing, keyboard, back-navigation and full system font-scale checks are implemented structurally but remain pending on a physical tablet/foldable.
- Shared-content indexing intentionally operates on downloaded history, matching React. “Load older shared items” advances the existing message-history cursor; no unsupported endpoint was added.
- A release APK was not generated because no production URL/signing configuration was supplied. Debug release verification is documented separately.
