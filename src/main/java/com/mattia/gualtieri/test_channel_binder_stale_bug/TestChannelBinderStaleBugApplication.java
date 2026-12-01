package com.mattia.gualtieri.test_channel_binder_stale_bug;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
public class TestChannelBinderStaleBugApplication {

	public static void main(String[] args) {
		SpringApplication.run(TestChannelBinderStaleBugApplication.class, args);
	}

	/**
	 * Records every message the consumer function below observes, so tests can assert
	 * on how many times a given message was actually processed.
	 */
	@Bean
	public MessageLog messageLog() {
		return new MessageLog();
	}

	/**
	 * The single bound consumer function under test. Every message sent via
	 * {@code InputDestination#send(Message, String)} to "receive-in-0" ends up here --
	 * unless it is silently swallowed by a stale channel entry, which is exactly the bug
	 * this project reproduces.
	 */
	@Bean
	public Consumer<String> receive(MessageLog messageLog) {
		return messageLog::record;
	}

	public static class MessageLog {
		private final List<String> received = new CopyOnWriteArrayList<>();

		public void record(String payload) {
			received.add(payload);
		}

		public List<String> received() {
			return received;
		}

		public void clear() {
			received.clear();
		}
	}
}
