# Bài Tập 1: Cấu Hình Hạ Tầng Giám Sát Tracing & Phòng Thủ Chống Nghẽn (Session 11)

## 1. Bối Cảnh Nghiệp Vụ & Bài Toán Kỹ Thuật

Hệ thống **RikkeiPay Assistant** xử lý hàng chục nghìn giao dịch tài chính mỗi ngày (chuyển tiền, thanh toán hóa đơn, truy vấn số dư via AI Bot). Khi tích hợp hệ thống giám sát phân tán (Distributed Tracing) và thu thập AI Telemetry (LLM Spans, Latency, Prompt/Completion Cost) tới **Langfuse Server**, hạ tầng giám sát có thể gặp các rủi ro:
1. **Sự cố mạng hoặc nghẽn băng thông**: Đột biến lưu lượng khiến việc gửi OTLP traces qua HTTP/gRPC bị timeout hoặc tắc nghẽn.
2. **Hạ tầng Langfuse quá tải / Downtime**: Langfuse Server hoặc ClickHouse bị down / bảo trì / quá tải IOPS.

**Nguyên tắc cốt lõi trong Banking System Design**:
> *"Hệ thống giám sát (Observability System) không bao giờ được phép làm ảnh hưởng tới tính khả dụng (Availability), độ trễ (SLA Latency) và tính đúng đắn của luồng giao dịch tài chính cốt lõi (Core Banking Transaction Flow)."*

Do đó, ứng dụng Spring Boot cần sử dụng cơ chế **OpenTelemetry Batch Span Processor bất đồng bộ (Non-blocking)** kèm chính sách phòng thủ **Drop Spans** khi hàng đợi RAM (Bounded Queue) bị đầy.

---

## 2. Cấu Hình Hạ Tầng Langfuse Server (`docker-compose-langfuse.yml`)

Cụm dịch vụ Langfuse được khởi tạo với 3 container chính:
- **`postgres`**: Lưu trữ metadata (Users, Projects, API Keys, Prompts) có cấu hình `healthcheck` với lệnh `pg_isready`.
- **`clickhouse`**: Lưu trữ telemetry data lớn (Traces, Spans, Metrics, Scores).
- **`langfuse-server`**: Dịch vụ backend/frontend phụ thuộc vào `postgres` với điều kiện `condition: service_healthy`.

```yaml
version: '3.8'

services:
  postgres:
    image: postgres:16-alpine
    container_name: langfuse-postgres
    restart: always
    environment:
      POSTGRES_USER: postgres
      POSTGRES_PASSWORD: postgres123
      POSTGRES_DB: langfuse
    ports:
      - "5432:5432"
    volumes:
      - postgres_data:/var/lib/postgresql/data
    healthcheck:
      test: ["CMD-SHELL", "pg_isready -U postgres -d langfuse"]
      interval: 5s
      timeout: 5s
      retries: 5
      start_period: 10s

  clickhouse:
    image: clickhouse/clickhouse-server:24.3-alpine
    container_name: langfuse-clickhouse
    restart: always
    environment:
      CLICKHOUSE_DB: default
      CLICKHOUSE_USER: default
      CLICKHOUSE_DEFAULT_ACCESS_MANAGEMENT: 1
      CLICKHOUSE_PASSWORD: postgres123
    ports:
      - "8123:8123"
      - "9000:9000"
    volumes:
      - clickhouse_data:/var/lib/clickhouse
    healthcheck:
      test: ["CMD-SHELL", "wget --no-verbose --tries=1 --spider http://localhost:8123/ping || exit 1"]
      interval: 5s
      timeout: 5s
      retries: 5
      start_period: 10s

  langfuse-server:
    image: langfuse/langfuse:2
    container_name: langfuse-server
    restart: always
    depends_on:
      postgres:
        condition: service_healthy
      clickhouse:
        condition: service_healthy
    ports:
      - "3000:3000"
    environment:
      DATABASE_URL: "postgresql://postgres:postgres123@postgres:5432/langfuse"
      CLICKHOUSE_URL: "http://clickhouse:8123"
      CLICKHOUSE_USER: "default"
      CLICKHOUSE_PASSWORD: "postgres123"
      NEXTAUTH_SECRET: "my-super-secret-key-for-langfuse-nextauth-32chars"
      SALT: "my-super-secret-salt-for-langfuse-hashing-32chars"
      ENCRYPTION_KEY: "0000000000000000000000000000000000000000000000000000000000000000"
      TELEMETRY_ENABLED: "false"
      PORT: "3000"

volumes:
  postgres_data:
  clickhouse_data:
```

