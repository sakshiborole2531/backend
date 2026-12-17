package com.unichem.inventory.config;

import com.unichem.inventory.service.EmailService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.config.SimpleRabbitListenerContainerFactory;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.boot.autoconfigure.amqp.SimpleRabbitListenerContainerFactoryConfigurer;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;

@ExtendWith(MockitoExtension.class)
class RabbitMqConfigTest {

    @Mock private ConnectionFactory connectionFactory;
    @Mock private SimpleRabbitListenerContainerFactoryConfigurer configurer;
    @Mock private MessageConverter messageConverter;

    @Test
    void listenerFactoryStartsAutomaticallyWithApplication() {
        SimpleRabbitListenerContainerFactory factory = new RabbitMqConfig()
                .rabbitListenerContainerFactory(connectionFactory, configurer, messageConverter);

        assertThat(ReflectionTestUtils.getField(factory, "autoStartup")).isEqualTo(true);
    }

    @Test
    void topologyBeansUseExistingExchangeQueueAndRoutingKey() {
        RabbitMqConfig config = new RabbitMqConfig();

        Queue queue = config.emailQueue();
        assertThat(queue.getName()).isEqualTo(EmailService.QUEUE);
        assertThat(queue.isDurable()).isTrue();
        assertThat(config.emailExchange().getName()).isEqualTo(EmailService.EXCHANGE);
        assertThat(config.emailBinding(queue, config.emailExchange()).getRoutingKey())
                .isEqualTo(EmailService.ROUTING_KEY);
    }
}
