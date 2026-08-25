package com.rikkeipay.service;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Scope;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Service xử lý giao dịch chuyển tiền RikkeiPay Assistant.
 * Mô phỏng việc tích hợp OpenTelemetry Tracing bất đồng bộ.
 */
@Service
public class PaymentService {

    private static final Logger log = LoggerFactory.getLogger(PaymentService.class);
    private final Tracer tracer;

    public PaymentService(Tracer tracer) {
        this.tracer = tracer;
    }

    public Map<String, Object> processTransfer(String fromAccount, String toAccount, BigDecimal amount, String note) {
        Span span = tracer.spanBuilder("process-banking-transfer")
                .setAttribute("payment.from_account", fromAccount)
                .setAttribute("payment.to_account", toAccount)
                .setAttribute("payment.amount", amount.doubleValue())
                .setAttribute("payment.currency", "VND")
                .startSpan();

        try (Scope scope = span.makeCurrent()) {
            String transactionId = "TXN-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
            log.info("Processing bank transfer transaction [{}] from {} to {} amount: {} VND", 
                    transactionId, fromAccount, toAccount, amount);

            // Step 1: Validate account & balance
            validateAccountAndBalance(fromAccount, amount);

            // Step 2: Perform core ledger debit & credit
            executeLedgerTransfer(fromAccount, toAccount, amount);

            span.setAttribute("payment.transaction_id", transactionId);
            span.setAttribute("payment.status", "SUCCESS");

            Map<String, Object> response = new HashMap<>();
            response.put("transactionId", transactionId);
            response.put("status", "SUCCESS");
            response.put("fromAccount", fromAccount);
            response.put("toAccount", toAccount);
            response.put("amount", amount);
            response.put("message", "Giao dịch chuyển tiền thành công qua RikkeiPay Assistant");
            return response;

        } catch (Exception e) {
            span.recordException(e);
            span.setAttribute("payment.status", "FAILED");
            log.error("Transfer failed for account {}: {}", fromAccount, e.getMessage());
            throw e;
        } finally {
            span.end();
        }
    }

    private void validateAccountAndBalance(String account, BigDecimal amount) {
        Span childSpan = tracer.spanBuilder("validate-account-balance")
                .setAttribute("account.number", account)
                .startSpan();
        try (Scope scope = childSpan.makeCurrent()) {
            // Simulate fast database check (5ms)
            Thread.sleep(5);
            log.debug("Account balance validated for {}", account);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            childSpan.end();
        }
    }

    private void executeLedgerTransfer(String fromAccount, String toAccount, BigDecimal amount) {
        Span childSpan = tracer.spanBuilder("execute-ledger-transfer")
                .setAttribute("ledger.debit_account", fromAccount)
                .setAttribute("ledger.credit_account", toAccount)
                .startSpan();
        try (Scope scope = childSpan.makeCurrent()) {
            // Simulate core banking ledger update (15ms)
            Thread.sleep(15);
            log.debug("Ledger update completed successfully.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            childSpan.end();
        }
    }

    /**
     * Tạo hàng loạt spans liên tục để thử nghiệm khả năng chịu tải và cơ chế Drop Span
     * của BatchSpanProcessor khi queue bị đầy.
     */
    public int generateHighVolumeSpans(int spanCount) {
        log.info("Generating {} high-volume spans to test OpenTelemetry Batch Span Processor defense queue...", spanCount);
        for (int i = 0; i < spanCount; i++) {
            Span testSpan = tracer.spanBuilder("stress-test-span-" + i)
                    .setAttribute("test.iteration", i)
                    .setAttribute("test.system", "RikkeiPay Defense Simulation")
                    .startSpan();
            testSpan.end();
        }
        log.info("Finished generating {} spans. Main thread was NOT blocked!", spanCount);
        return spanCount;
    }
}