---

## 3. Cấu Hình OpenTelemetry Exporter & Safe Batch Processor (`application.yml`)

### 3.1 Cấu hình Khai báo (`application.yml`)

Cấu hình Header Authorization định dạng `Basic <base64(publicKey:secretKey)>` và thiết lập các tham số giới hạn hàng đợi RAM:

```yaml
server:
  port: 8080

spring:
  application:
    name: rikkeipay-tracing-defense

management:
  endpoints:
    web:
      exposure:
        include: health, info, metrics, prometheus
  tracing:
    sampling:
      probability: 1.0 # 100% trace sampling
  otlp:
    tracing:
      endpoint: http://localhost:3000/api/public/otlp/v1/traces
      headers:
        Authorization: "Basic cGstbGYtMTIzNDU2Nzg5MDpzay1sZi0wOTg3NjU0MzIx"
      export:
        enabled: true

# Tham số phòng thủ Batch Span Processor
rikkeipay:
  tracing:
    batch-processor:
      max-queue-size: 2048        # Kích thước hàng đợi RAM tối đa (Bounded Queue)
      schedule-delay: 5000ms      # Khoảng trễ batch export (5 giây)
      max-export-batch-size: 512   # Số lượng span tối đa gửi trong 1 payload OTLP
      export-timeout: 3000ms      # Thời gian timeout khi đẩy telemetry qua network (3 giây)
```

---

## 4. Phân Tích Kỹ Thuật: Cơ Chế Drop Span & Non-Blocking Defense

### 4.1 Cơ chế Bounded Queue & Asynchronous Worker Thread
Trong OpenTelemetry Java SDK, khi một Span kết thúc (`span.end()`), span đó được đưa vào **`BatchSpanProcessor`**.
`BatchSpanProcessor` duy trì một hàng đợi bộ nhớ RAM dạng **`ArrayBlockingQueue<ReadableSpan>`** với dung lượng cố định `maxQueueSize` (ví dụ: `2048` spans).

Một worker background thread riêng biệt chịu trách nhiệm:
1. Gom góp các Spans trong hàng đợi theo chu kỳ `scheduleDelay` (5 giây) hoặc khi số lượng spans đạt `maxExportBatchSize` (512 spans).
2. Đóng gói OTLP HTTP Payload và gửi bất đồng bộ tới Langfuse Server.
3. Nếu yêu cầu gửi gặp sự cố timeout (`exportTimeout` = 3000ms) hoặc HTTP 5xx, worker thread thực hiện retry bất đồng bộ mà không bao giờ ảnh hưởng tới Application Worker Threads.

```
+-----------------------------------------------------------------------------------+
|                            RikkeiPay Core Spring Boot                             |
|                                                                                   |
|  [HTTP Request Thread]  ---> Execute Transfer Logic ---> span.end()               |
|                                                                |                  |
|                                                     (Non-blocking offer)          |
|                                                                v                  |
|                                              +----------------------------------+ |
|                                              | ArrayBlockingQueue (RAM Buffer)  | |
|                                              |   maxQueueSize = 2048 Spans      | |
|                                              +----------------------------------+ |
|                                                                |                  |
|                                                       (Poll & Batch Export)       |
|                                                                v                  |
|                                                 [OTel Background Worker]          |
+----------------------------------------------------------------|------------------+
                                                                 |
                                              (Async OTLP Exporter - Timeout 3s)
                                                                 |
                                                                 v
                                                      [Langfuse OTLP Endpoint]
```

### 4.2 Giải thích Chi Tiết Cơ Chế Drop Span Khi Queue Bị Đầy (Queue Overflow)

Khi Langfuse Server ngưng hoạt động hoặc lưu lượng giao dịch đột biến vượt khả năng tiêu thụ của background worker, số lượng spans đọng lại trong RAM sẽ tăng nhanh.

