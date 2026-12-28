package pt.isep.sidis.airportsroutes.messaging;

import org.springframework.amqp.core.*;
import org.springframework.amqp.support.converter.JacksonJsonMessageConverter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class RabbitMQConfig {

    public static final String EXCHANGE_NAME = "sidis.events";
    public static final String ROUTING_KEY = "aircraft.registered";

    // --- CONSTANTES SAGA T2 (WP1.a & Variante D1) ---
    public static final String SAGA_EXCHANGE = "sidis.saga";
    public static final String T2_RESERVE_QUEUE = "airports.saga.t2.reserve";
    public static final String T2_COMPENSATE_QUEUE = "airports.saga.t2.compensate";
    public static final String T2_DLQ = "airports.saga.t2.dlq";

    public static final String T2_RESERVE_ROUTING_KEY = "saga.t2.reserve";
    public static final String T2_COMPENSATE_ROUTING_KEY = "saga.t2.compensate";
    public static final String T2_REPLY_ROUTING_KEY = "saga.t2.reply";

    // --- CONSTANTES DLQ PARA EVENTOS / READ MODELS (WP3) ---
    public static final String EVENTS_DLQ = "airports.events.dlq";
    public static final String EVENTS_DLQ_ROUTING_KEY = "events.dlq";

    @Bean
    public TopicExchange sidisExchange() {
        return new TopicExchange(EXCHANGE_NAME, true, false);
    }

    @Bean
    public TopicExchange sagaExchange() {
        return new TopicExchange(SAGA_EXCHANGE, true, false);
    }

    // --- DEAD-LETTER QUEUE PARA T2 (WP3) ---
    @Bean
    public Queue t2DeadLetterQueue() {
        return QueueBuilder.durable(T2_DLQ).build();
    }

    @Bean
    public Binding t2DeadLetterBinding(Queue t2DeadLetterQueue, TopicExchange sagaExchange) {
        return BindingBuilder.bind(t2DeadLetterQueue).to(sagaExchange).with("saga.t2.dlq");
    }

    // --- FILAS PARTILHADAS ENTRE RÉPLICAS PARA SAGA T2 ---
    @Bean
    public Queue t2ReserveQueue() {
        return QueueBuilder.durable(T2_RESERVE_QUEUE)
                .withArgument("x-dead-letter-exchange", SAGA_EXCHANGE)
                .withArgument("x-dead-letter-routing-key", "saga.t2.dlq")
                .build();
    }

    @Bean
    public Binding t2ReserveBinding(Queue t2ReserveQueue, TopicExchange sagaExchange) {
        return BindingBuilder.bind(t2ReserveQueue).to(sagaExchange).with(T2_RESERVE_ROUTING_KEY);
    }

    @Bean
    public Queue t2CompensateQueue() {
        return QueueBuilder.durable(T2_COMPENSATE_QUEUE)
                .withArgument("x-dead-letter-exchange", SAGA_EXCHANGE)
                .withArgument("x-dead-letter-routing-key", "saga.t2.dlq")
                .build();
    }

    @Bean
    public Binding t2CompensateBinding(Queue t2CompensateQueue, TopicExchange sagaExchange) {
        return BindingBuilder.bind(t2CompensateQueue).to(sagaExchange).with(T2_COMPENSATE_ROUTING_KEY);
    }

    // --- DEAD-LETTER QUEUE PARA EVENTOS / READ MODELS (WP3) ---
    @Bean
    public Queue eventsDeadLetterQueue() {
        return QueueBuilder.durable(EVENTS_DLQ).build();
    }

    @Bean
    public Binding eventsDeadLetterBinding(Queue eventsDeadLetterQueue, TopicExchange sidisExchange) {
        return BindingBuilder.bind(eventsDeadLetterQueue).to(sidisExchange).with(EVENTS_DLQ_ROUTING_KEY);
    }

    // --- FILAS EXISTENTES (Read Models por instância, com DLQ) ---

    @Bean
    public Queue aircraftQueue(@Value("${sidis.rabbitmq.aircraft.queue}") String queueName) {
        return QueueBuilder.durable(queueName)
                .withArgument("x-dead-letter-exchange", EXCHANGE_NAME)
                .withArgument("x-dead-letter-routing-key", EVENTS_DLQ_ROUTING_KEY)
                .build();
    }

    @Bean
    public Binding aircraftBinding(Queue aircraftQueue, TopicExchange sidisExchange) {
        return BindingBuilder.bind(aircraftQueue).to(sidisExchange).with(ROUTING_KEY);
    }

    @Bean
    public Queue routeCreatedQueue(@Value("${server.port}") String serverPort) {
        return QueueBuilder.durable("airports.routes.created." + serverPort)
                .withArgument("x-dead-letter-exchange", EXCHANGE_NAME)
                .withArgument("x-dead-letter-routing-key", EVENTS_DLQ_ROUTING_KEY)
                .build();
    }

    @Bean
    public Binding routeCreatedBinding(Queue routeCreatedQueue, TopicExchange sidisExchange) {
        return BindingBuilder.bind(routeCreatedQueue).to(sidisExchange).with("route.created");
    }

    @Bean
    public Queue routeUpdatedQueue(@Value("${server.port}") String serverPort) {
        return QueueBuilder.durable("airports.routes.updated." + serverPort)
                .withArgument("x-dead-letter-exchange", EXCHANGE_NAME)
                .withArgument("x-dead-letter-routing-key", EVENTS_DLQ_ROUTING_KEY)
                .build();
    }

    @Bean
    public Binding routeUpdatedBinding(Queue routeUpdatedQueue, TopicExchange sidisExchange) {
        return BindingBuilder.bind(routeUpdatedQueue).to(sidisExchange).with("route.updated");
    }

    @Bean
    public Queue routeDeactivatedQueue(@Value("${server.port}") String serverPort) {
        return QueueBuilder.durable("airports.routes.deactivated." + serverPort)
                .withArgument("x-dead-letter-exchange", EXCHANGE_NAME)
                .withArgument("x-dead-letter-routing-key", EVENTS_DLQ_ROUTING_KEY)
                .build();
    }

    @Bean
    public Binding routeDeactivatedBinding(Queue routeDeactivatedQueue, TopicExchange sidisExchange) {
        return BindingBuilder.bind(routeDeactivatedQueue).to(sidisExchange).with("route.deactivated");
    }

    @Bean
    public JacksonJsonMessageConverter jsonMessageConverter() {
        return new JacksonJsonMessageConverter();
    }
}