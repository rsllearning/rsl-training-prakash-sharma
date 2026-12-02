package com.fintech.sre.ledger.client;

import com.fintech.sre.ledger.service.LedgerExceptions.DownstreamServiceException;
import com.fintech.sre.ledger.service.LedgerExceptions.MerchantNotEligibleException;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.time.Duration;
import java.util.UUID;

/**
 * Synchronous REST client for verifying merchant risk profile and settlement SLA with payment-gateway.
 */
@Component
@Slf4j
public class PaymentGatewayClient {

    private final RestClient restClient;
    private final MeterRegistry meterRegistry;

    public record MerchantRiskSummary(
            UUID id,
            String merchantCode,
            String name,
            String riskTier,
            long dailyLimitMinor,
            int maxVelocityPerMinute,
            String settlementSla
    ) {
    }

    public PaymentGatewayClient(
            MeterRegistry meterRegistry,
            @Value("${fintech.services.payment-gateway-url:http://localhost:8081}") String baseUrl
    ) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofSeconds(2));
        requestFactory.setReadTimeout(Duration.ofSeconds(5));

        this.restClient = RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(requestFactory)
                .build();
        this.meterRegistry = meterRegistry;
    }

    public MerchantRiskSummary fetchMerchantProfile(String merchantCode, String correlationId) {
        try {
            RestClient.RequestHeadersSpec<?> spec = restClient.get()
                    .uri("/api/v1/risk/merchants/{merchantCode}", merchantCode);
            if (correlationId != null && !correlationId.isBlank()) {
                spec = spec.header("X-Correlation-Id", correlationId);
            }
            MerchantRiskSummary summary = spec.retrieve().body(MerchantRiskSummary.class);
            meterRegistry.counter("fintech.downstream.calls.total", "target", "payment-gateway", "status", "ok")
                    .increment();
            return summary;
        } catch (HttpClientErrorException.NotFound ex) {
            meterRegistry.counter("fintech.downstream.calls.total", "target", "payment-gateway", "status", "not_found")
                    .increment();
            throw new MerchantNotEligibleException("Merchant not found in payment-gateway: " + merchantCode);
        } catch (RestClientException ex) {
            meterRegistry.counter("fintech.downstream.calls.total", "target", "payment-gateway", "status", "error")
                    .increment();
            log.error("Downstream REST call to payment-gateway failed for merchant={} correlationId={}: {}",
                    merchantCode, correlationId, ex.getMessage());
            throw new DownstreamServiceException(
                    "payment-gateway unavailable while verifying merchant " + merchantCode, ex);
        }
    }
}
