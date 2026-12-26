package com.otonomc3.core.testsupport;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import com.otonomc3.core.command.dto.CommandMessageDto;
import com.otonomc3.core.command.messaging.CommandPublisher;
import com.otonomc3.core.config.RabbitConfig;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * The command publisher of the tests (otonom.rabbit.enabled=false in src/test/resources/config/
 * application.properties): records each command instead of sending it, and accepts it. Found by
 * the application's component scan, since it lives on the test classpath under its package.
 * A test that needs to fail or inspect a publish can still replace it with @MockitoBean.
 */
@Component
@ConditionalOnProperty(name = RabbitConfig.ENABLED_PROPERTY, havingValue = "false")
public class FakeCommandPublisher implements CommandPublisher {

	private final List<CommandMessageDto> published = new CopyOnWriteArrayList<>();

	@Override
	public void publish(CommandMessageDto command) {
		published.add(command);
	}

	/** The commands published so far, oldest first. */
	public List<CommandMessageDto> published() {
		return List.copyOf(published);
	}

	public void clear() {
		published.clear();
	}

}