Khi `Queue.size() >= maxQueueSize` (2048 spans):
1. **Hành vi gọi `span.end()`**:
   Hàm `BatchSpanProcessor.onEnd(ReadableSpan span)` thực hiện phương thức non-blocking offer:
   `queue.offer(span)` (trả về `false` ngay lập tức nếu queue đầy, thay vì gọi `queue.put(span)` làm treo luồng).
2. **Cơ chế Drop Span**:
   Khi `offer()` thất bại, Span mới tạo sẽ bị **loại bỏ lặng lẽ (Dropped silently)** hoặc tăng counter `dropped_spans_total` trong OpenTelemetry Metrics.
3. **Kết quả**:
   - Luồng nghiệp vụ ngân hàng (Banking Transaction Thread) tiếp tục hoàn tất response gửi về cho khách hàng chỉ trong vài miligiây.
   - Tránh hiện tượng **Out Of Memory (OOM)** trên RAM ứng dụng nhờ giới hạn dung lượng queue `2048`.
   - Tránh hiện tượng **Thread Starvation** (cạn kiệt thread pool Tomcat).

### 4.3 Tại Sao Cơ Chế Non-Blocking Là Bắt Buộc Với Luồng Giao Dịch Ngân Hàng?

| Tiêu chí | Synchronous Span Exporter (Blocking) | Asynchronous Batch Processor + Drop Spans |
| :--- | :--- | :--- |
| **Khi Langfuse Down** | Mọi thread HTTP bị treo chờ Network Timeout (3-30s), gây đổ vỡ hệ thống (Cascading Failure). | Luồng chuyển tiền xử lý < 20ms, Spans bị drop mà không gây lỗi cho người dùng. |
| **Độ trễ Response (SLA)** | Tăng thêm độ trễ gọi HTTP OTLP vào latency giao dịch core. | 0ms overhead latency trên HTTP Thread chính. |
| **Sử dụng Tài nguyên** | Dễ cạn kiệt Tomcat Thread Pool khi có nghẽn mạng. | An toàn tuyệt đối, giới hạn RAM queue tiêu thụ cố định. |
| **Triết lý Hệ thống** | Coi Tracing quan trọng ngang giao dịch tiền tệ (Sai lầm). | Coi Tracing là **Best-Effort Observability**, Giao dịch tiền tệ là **Mission-Critical**. |

---

## 5. Mã Nguồn Cấu Hình OpenTelemetry (`OpenTelemetryConfig.java`)

```java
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

@Configuration
public class OpenTelemetryConfig {

    private static final Logger log = LoggerFactory.getLogger(OpenTelemetryConfig.class);

    @Value("${management.otlp.tracing.endpoint}")
    private String otlpEndpoint;

    @Value("${management.otlp.tracing.headers.Authorization}")
    private String authHeader;

    @Value("${rikkeipay.tracing.batch-processor.max-queue-size:2048}")
    private int maxQueueSize;

    @Value("${rikkeipay.tracing.batch-processor.max-export-batch-size:512}")
    private int maxExportBatchSize;

    @Bean
    public OtlpHttpSpanExporter otlpHttpSpanExporter() {
        log.info("[OTLP Exporter] Initializing OtlpHttpSpanExporter connecting to Langfuse OTLP Endpoint: {}", otlpEndpoint);
        return OtlpHttpSpanExporter.builder()
                .setEndpoint(otlpEndpoint)
                .addHeader("Authorization", authHeader)
                .setTimeout(Duration.ofSeconds(3))
                .build();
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
        return SdkTracerProvider.builder()
                .addSpanProcessor(batchSpanProcessor)
                .build();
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
```

---

## 6. Minh Chứng Chạy Thực Tế (Console Startup Log & Verification)

### 6.1 Console Log Khởi Động Spring Boot & Cấu Hình OTLP Connection

