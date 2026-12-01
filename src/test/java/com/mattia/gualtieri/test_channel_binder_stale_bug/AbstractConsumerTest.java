package com.mattia.gualtieri.test_channel_binder_stale_bug;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Field;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.stream.binder.test.InputDestination;
import org.springframework.cloud.stream.binder.test.TestChannelBinderConfiguration;
import org.springframework.integration.channel.AbstractSubscribableChannel;
import org.springframework.messaging.support.MessageBuilder;

/**
 * Shared base for the repro: every subclass sends exactly one message and expects the
 * consumer to have processed exactly one message as a result.
 *
 * <p>Subclasses fall into two "flavors" (A and B), each with a distinct
 * {@code @TestPropertySource} value so that Spring's test-context cache treats them as
 * two distinct {@code MergedContextConfiguration}s. The test classes are run in an
 * explicit A, B, A, B, A... order (see {@code junit-platform.properties} +
 * {@code @Order}), so that context A is repeatedly paused (whenever a B test runs) and
 * resumed (whenever the next A test runs) -- reproducing the context churn that leaves
 * {@code InputDestination} with stale, duplicate-named channel entries pointing at a
 * destination that no longer has a live subscriber wired to the current consumer.
 */
@SpringBootTest
@ImportAutoConfiguration(TestChannelBinderConfiguration.class)
abstract class AbstractConsumerTest {

    private static final String DESTINATION_NAME = "receive-in-0";

    @Autowired
    InputDestination inputDestination;

    @Autowired
    TestChannelBinderStaleBugApplication.MessageLog messageLog;

    @BeforeEach
    void clearLog() {
        messageLog.clear();
    }

    @Test
    void sendingOneMessageIsProcessedExactlyOnce() throws Exception {
        logDuplicateChannelEntries();

        inputDestination.send(MessageBuilder.withPayload("hello").build(), DESTINATION_NAME);

        assertThat(messageLog.received())
                .as("consumer should observe the message exactly once")
                .hasSize(1);
    }

    /**
     * Reflectively inspects {@code AbstractDestination}'s private {@code channels} list
     * (shared by {@link InputDestination}) and logs how many entries exist for our
     * destination's bean name. More than one entry means a stale channel from an earlier
     * context generation is still registered under the same name -- the root cause of
     * this bug.
     */
    @SuppressWarnings("unchecked")
    private void logDuplicateChannelEntries() throws Exception {
        Field channelsField = inputDestination.getClass().getSuperclass().getDeclaredField("channels");
        channelsField.setAccessible(true);
        List<AbstractSubscribableChannel> channels = (List<AbstractSubscribableChannel>) channelsField.get(inputDestination);

        String beanName = DESTINATION_NAME + ".destination";
        long matchingEntries = channels.stream()
                .filter(channel -> beanName.equals(channel.getBeanName()))
                .count();

        System.out.println("[" + getClass().getSimpleName() + "] channel '" + beanName + "' has "
                + matchingEntries + " entrie(s) in InputDestination, "
                + channels.size() + " total channels registered");
    }
}
