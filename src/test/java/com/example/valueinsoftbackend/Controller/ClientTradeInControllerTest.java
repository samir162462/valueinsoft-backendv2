package com.example.valueinsoftbackend.Controller;

import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.Request.ClientTradeInPaymentRequest;
import com.example.valueinsoftbackend.Service.client.ClientTradeInService;
import com.example.valueinsoftbackend.notification.producer.NotificationPilotIntegrationService;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.math.BigDecimal;
import java.security.Principal;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Client trade-in reads and the payment that settles what the shop owes a client.
 *
 * <p>The four reads are thin, so the tests cover the two things a controller can still get wrong:
 * which capability guards which endpoint — the statement is gated separately from the trade-in
 * views, so a client's full financial statement is not reachable with the lighter permission — and
 * the paging defaults that a caller relies on.
 *
 * <p>The payment endpoint carries the real logic: a replayed request must answer 200 rather than
 * 201 so a retrying client can tell "already done" from "done now", and the optional notification
 * integration must not break the payment when it is absent. The replay distinction is where a
 * defect turned up — see {@link #anIdempotentReplayStillFiresThePaymentNotificationAgain}.
 *
 * <p>Checked while writing: all four capabilities here are declared {@code scope_type = 'company'}
 * in {@code V134}, so the null branch on the reads is correct (see §0g). The payment endpoint
 * passes the body's branch rather than a null, which is stricter still.
 */
class ClientTradeInControllerTest {

    private static final int COMPANY_ID = 7;
    private static final int BRANCH_ID = 3;
    private static final int CLIENT_ID = 512;
    private static final String CALLER = "amina";

    private ClientTradeInService clientTradeInService;
    private AuthorizationService authorizationService;
    private NotificationPilotIntegrationService notificationPilotIntegrationService;
    private ClientTradeInController controller;

    private final Principal principal = () -> CALLER;

    @BeforeEach
    void setUp() {
        clientTradeInService = Mockito.mock(ClientTradeInService.class);
        authorizationService = Mockito.mock(AuthorizationService.class);
        notificationPilotIntegrationService = Mockito.mock(NotificationPilotIntegrationService.class);

        controller = new ClientTradeInController(clientTradeInService, authorizationService);
        controller.setNotificationPilotIntegrationService(notificationPilotIntegrationService);
    }

    // ---------------------------------------------------------------------
    // Reads
    // ---------------------------------------------------------------------

    @Test
    void theThreeTradeInViewsShareOneCapability() {
        when(clientTradeInService.getSummary(anyInt(), anyInt())).thenReturn(Map.of());
        when(clientTradeInService.listTradeIns(anyInt(), anyInt(), anyInt(), anyInt())).thenReturn(Map.of());
        when(clientTradeInService.listPayments(anyInt(), anyInt(), anyInt(), anyInt())).thenReturn(Map.of());

        controller.summary(COMPANY_ID, CLIENT_ID, principal);
        controller.tradeIns(COMPANY_ID, CLIENT_ID, 0, 20, principal);
        controller.payments(COMPANY_ID, CLIENT_ID, 0, 20, principal);

        verify(authorizationService, times(3)).assertAuthenticatedCapability(
                CALLER, COMPANY_ID, null, "clients.tradein.view");
    }

    @Test
    void theStatementIsGatedSeparatelyFromTheTradeInViews() {
        // A seller statement is the client's whole financial position with the shop, so it sits
        // behind its own capability rather than riding along with the trade-in list.
        when(clientTradeInService.getStatement(anyInt(), anyInt())).thenReturn(Map.of());

        controller.statement(COMPANY_ID, CLIENT_ID, principal);

        verify(authorizationService).assertAuthenticatedCapability(
                CALLER, COMPANY_ID, null, "clients.statement.view");
        verify(authorizationService, never()).assertAuthenticatedCapability(
                anyString(), any(), any(), eq("clients.tradein.view"));
    }

    @Test
    void aDeniedCapabilityStopsTheReadBeforeTheServiceIsCalled() {
        doThrow(new ApiException(HttpStatus.FORBIDDEN, "CAPABILITY_DENIED", "denied"))
                .when(authorizationService).assertAuthenticatedCapability(
                        CALLER, COMPANY_ID, null, "clients.statement.view");

        assertEquals("CAPABILITY_DENIED", assertThrows(ApiException.class, () ->
                controller.statement(COMPANY_ID, CLIENT_ID, principal)).getCode());

        verify(clientTradeInService, never()).getStatement(anyInt(), anyInt());
    }

    @Test
    void pagingArgumentsReachTheServiceInPosition() {
        // page and size are adjacent ints with the same type; a transposition would silently
        // return the wrong slice rather than failing.
        when(clientTradeInService.listTradeIns(anyInt(), anyInt(), anyInt(), anyInt())).thenReturn(Map.of());
        when(clientTradeInService.listPayments(anyInt(), anyInt(), anyInt(), anyInt())).thenReturn(Map.of());

        controller.tradeIns(COMPANY_ID, CLIENT_ID, 2, 50, principal);
        controller.payments(COMPANY_ID, CLIENT_ID, 3, 75, principal);

        verify(clientTradeInService).listTradeIns(COMPANY_ID, CLIENT_ID, 2, 50);
        verify(clientTradeInService).listPayments(COMPANY_ID, CLIENT_ID, 3, 75);
    }

    @Test
    void readResponsesArePassedBackUntouched() {
        Map<String, Object> summary = Map.of("payableBalance", 1500);
        when(clientTradeInService.getSummary(COMPANY_ID, CLIENT_ID)).thenReturn(summary);

        assertSame(summary, controller.summary(COMPANY_ID, CLIENT_ID, principal));
    }

    // ---------------------------------------------------------------------
    // Payment
    // ---------------------------------------------------------------------

    @Test
    void payingAClientAuthorizesAgainstTheBranchInTheBody() {
        // Stricter than the reads, and correctly so: a payment belongs to a branch, and the
        // caller must hold the capability for the branch they claim to be paying from.
        stubPayment(paymentResponse(9001L, false));

        controller.payClient(COMPANY_ID, request(), principal);

        verify(authorizationService).assertAuthenticatedCapability(
                CALLER, COMPANY_ID, BRANCH_ID, "clients.payment.create");
    }

    @Test
    void aDeniedPaymentCapabilityStopsTheRequestBeforeAnyMoneyMoves() {
        doThrow(new ApiException(HttpStatus.FORBIDDEN, "CAPABILITY_DENIED", "denied"))
                .when(authorizationService).assertAuthenticatedCapability(
                        CALLER, COMPANY_ID, BRANCH_ID, "clients.payment.create");

        assertThrows(ApiException.class, () -> controller.payClient(COMPANY_ID, request(), principal));

        verify(clientTradeInService, never()).payClient(anyInt(), anyString(), any());
        verify(notificationPilotIntegrationService, never()).afterFinancePaymentSent(
                anyInt(), anyInt(), anyLong(), anyString(), any(), any(), anyString());
    }

    @Test
    void theCallerIsRecordedAsTheActorOnThePayment() {
        stubPayment(paymentResponse(9001L, false));

        controller.payClient(COMPANY_ID, request(), principal);

        verify(clientTradeInService).payClient(eq(COMPANY_ID), eq(CALLER), any());
    }

    @Test
    void aNewPaymentAnswersCreated() {
        stubPayment(paymentResponse(9001L, false));

        ResponseEntity<Map<String, Object>> response = controller.payClient(COMPANY_ID, request(), principal);

        assertEquals(HttpStatus.CREATED, response.getStatusCode());
    }

    @Test
    void aReplayedPaymentAnswersOkSoTheClientCanTellItAlreadyHappened() {
        // The distinction a retrying client depends on: 201 means this call created the payment,
        // 200 means an earlier one did. Collapsing them would make a network retry look like a
        // second payment.
        stubPayment(paymentResponse(9001L, true));

        ResponseEntity<Map<String, Object>> response = controller.payClient(COMPANY_ID, request(), principal);

        assertEquals(HttpStatus.OK, response.getStatusCode());
    }

    @Test
    void aMissingOrNonBooleanReplayFlagIsTreatedAsANewPayment() {
        // Boolean.TRUE.equals(...) means anything that is not literally Boolean.TRUE reads as a
        // fresh payment. Worth knowing: if the service ever returned the string "true", every
        // replay would answer 201 and a retrying client would believe it had paid twice.
        Map<String, Object> noFlag = paymentResponse(9001L, false);
        noFlag.remove("idempotentReplay");
        stubPayment(noFlag);
        assertEquals(HttpStatus.CREATED,
                controller.payClient(COMPANY_ID, request(), principal).getStatusCode());

        Map<String, Object> stringFlag = paymentResponse(9002L, false);
        stringFlag.put("idempotentReplay", "true");
        stubPayment(stringFlag);
        assertEquals(HttpStatus.CREATED,
                controller.payClient(COMPANY_ID, request(), principal).getStatusCode());
    }

    @Test
    void theServiceResponseIsReturnedAsTheBody() {
        Map<String, Object> body = paymentResponse(9001L, false);
        stubPayment(body);

        assertSame(body, controller.payClient(COMPANY_ID, request(), principal).getBody());
    }

    // ---------------------------------------------------------------------
    // The notification integration
    // ---------------------------------------------------------------------

    @Test
    void aSuccessfulPaymentNotifiesWithTheIdentifiersItJustCreated() {
        stubPayment(paymentResponse(9001L, false));

        controller.payClient(COMPANY_ID, request(), principal);

        verify(notificationPilotIntegrationService).afterFinancePaymentSent(
                eq(COMPANY_ID), eq(BRANCH_ID), eq(9001L), eq("client_trade_in_payment"),
                eq(new BigDecimal("450.00")), isNull(), eq(CALLER));
    }

    @Test
    void anIdempotentReplayStillFiresThePaymentNotificationAgain() {
        // Recorded, not endorsed. The notification block is guarded only on the integration being
        // present and paymentId being a Number — there is no `!replay` check. So the service
        // correctly refuses to pay twice, the endpoint correctly answers 200, and the notification
        // is sent a second time anyway.
        //
        // The whole point of the idempotency key is that a retry is a no-op; this makes it a no-op
        // that still notifies. A client retrying after a timeout produces one payment and two
        // "payment sent" notifications. Gating the block on `!replay` is a one-line fix.
        stubPayment(paymentResponse(9001L, true));

        controller.payClient(COMPANY_ID, request(), principal);

        verify(notificationPilotIntegrationService, times(1)).afterFinancePaymentSent(
                anyInt(), anyInt(), anyLong(), anyString(), any(), any(), anyString());
    }

    @Test
    void aPaymentSucceedsWhenTheNotificationIntegrationIsAbsent() {
        // The setter is @Autowired(required = false), so deployments without the pilot leave it
        // null. The null check is what keeps the payment endpoint working there.
        ClientTradeInController withoutPilot =
                new ClientTradeInController(clientTradeInService, authorizationService);
        stubPayment(paymentResponse(9001L, false));

        assertDoesNotThrow(() -> withoutPilot.payClient(COMPANY_ID, request(), principal));
    }

    @Test
    void noNotificationIsSentWhenThePaymentIdIsNotANumber() {
        // Recorded as a silent path: the guard is `instanceof Number`, so a service returning the
        // id as a String skips the notification with no error and no log. The payment still
        // succeeds and still answers 201, so nothing surfaces.
        Map<String, Object> stringId = paymentResponse(9001L, false);
        stringId.put("paymentId", "9001");
        stubPayment(stringId);

        ResponseEntity<Map<String, Object>> response = controller.payClient(COMPANY_ID, request(), principal);

        assertEquals(HttpStatus.CREATED, response.getStatusCode());
        verify(notificationPilotIntegrationService, never()).afterFinancePaymentSent(
                anyInt(), anyInt(), anyLong(), anyString(), any(), any(), anyString());
    }

    // ---------------------------------------------------------------------
    // Fixtures
    // ---------------------------------------------------------------------

    private void stubPayment(Map<String, Object> response) {
        Mockito.reset(clientTradeInService);
        when(clientTradeInService.payClient(anyInt(), anyString(), any())).thenReturn(response);
    }

    private Map<String, Object> paymentResponse(long paymentId, boolean replay) {
        Map<String, Object> response = new HashMap<>();
        response.put("paymentId", paymentId);
        response.put("idempotentReplay", replay);
        return response;
    }

    private ClientTradeInPaymentRequest request() {
        ClientTradeInPaymentRequest request = new ClientTradeInPaymentRequest();
        request.setBranchId(BRANCH_ID);
        request.setClientId(CLIENT_ID);
        request.setAmount(new BigDecimal("450.00"));
        request.setPaymentMethod("cash");
        request.setNotes("settled in store");
        request.setIdempotencyKey("idem-1");
        return request;
    }
}
