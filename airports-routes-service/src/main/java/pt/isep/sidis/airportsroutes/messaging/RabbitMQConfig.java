
package pt.isep.sidis.airportsroutes.messaging;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.support.converter.JacksonJsonMessageConverter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class RabbitMQConfig {

    public static final String EXCHANGE_NAME = "sidis.events";
    public static final String ROUTING_KEY = "aircraft.registered";
    public static final String SAGA_EXCHANGE_NAME = "sidis.saga";
    public static final String T2_QUEUE = "saga.airports-routes.t2";
    public static final String SAGA_DLX = "sidis.saga.dlx";

    @Bean
    public TopicExchange sidisExchange() {
        return new TopicExchange(EXCHANGE_NAME, true, false);
    }

    @Bean
    public TopicExchange sagaExchange() {
        return new TopicExchange(SAGA_EXCHANGE_NAME, true, false);
    }

    @Bean
    public org.springframework.amqp.core.Queue t2Queue() {
        return QueueBuilder.durable(T2_QUEUE)
                .deadLetterExchange(SAGA_DLX)
                .deadLetterRoutingKey("dead")
                .build();
    }

    @Bean
    public Binding t2Binding(org.springframework.amqp.core.Queue t2Queue,
                             TopicExchange sagaExchange) {
        return BindingBuilder.bind(t2Queue)
                .to(sagaExchange)
                .with("saga.t2.#");
    }

    @Bean
    public Queue aircraftQueue(
            @Value("${sidis.rabbitmq.aircraft.queue}") String queueName) {

        return new Queue(queueName, true);
    }

    @Bean
    public Binding aircraftBinding(
            Queue aircraftQueue,
            TopicExchange sidisExchange) {

        return BindingBuilder
                .bind(aircraftQueue)
                .to(sidisExchange)
                .with(ROUTING_KEY);
    }

    @Bean
    public JacksonJsonMessageConverter jsonMessageConverter() {
        return new JacksonJsonMessageConverter();
    }
}
