package com.otonomc3.core.testsupport;

import static com.otonomc3.core.drone.service.Telemetry.drone;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.Optional;

import com.otonomc3.core.command.dto.CommandDto;
import com.otonomc3.core.command.dto.CommandResultMessageDto;
import com.otonomc3.core.command.messaging.CommandPublisher;
import com.otonomc3.core.command.messaging.CommandResultListener;
import com.otonomc3.core.command.service.CommandService;
import com.otonomc3.core.command.service.CommandStatus;
import com.otonomc3.core.command.service.CommandType;
import com.otonomc3.core.drone.service.DroneLiveStateService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.json.JsonMapper;

/**
 * The tests never touch the real RabbitMQ nor race scheduled jobs (src/test/resources/config/
 * application.properties): no listener is created, commands go to the fake publisher, no
 * job is scheduled. Also shows how a listener is tested: its onMessage is called directly.
 * The live state is a mock (the same bean overrides as AlarmPersistenceTest, so the context is
 * shared). Drone id 9401 is used; its rows are deleted afterwards.
 */
@SpringBootTest
class MessagingIsolationTest {

	private static final int DRONE = 9401;

	@Autowired
	private ApplicationContext context;

	@Autowired
	private RabbitListenerEndpointRegistry listenerRegistry;

	@Autowired
	private CommandPublisher publisher;

	@Autowired
	private CommandService commands;

	@Autowired
	private JsonMapper jsonMapper;

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@MockitoBean
	private DroneLiveStateService liveStates;

	@AfterEach
	void cleanUp() {
		jdbcTemplate.update("DELETE FROM command WHERE drone_id = ?", DRONE);
	}

	@Test
	void noListenerConsumesFromTheBroker() {
		// Not even a stopped container: a cached test context is restarted with start(), which starts
		// every container regardless of its autoStartup.
		assertThat(listenerRegistry.getListenerContainers()).isEmpty();
		assertThat(context.getBeansOfType(CommandResultListener.class)).isEmpty();
	}

	@Test
	void noJobIsScheduled() {
		assertThat(context.getBeansOfType(ScheduledAnnotationBeanPostProcessor.class)).isEmpty();
	}

	@Test
	void aCommandGoesToTheFakeAndItsResultIsAppliedByCallingTheListener() {
		assertThat(publisher).isInstanceOf(FakeCommandPublisher.class);
		FakeCommandPublisher fake = (FakeCommandPublisher) publisher;
		fake.clear();
		when(liveStates.find(anyInt()))
				.thenReturn(Optional.of(drone().mode("AUTO").armed(true).altRel(100.0).state()));

		CommandDto command = commands.issue(DRONE, CommandType.RTL, null);

		assertThat(fake.published()).singleElement().satisfies(message -> {
			assertThat(message.commandId()).isEqualTo(command.id());
			assertThat(message.type()).isEqualTo(CommandType.RTL);
		});
		assertThat(command.status()).isEqualTo(CommandStatus.PENDING);

		CommandResultListener resultListener = new CommandResultListener(jsonMapper, commands);
		resultListener.onMessage(message(new CommandResultMessageDto(1, command.id(), DRONE, "ACCEPTED", "ok",
				Instant.now())));

		assertThat(commands.find(command.id()).status()).isEqualTo(CommandStatus.ACCEPTED);
	}

	private Message message(Object body) {
		MessageProperties properties = new MessageProperties();
		properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
		return new Message(jsonMapper.writeValueAsBytes(body), properties);
	}

}
