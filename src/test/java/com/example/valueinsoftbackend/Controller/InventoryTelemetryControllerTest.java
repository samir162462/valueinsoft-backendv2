package com.example.valueinsoftbackend.Controller;

import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.Request.Inventory.InventoryClientTelemetryRequest;
import com.example.valueinsoftbackend.Service.inventory.InventoryObservabilityMetrics;
import com.example.valueinsoftbackend.Service.security.AuthorizationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.mockito.Mockito;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.security.Principal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;

/**
 * Client-side inventory telemetry. One endpoint, but the capability it picked is worth recording.
 *
 * <p>Posting a telemetry event is a write — it increments server-side counters and timers — and it
 * is gated on {@code inventory.item.read}. That is a deliberate and reasonable choice: telemetry
 * carries no tenant data worth protecting, and requiring a write capability would mean read-only
 * users produced no metrics, quietly biasing every measurement toward the people who edit things.
 *
 * <p>The cost of the choice is that anyone who can read inventory can push events, and the event
 * and outcome values become metric tag values. The enums are what bound that: both fields are
 * closed sets, so the tag cardinality is fixed no matter what a client sends. A test below pins
 * the whole {@code Event} × {@code Outcome} grid reaching the recorder unchanged, so that widening
 * either enum to a free-text field has to be a decision rather than an accident.
 */
class InventoryTelemetryControllerTest {

    private static final String CALLER = "khaled";
    private static final int COMPANY_ID = 5;
    private static final int BRANCH_ID = 6;

    private InventoryObservabilityMetrics metrics;
    private AuthorizationService authorizationService;
    private InventoryTelemetryController controller;

    private final Principal principal = () -> CALLER;

    @BeforeEach
    void setUp() {
        metrics = Mockito.mock(InventoryObservabilityMetrics.class);
        authorizationService = Mockito.mock(AuthorizationService.class);
        controller = new InventoryTelemetryController(metrics, authorizationService);
    }

    @Test
    void recordingAnEventIsGatedOnItemRead() {
        controller.record(event(InventoryClientTelemetryRequest.Event.SEARCH_COMPLETED,
                InventoryClientTelemetryRequest.Outcome.SUCCESS), principal);

        verify(authorizationService).assertAuthenticatedCapability(
                CALLER, COMPANY_ID, BRANCH_ID, "inventory.item.read");
    }

    @Test
    void theTenantComesFromTheEventBodyAndIsCheckedAsGiven() {
        // Telemetry is posted by the branch UI, which knows where it is. The capability check
        // resolves the tenant itself and refuses a company or branch the caller does not belong
        // to, so a forged pair in the body buys nothing.
        InventoryClientTelemetryRequest request = new InventoryClientTelemetryRequest(
                41, 88, InventoryClientTelemetryRequest.Event.WORKSPACE_VIEW,
                InventoryClientTelemetryRequest.Outcome.SUCCESS, 120L, 30L);

        controller.record(request, principal);

        verify(authorizationService).assertAuthenticatedCapability(
                CALLER, 41, 88, "inventory.item.read");
    }

    @Test
    void aDeniedCallerRecordsNoMetric() {
        // Worth having because the failure mode is silent: an unauthorized event that still
        // incremented a counter would not show up anywhere except as drifting numbers.
        Mockito.doThrow(new ApiException(HttpStatus.FORBIDDEN, "CAPABILITY_DENIED", "denied"))
                .when(authorizationService).assertAuthenticatedCapability(
                        anyString(), anyInt(), anyInt(), anyString());

        assertThrows(ApiException.class, () -> controller.record(
                event(InventoryClientTelemetryRequest.Event.IMPORT_COMPLETED,
                        InventoryClientTelemetryRequest.Outcome.FAILURE), principal));

        Mockito.verifyNoInteractions(metrics);
    }

    @Test
    void theCheckPrecedesTheRecording() {
        InOrder order = inOrder(authorizationService, metrics);

        controller.record(event(InventoryClientTelemetryRequest.Event.WORKSPACE_VIEW,
                InventoryClientTelemetryRequest.Outcome.SUCCESS), principal);

        order.verify(authorizationService).assertAuthenticatedCapability(
                anyString(), anyInt(), anyInt(), anyString());
        order.verify(metrics).recordClientEvent(any());
    }

    @Test
    void everyEventAndOutcomeCombinationReachesTheRecorderUnchanged() {
        // The two enums are what keep metric tag cardinality bounded. Walking the full grid means
        // a new Event constant that the controller silently dropped, or a mapping introduced
        // between the wire value and the tag, would fail here.
        for (InventoryClientTelemetryRequest.Event kind : InventoryClientTelemetryRequest.Event.values()) {
            for (InventoryClientTelemetryRequest.Outcome outcome : InventoryClientTelemetryRequest.Outcome.values()) {
                Mockito.clearInvocations(metrics);
                InventoryClientTelemetryRequest request = event(kind, outcome);

                controller.record(request, principal);

                verify(metrics).recordClientEvent(request);
            }
        }
    }

    @Test
    void anAcceptedEventAnswers202WithNoBody() {
        // 202 rather than 201 or 204: the server has taken the event, and nothing was created for
        // the client to fetch. An empty body keeps the response cheap on a call the UI makes often.
        ResponseEntity<Void> response = controller.record(
                event(InventoryClientTelemetryRequest.Event.RECEIPT_COMPLETED,
                        InventoryClientTelemetryRequest.Outcome.SUCCESS), principal);

        assertEquals(HttpStatus.ACCEPTED, response.getStatusCode());
        assertNull(response.getBody());
    }

    private InventoryClientTelemetryRequest event(InventoryClientTelemetryRequest.Event kind,
                                                 InventoryClientTelemetryRequest.Outcome outcome) {
        return new InventoryClientTelemetryRequest(COMPANY_ID, BRANCH_ID, kind, outcome, 250L, 12L);
    }
}
