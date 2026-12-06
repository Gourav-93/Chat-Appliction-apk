package com.example.sandesh.ui.chats

import com.example.sandesh.data.auth.SecureSessionStore.SessionRecord
import com.example.sandesh.data.conversations.ConversationCreationResult
import com.example.sandesh.data.users.UserSearchResult
import com.example.sandesh.data.users.InvitationResult
import com.example.sandesh.model.UserSummary
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NewChatViewModelTest {
    private val session = SessionRecord(
        token = "token",
        userId = "11111111-1111-1111-1111-111111111111",
        userName = "Current user",
        mobileNumber = "+919876543210",
        expiresAtMillis = Long.MAX_VALUE,
        backendOrigin = "https://example.test",
    )
    private val otherUser = UserSummary(
        id = "22222222-2222-2222-2222-222222222222",
        userName = "Other user",
        mobileNumber = "+919123456789",
    )

    @Test
    fun normalizeIndianMobileNumber_acceptsSupportedFormats() {
        val plain = normalizeIndianMobileNumber("9876543210")
        val countryCode = normalizeIndianMobileNumber("+91 98765-43210")
        val spaced = normalizeIndianMobileNumber("98765 43210")

        assertEquals("+919876543210", (plain as MobileNumberNormalization.Valid).e164)
        assertEquals("+919876543210", (countryCode as MobileNumberNormalization.Valid).e164)
        assertEquals("+919876543210", (spaced as MobileNumberNormalization.Valid).e164)
    }

    @Test
    fun normalizeIndianMobileNumber_rejectsInvalidInputsWithoutTruncating() {
        assertTrue(normalizeIndianMobileNumber("") is MobileNumberNormalization.Empty)
        assertTrue(
            normalizeIndianMobileNumber("98765") is MobileNumberNormalization.Invalid,
        )
        assertTrue(
            normalizeIndianMobileNumber("5876543210") is MobileNumberNormalization.Invalid,
        )
        assertTrue(
            normalizeIndianMobileNumber("98765432101") is MobileNumberNormalization.Invalid,
        )
        assertTrue(
            normalizeIndianMobileNumber("+1 9876543210") is MobileNumberNormalization.Invalid,
        )
        assertTrue(
            normalizeIndianMobileNumber("919876543210") is MobileNumberNormalization.Invalid,
        )
    }

    @Test
    fun search_preventsCurrentUserLookup() {
        val gateway = FakeGateway()
        val viewModel = viewModel(gateway)
        viewModel.bind(session)
        viewModel.updateMobileNumber("+91 98765-43210")

        viewModel.search(session)

        assertTrue(viewModel.state is NewChatUiState.InvalidInput)
        assertEquals(0, gateway.searchCalls)
    }

    @Test
    fun changingInput_rejectsStaleSearchResponse() {
        val firstResult = CompletableDeferred<UserSearchResult>()
        val firstUser = otherUser.copy(userName = "Stale")
        var firstRequest = true
        val gateway = FakeGateway(
            search = {
                if (firstRequest) {
                    firstRequest = false
                    withContext(NonCancellable) { firstResult.await() }
                } else {
                    UserSearchResult.Success(listOf(otherUser))
                }
            },
        )
        val viewModel = viewModel(gateway)
        viewModel.bind(session)
        viewModel.updateMobileNumber("9123456789")
        viewModel.search(session)

        viewModel.updateMobileNumber("9123456789 ")
        viewModel.search(session)
        assertEquals(
            otherUser,
            (viewModel.state as NewChatUiState.UserFound).user,
        )

        firstResult.complete(UserSearchResult.Success(listOf(firstUser)))
        assertEquals(
            otherUser,
            (viewModel.state as NewChatUiState.UserFound).user,
        )
    }

    @Test
    fun search_doesNotDuplicateSameActiveQuery() {
        val result = CompletableDeferred<UserSearchResult>()
        val gateway = FakeGateway(
            search = { result.await() },
        )
        val viewModel = viewModel(gateway)
        viewModel.bind(session)
        viewModel.updateMobileNumber("9123456789")

        viewModel.search(session)
        viewModel.search(session)

        assertEquals(1, gateway.searchCalls)
        result.complete(UserSearchResult.Success(listOf(otherUser)))
        assertTrue(viewModel.state is NewChatUiState.UserFound)
    }

    @Test
    fun retry_repeatsFailedSearchAndPublishesUser() {
        var shouldFail = true
        val gateway = FakeGateway(
            search = {
                if (shouldFail) {
                    shouldFail = false
                    UserSearchResult.Failure("Temporary failure", retryable = true)
                } else {
                    UserSearchResult.Success(listOf(otherUser))
                }
            },
        )
        val viewModel = viewModel(gateway)
        viewModel.bind(session)
        viewModel.updateMobileNumber("9123456789")

        viewModel.search(session)
        assertTrue(viewModel.state is NewChatUiState.ServerError)

        viewModel.retry(session)
        assertTrue(viewModel.state is NewChatUiState.UserFound)
        assertEquals(2, gateway.searchCalls)
    }

    @Test
    fun createConversation_publishesCreatingThenCreated() {
        val result = CompletableDeferred<ConversationCreationResult>()
        val gateway = FakeGateway(
            create = { result.await() },
        )
        val viewModel = viewModel(gateway)
        viewModel.bind(session)

        viewModel.createConversation(session, otherUser)
        assertTrue(viewModel.state is NewChatUiState.CreatingConversation)

        result.complete(ConversationCreationResult.Success(42))
        assertEquals(
            42,
            (viewModel.state as NewChatUiState.ConversationCreated).conversationId,
        )
        assertEquals(1, gateway.createCalls)
    }

    @Test
    fun unauthorizedSearch_publishesUnauthorizedState() {
        val gateway = FakeGateway(
            search = { UserSearchResult.Unauthorized },
        )
        val viewModel = viewModel(gateway)
        viewModel.bind(session)
        viewModel.updateMobileNumber("9123456789")

        viewModel.search(session)

        assertTrue(viewModel.state is NewChatUiState.Unauthorized)
    }

    @Test
    fun clearSession_cancelsWorkAndRemovesAccountState() {
        val result = CompletableDeferred<UserSearchResult>()
        val gateway = FakeGateway(search = { result.await() })
        val viewModel = viewModel(gateway)
        viewModel.bind(session)
        viewModel.updateMobileNumber("9123456789")
        viewModel.search(session)

        viewModel.clearSession()
        result.complete(UserSearchResult.Success(listOf(otherUser)))

        assertEquals("", viewModel.mobileNumber)
        assertEquals(NewChatUiState.Idle, viewModel.state)
    }

    @Test
    fun closingScreenDuringSearch_cancelsAndRejectsLateResponse() {
        val result = CompletableDeferred<UserSearchResult>()
        val gateway = FakeGateway(
            search = {
                withContext(NonCancellable) { result.await() }
            },
        )
        val viewModel = viewModel(gateway)
        viewModel.bind(session)
        viewModel.updateMobileNumber("9123456789")
        viewModel.search(session)

        viewModel.onScreenClosed()
        result.complete(UserSearchResult.Success(listOf(otherUser)))

        assertEquals("", viewModel.mobileNumber)
        assertEquals(NewChatUiState.Idle, viewModel.state)
    }

    @Test
    fun reopeningAfterClosingSearch_startsWithCleanStateAndCanSearchAgain() {
        val firstResult = CompletableDeferred<UserSearchResult>()
        var firstRequest = true
        val gateway = FakeGateway(
            search = {
                if (firstRequest) {
                    firstRequest = false
                    withContext(NonCancellable) { firstResult.await() }
                } else {
                    UserSearchResult.Success(listOf(otherUser))
                }
            },
        )
        val viewModel = viewModel(gateway)
        viewModel.bind(session)
        viewModel.updateMobileNumber("9123456789")
        viewModel.search(session)

        viewModel.onScreenClosed()
        viewModel.updateMobileNumber("+91 91234-56789")
        viewModel.search(session)

        assertEquals(
            otherUser,
            (viewModel.state as NewChatUiState.UserFound).user,
        )
        firstResult.complete(UserSearchResult.Success(emptyList()))
        assertTrue(viewModel.state is NewChatUiState.UserFound)
    }

    @Test
    fun createConversation_doesNotDuplicateActiveRequest() {
        val result = CompletableDeferred<ConversationCreationResult>()
        val gateway = FakeGateway(create = { result.await() })
        val viewModel = viewModel(gateway)
        viewModel.bind(session)

        viewModel.createConversation(session, otherUser)
        viewModel.createConversation(session, otherUser)

        assertEquals(1, gateway.createCalls)
        result.complete(ConversationCreationResult.Success(42))
        assertTrue(viewModel.state is NewChatUiState.ConversationCreated)
    }

    @Test
    fun retry_repeatsFailedCreationAndUsesServerConversationId() {
        var shouldFail = true
        val gateway = FakeGateway(
            create = {
                if (shouldFail) {
                    shouldFail = false
                    ConversationCreationResult.Failure(
                        "Temporary failure",
                        retryable = true,
                    )
                } else {
                    ConversationCreationResult.Success(84)
                }
            },
        )
        val viewModel = viewModel(gateway)
        viewModel.bind(session)

        viewModel.createConversation(session, otherUser)
        assertTrue(viewModel.state is NewChatUiState.ServerError)

        viewModel.retry(session)

        assertEquals(
            84,
            (viewModel.state as NewChatUiState.ConversationCreated).conversationId,
        )
        assertEquals(2, gateway.createCalls)
    }

    @Test
    fun unauthorizedCreation_publishesUnauthorizedState() {
        val gateway = FakeGateway(
            create = { ConversationCreationResult.Unauthorized },
        )
        val viewModel = viewModel(gateway)
        viewModel.bind(session)

        viewModel.createConversation(session, otherUser)

        assertTrue(viewModel.state is NewChatUiState.Unauthorized)
    }

    @Test
    fun sessionReplacementDuringSearch_rejectsOldSessionResponse() {
        val result = CompletableDeferred<UserSearchResult>()
        val gateway = FakeGateway(
            search = {
                withContext(NonCancellable) { result.await() }
            },
        )
        val replacementSession = SessionRecord(
            token = "replacement-token",
            userId = "33333333-3333-3333-3333-333333333333",
            userName = "Replacement user",
            mobileNumber = "+919999999999",
            expiresAtMillis = Long.MAX_VALUE,
            backendOrigin = "https://example.test",
        )
        val viewModel = viewModel(gateway)
        viewModel.bind(session)
        viewModel.updateMobileNumber("9123456789")
        viewModel.search(session)

        viewModel.bind(replacementSession)
        result.complete(UserSearchResult.Success(listOf(otherUser)))

        assertEquals("", viewModel.mobileNumber)
        assertEquals(NewChatUiState.Idle, viewModel.state)
    }

    @Test
    fun sessionCleanup_rejectsStaleConversationCreationResponse() {
        val result = CompletableDeferred<ConversationCreationResult>()
        val gateway = FakeGateway(
            create = {
                withContext(NonCancellable) { result.await() }
            },
        )
        val viewModel = viewModel(gateway)
        viewModel.bind(session)
        viewModel.createConversation(session, otherUser)

        viewModel.clearSession()
        result.complete(ConversationCreationResult.Success(99))

        assertEquals(NewChatUiState.Idle, viewModel.state)
    }

    @Test
    fun closingDuringCreation_keepsOperationForServerReconciliation() {
        val result = CompletableDeferred<ConversationCreationResult>()
        val gateway = FakeGateway(create = { result.await() })
        val viewModel = viewModel(gateway)
        viewModel.bind(session)
        viewModel.createConversation(session, otherUser)

        viewModel.onScreenClosed()
        assertTrue(viewModel.state is NewChatUiState.CreatingConversation)

        result.complete(ConversationCreationResult.Success(123))
        assertEquals(
            123,
            (viewModel.state as NewChatUiState.ConversationCreated).conversationId,
        )
    }

    @Test
    fun invitationPreviewOnlyAfterNoUserFound() {
        val gateway = FakeGateway()
        val vm = viewModel(gateway)
        vm.bind(session)
        vm.updateMobileNumber("9123456789")
        vm.invite(session)
        assertEquals(0, gateway.inviteCalls)
        vm.search(session)
        assertEquals(NewChatUiState.UserNotFound, vm.state)
        vm.invite(session)
        assertEquals(NewChatUiState.InvitationPreview("Invitation printed in backend terminal.", true), vm.state)
        assertEquals(1, gateway.inviteCalls)
        assertEquals(0, gateway.createCalls)
        vm.invite(session)
        assertEquals(1, gateway.inviteCalls)
    }

    @Test
    fun productionDisabledInvitationPreviewNeverCallsBackend() {
        val gateway = FakeGateway()
        val vm = viewModel(gateway, invitationEnabled = false)
        vm.bind(session)
        vm.updateMobileNumber("9123456789")
        vm.search(session)
        assertEquals(NewChatUiState.UserNotFound, vm.state)

        vm.invite(session)

        assertEquals(NewChatUiState.UserNotFound, vm.state)
        assertEquals(0, gateway.inviteCalls)
    }

    private fun viewModel(
        gateway: NewChatGateway,
        invitationEnabled: Boolean = true,
    ): NewChatViewModel =
        NewChatViewModel(
            gateway = gateway,
            scopeOverride = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            invitationEnabled = { invitationEnabled },
        )

    private class FakeGateway(
        private val search: suspend () -> UserSearchResult =
            { UserSearchResult.Success(emptyList()) },
        private val create: suspend () -> ConversationCreationResult =
            { ConversationCreationResult.Success(1) },
    ) : NewChatGateway {
        var searchCalls = 0
        var createCalls = 0
        var inviteCalls = 0

        override suspend fun previewInvitation(session: SessionRecord, mobileNumber: String): InvitationResult {
            inviteCalls++
            return InvitationResult.Success("Invitation printed in backend terminal.")
        }

        override suspend fun searchUsers(
            session: SessionRecord,
            normalizedMobileNumber: String,
        ): UserSearchResult {
            searchCalls++
            return search()
        }

        override suspend fun createConversation(
            session: SessionRecord,
            receiverId: String,
        ): ConversationCreationResult {
            createCalls++
            return create()
        }
    }
}
