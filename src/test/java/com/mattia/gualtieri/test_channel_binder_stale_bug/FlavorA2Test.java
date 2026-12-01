package com.mattia.gualtieri.test_channel_binder_stale_bug;

import org.junit.jupiter.api.Order;
import org.springframework.test.context.TestPropertySource;

@Order(3)
@TestPropertySource(properties = "repro.context-flavor=A")
class FlavorA2Test extends AbstractConsumerTest {
}
