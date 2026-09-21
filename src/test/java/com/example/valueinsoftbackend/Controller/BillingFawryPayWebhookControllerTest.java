package com.example.valueinsoftbackend.Controller;

import com.example.valueinsoftbackend.Model.Billing.BillingProviderWebhookSettlementResponse;
import com.example.valueinsoftbackend.Service.billing.BillingFawryPayWebhookSettlementService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * FawryPay had no controller test while the equivalent Paymob webhook did — an asymmetry
 * worth closing, because both take untrusted inbound money events over an unauthenticated
 * endpoint.
 *
 * `BillingFawryPayWebhookSettlementServiceTest` already covers signature verification and
 * event reservation, so this stays on what the controller itself decides: how the two
 * payload sources are combined before the service ever sees them.
 *
 * That combination is security-relevant. FawryPay can call back over GET or POST, and the
 * POST handler merges query parameters *over* the body. Anyone able to influence only the
 * URL can therefore override a field the body supplied. The service's signature check is
 * what makes that safe — but the precedence is deliberate, load-bearing, and easy to invert
 * by accident, so it is pinned here rather than left to inference.
 */
class BillingFawryPayWebhookControllerTest {

    private BillingFawryPayWebhookSettlementService settlementService;
    private BillingFawryPayWebhookController controller;

    @BeforeEach
    void setUp() {
        settlementService = mock(BillingFawryPayWebhookSettlementService.class);
        controller = new BillingFawryPayWebhookController(settlementService);
        when(settlementService.settleCallback(any())).thenReturn(response());
    }

    @SuppressWarnings("unchecked")
    private Map<String, ?> forwardedPayload() {
        ArgumentCaptor<Map<String, ?>> captor = ArgumentCaptor.forClass(Map.class);
        verify(settlementService).settleCallback(captor.capture());
        return captor.getValue();
    }

    @Test
    void forwardsQueryParametersFromAGetCallback() {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("merchantRefNumber", "ORDER-9001");
        params.put("statusCode", "200");

        ResponseEntity<BillingProviderWebhookSettlementResponse> result =
                controller.settleFawryPayGetWebhook(params);

        assertEquals(HttpStatus.OK, result.getStatusCode());
        assertEquals("ORDER-9001", forwardedPayload().get("merchantRefNumber"));
    }

    @Test
    void returnsTheSettlementResultUnchanged() {
        BillingProviderWebhookSettlementResponse expected = response();
        when(settlementService.settleCallback(any())).thenReturn(expected);

        ResponseEntity<BillingProviderWebhookSettlementResponse> result =
                controller.settleFawryPayGetWebhook(Map.of("merchantRefNumber", "ORDER-9001"));

        assertSame(expected, result.getBody());
    }

    @Test
    void forwardsTheBodyFromAPostCallback() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("merchantRefNumber", "ORDER-9002");
        body.put("paymentAmount", 250.00);

        controller.settleFawryPayPostWebhook(body, null);

        Map<String, ?> forwarded = forwardedPayload();
        assertEquals("ORDER-9002", forwarded.get("merchantRefNumber"));
        assertEquals(250.00, forwarded.get("paymentAmount"));
    }

    @Test
    void toleratesAPostWithNoBody() {
        // The body is declared `required = false`, so a provider posting everything on the
        // query string must not produce a null-pointer failure inside the merge.
        controller.settleFawryPayPostWebhook(null, Map.of("merchantRefNumber", "ORDER-9003"));

        assertEquals("ORDER-9003", forwardedPayload().get("merchantRefNumber"));
    }

    @Test
    void toleratesAPostWithNeitherBodyNorParameters() {
        controller.settleFawryPayPostWebhook(null, null);

        // An empty payload is the service's problem to reject, not a crash in the controller.
        assertTrue(forwardedPayload().isEmpty());
    }

    @Test
    void combinesBodyAndQueryParametersOnAPost() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("merchantRefNumber", "ORDER-9004");
        Map<String, String> params = new LinkedHashMap<>();
        params.put("signature", "abc123");

        controller.settleFawryPayPostWebhook(body, params);

        Map<String, ?> forwarded = forwardedPayload();
        assertEquals("ORDER-9004", forwarded.get("merchantRefNumber"));
        assertEquals("abc123", forwarded.get("signature"));
    }

    @Test
    void queryParametersOverrideTheBodyOnCollision() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("merchantRefNumber", "FROM-BODY");
        Map<String, String> params = new LinkedHashMap<>();
        params.put("merchantRefNumber", "FROM-QUERY");

        controller.settleFawryPayPostWebhook(body, params);

        // Deliberate: params are applied last. Inverting this would silently change which
        // source wins for a duplicated field, and the signature check downstream is what
        // stops that being exploitable.
        assertEquals("FROM-QUERY", forwardedPayload().get("merchantRefNumber"));
    }

    private BillingProviderWebhookSettlementResponse response() {
        return new BillingProviderWebhookSettlementResponse(
                "SETTLED", "FAWRYPAY", "evt-1", "ORDER-9001",
                10L, 20L, 30L, 40L, false);
    }
}
