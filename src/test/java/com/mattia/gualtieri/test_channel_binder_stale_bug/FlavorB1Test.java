package com.mattia.gualtieri.test_channel_binder_stale_bug;

import org.junit.jupiter.api.Order;
import org.springframework.test.context.TestPropertySource;

@Order(2)
@TestPropertySource(properties = "repro.context-flavor=B")
class FlavorB1Test extends AbstractConsumerTest {
}
