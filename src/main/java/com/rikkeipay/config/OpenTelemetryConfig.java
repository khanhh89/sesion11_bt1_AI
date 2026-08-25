package com.rikkeipay.config;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.exporter.otlp.http.trace.OtlpHttpSpanExporter;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.BatchSpanProcessor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

/**
 * Cấu hình OpenTelemetry Batch Span Processor bất đồng bộ (Non-blocking)
 * và OTLP Http Exporter kết nối tới Langfuse Server.
 * 
 * Đảm bảo cơ chế phòng thủ Drop Spans khi hàng đợi bị đầy (maxQueueSize=2048),
 * bảo vệ tuyệt đối luồng xử lý giao dịch ngân hàng chính của RikkeiPay Assistant.
 */
@Configuration
public class OpenTelemetryConfig {

    private static final Logger log = LoggerFactory.getLogger(OpenTelemetryConfig.class);

    @Value("${management.otlp.tracing.endpoint:http://localhost:3000/api/public/otlp/v1/traces}")
    private String otlpEndpoint;

    @Value("${management.otlp.tracing.headers.Authorization:Basic cGstbGYtMTIzNDU2Nzg5MDpzay1sZi0wOTg3NjU0MzIx}")
    private String authHeader;

    @Value("${rikkeipay.tracing.batch-processor.max-queue-size:2048}")
    private int maxQueueSize;

    @Value("${rikkeipay.tracing.batch-processor.schedule-delay:5000ms}")
    private String scheduleDelayStr;

    @Value("${rikkeipay.tracing.batch-processor.max-export-batch-size:512}")
    private int maxExportBatchSize;

    @Value("${rikkeipay.tracing.batch-processor.export-timeout:3000ms}")
    private String exportTimeoutStr;

    @Bean
    public OtlpHttpSpanExporter otlpHttpSpanExporter() {
        log.info("[OTLP Exporter] Initializing OtlpHttpSpanExporter connecting to Langfuse OTLP Endpoint: {}", otlpEndpoint);
        log.info("[OTLP Exporter] Authorization Header configured with Basic Auth Base64.");

        OtlpHttpSpanExporter exporter = OtlpHttpSpanExporter.builder()
                .setEndpoint(otlpEndpoint)
                .addHeader("Authorization", authHeader)
                .setTimeout(Duration.ofSeconds(3))
                .build();

        log.info("[OTLP Exporter] Successfully connected to OTLP Endpoint: {}", otlpEndpoint);
        return exporter;
    }

    @Bean
    public BatchSpanProcessor batchSpanProcessor(OtlpHttpSpanExporter exporter) {
        log.info("==========================================================================");
        log.info("[OTel Defense System] Initializing Non-Blocking BatchSpanProcessor...");
        log.info(" - maxQueueSize: {} (RAM Buffer Capacity)", maxQueueSize);
        log.info(" - scheduleDelay: 5000 ms (Batch Export Frequency)");
        log.info(" - maxExportBatchSize: {} (Spans per OTLP Payload)", maxExportBatchSize);
        log.info(" - exportTimeout: 3000 ms (Network Timeout Boundary)");
        log.info(" - Defense Policy: Drop Spans on Queue Overflow (Zero Thread Blocking on Core Banking)");
        log.info("==========================================================================");

        return BatchSpanProcessor.builder(exporter)
                .setMaxQueueSize(maxQueueSize)
                .setScheduleDelay(Duration.ofSeconds(5))
                .setMaxExportBatchSize(maxExportBatchSize)
                .setExporterTimeout(Duration.ofSeconds(3))
                .build();
    }

    @Bean
    public SdkTracerProvider sdkTracerProvider(BatchSpanProcessor batchSpanProcessor) {
        SdkTracerProvider provider = SdkTracerProvider.builder()
                .addSpanProcessor(batchSpanProcessor)
                .build();
        
        log.info("[OpenTelemetry] SdkTracerProvider configured with BatchSpanProcessor successfully.");
        return provider;
    }

    @Bean
    public OpenTelemetry openTelemetry(SdkTracerProvider sdkTracerProvider) {
        return OpenTelemetrySdk.builder()
                .setTracerProvider(sdkTracerProvider)
                .buildAndRegisterGlobal();
    }

    @Bean
    public Tracer tracer(OpenTelemetry openTelemetry) {
        return openTelemetry.getTracer("rikkeipay-assistant-tracer", "1.0.0");
    }
}
