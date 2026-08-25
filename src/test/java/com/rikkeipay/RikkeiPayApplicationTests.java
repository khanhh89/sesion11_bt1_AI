package com.rikkeipay;

import io.opentelemetry.api.trace.Tracer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class RikkeiPayApplicationTests {

    @Autowired
    private Tracer tracer;

    @Test
    void contextLoads() {
        assertThat(tracer).isNotNull();
    }
}
