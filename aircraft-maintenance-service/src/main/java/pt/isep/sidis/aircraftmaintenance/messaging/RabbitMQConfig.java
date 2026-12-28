
package pt.isep.sidis.aircraftmaintenance.messaging;

import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.support.converter.JacksonJsonMessageConverter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class RabbitMQConfig {

    public static final String EXCHANGE_NAME = "sidis.events";
    public static final String SAGA_EXCHANGE_NAME = "sidis.saga";
    public static final String T3_QUEUE = "saga.aircraft-maintenance.t3";
    public static final String SAGA_DLX = "sidis.saga.dlx";

    @Bean
    public TopicExchange sidisExchange() {
        return new TopicExchange(EXCHANGE_NAME, true, false);
    }

    @Bean
    public org.springframework.amqp.core.TopicExchange sagaExchange() {
        return new org.springframework.amqp.core.TopicExchange(SAGA_EXCHANGE_NAME, true, false);
    }

    @Bean
    public org.springframework.amqp.core.Queue t3Queue() {
        return QueueBuilder.durable(T3_QUEUE)
                .deadLetterExchange(SAGA_DLX)
                .deadLetterRoutingKey("dead")
                .build();
    }

    @Bean
    public Binding t3Binding(org.springframework.amqp.core.Queue t3Queue,
                             org.springframework.amqp.core.TopicExchange sagaExchange) {
        return BindingBuilder.bind(t3Queue)
                .to(sagaExchange)
                .with("saga.t3.#");
    }

    @Bean
    public JacksonJsonMessageConverter jsonMessageConverter() {
        return new JacksonJsonMessageConverter();
    }
}
