package com.rikkeipay.controller;

import com.rikkeipay.service.PaymentService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;

/**
 * REST API Controller xử lý các yêu cầu chuyển tiền và kiểm thử hạ tầng Tracing.
 */
@RestController
@RequestMapping("/api/v1/payments")
public class PaymentController {

    private final PaymentService paymentService;

    public PaymentController(PaymentService paymentService) {
        this.paymentService = paymentService;
    }

    @PostMapping("/transfer")
    public ResponseEntity<Map<String, Object>> transfer(@RequestBody TransferRequest request) {
        Map<String, Object> result = paymentService.processTransfer(
                request.getFromAccount(),
                request.getToAccount(),
                request.getAmount(),
                request.getNote()
        );
        return ResponseEntity.ok(result);
    }

    @PostMapping("/simulate-load")
    public ResponseEntity<Map<String, Object>> simulateLoad(@RequestParam(defaultValue = "3000") int spanCount) {
        int createdSpans = paymentService.generateHighVolumeSpans(spanCount);
        
        Map<String, Object> response = new HashMap<>();
        response.put("status", "SUCCESS");
        response.put("generatedSpans", createdSpans);
        response.put("queueMaxCapacity", 2048);
        response.put("defenseMechanism", "Non-blocking BatchSpanProcessor (Drop Spans on overflow)");
        response.put("message", "Đã tạo thành công " + createdSpans + " spans. Luồng giao dịch chính hoàn toàn không bị treo.");

        return ResponseEntity.ok(response);
    }

    public static class TransferRequest {
        private String fromAccount;
        private String toAccount;
        private BigDecimal amount;
        private String note;

        public String getFromAccount() {
            return fromAccount;
        }

        public void setFromAccount(String fromAccount) {
            this.fromAccount = fromAccount;
        }

        public String getToAccount() {
            return toAccount;
        }

        public void setToAccount(String toAccount) {
            this.toAccount = toAccount;
        }

        public BigDecimal getAmount() {
            return amount;
        }

        public void setAmount(BigDecimal amount) {
            this.amount = amount;
        }

        public String getNote() {
            return note;
        }

        public void setNote(String note) {
            this.note = note;
        }
    }
}