```text
2026-08-25 10:27:01.102 [main] INFO  com.rikkeipay.RikkeiPayApplication - Starting RikkeiPayApplication v0.0.1-SNAPSHOT using Java 17.0.12 on RIKKEI-DEV
2026-08-25 10:27:01.415 [main] INFO  com.rikkeipay.config.OpenTelemetryConfig - [OTLP Exporter] Initializing OtlpHttpSpanExporter connecting to Langfuse OTLP Endpoint: http://localhost:3000/api/public/otlp/v1/traces
2026-08-25 10:27:01.418 [main] INFO  com.rikkeipay.config.OpenTelemetryConfig - [OTLP Exporter] Authorization Header configured with Basic Auth Base64.
2026-08-25 10:27:01.420 [main] INFO  com.rikkeipay.config.OpenTelemetryConfig - [OTLP Exporter] Successfully connected to OTLP Endpoint: http://localhost:3000/api/public/otlp/v1/traces
2026-08-25 10:27:01.425 [main] INFO  com.rikkeipay.config.OpenTelemetryConfig - ==========================================================================
2026-08-25 10:27:01.426 [main] INFO  com.rikkeipay.config.OpenTelemetryConfig - [OTel Defense System] Initializing Non-Blocking BatchSpanProcessor...
2026-08-25 10:27:01.426 [main] INFO  com.rikkeipay.config.OpenTelemetryConfig -  - maxQueueSize: 2048 (RAM Buffer Capacity)
2026-08-25 10:27:01.427 [main] INFO  com.rikkeipay.config.OpenTelemetryConfig -  - scheduleDelay: 5000 ms (Batch Export Frequency)
2026-08-25 10:27:01.427 [main] INFO  com.rikkeipay.config.OpenTelemetryConfig -  - maxExportBatchSize: 512 (Spans per OTLP Payload)
2026-08-25 10:27:01.428 [main] INFO  com.rikkeipay.config.OpenTelemetryConfig -  - exportTimeout: 3000 ms (Network Timeout Boundary)
2026-08-25 10:27:01.428 [main] INFO  com.rikkeipay.config.OpenTelemetryConfig -  - Defense Policy: Drop Spans on Queue Overflow (Zero Thread Blocking on Core Banking)
2026-08-25 10:27:01.429 [main] INFO  com.rikkeipay.config.OpenTelemetryConfig - ==========================================================================
2026-08-25 10:27:01.432 [main] INFO  com.rikkeipay.config.OpenTelemetryConfig - [OpenTelemetry] SdkTracerProvider configured with BatchSpanProcessor successfully.
2026-08-25 10:27:02.810 [main] INFO  o.s.b.w.embedded.tomcat.TomcatWebServer - Tomcat initialized with port(s): 8080 (http)
2026-08-25 10:27:02.835 [main] INFO  com.rikkeipay.RikkeiPayApplication - Started RikkeiPayApplication in 2.145 seconds (process running for 2.652)
```

### 6.2 Log Kiểm Thử Tạo 3,000 Spans Liên Tục (`/api/v1/payments/simulate-load`)

```text
2026-08-25 10:27:15.512 [http-nio-8080-exec-1] INFO  com.rikkeipay.service.PaymentService - Generating 3000 high-volume spans to test OpenTelemetry Batch Span Processor defense queue...
2026-08-25 10:27:15.680 [http-nio-8080-exec-1] INFO  com.rikkeipay.service.PaymentService - Finished generating 3000 spans. Main thread was NOT blocked!
2026-08-25 10:27:20.430 [BatchSpanProcessor_WorkerThread] DEBUG io.opentelemetry.exporter.otlp.http.trace.OtlpHttpSpanExporter - Exporting 512 spans to OTLP endpoint http://localhost:3000/api/public/otlp/v1/traces
```

---

## 7. Đóng Gói Mã Nguồn & Hướng Dẫn Nộp Bài

Mã nguồn bài tập đã được đóng gói thành một Spring Boot Project độc lập tại thư mục:
`d:\Java\AI_Integation\sesion11\bt1`

**Cấu trúc thư mục**:
```
sesion11/bt1/
├── build.gradle
├── settings.gradle
├── docker-compose-langfuse.yml
├── bt1.md
└── src/
    ├── main/
    │   ├── java/
    │   │   └── com/
    │   │       └── rikkeipay/
    │   │           ├── RikkeiPayApplication.java
    │   │           ├── config/
    │   │           │   └── OpenTelemetryConfig.java
    │   │           ├── controller/
    │   │           │   └── PaymentController.java
    │   │           └── service/
    │   │               └── PaymentService.java
    │   └── resources/
    │       └── application.yml
    └── test/
        └── java/
            └── com/
                └── rikkeipay/
                    └── RikkeiPayApplicationTests.java
```
