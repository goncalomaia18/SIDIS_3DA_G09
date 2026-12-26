package pt.isep.sidis.aircraftmaintenance.saga;

import org.aopalliance.aop.Advice;
import org.springframework.amqp.core.*;
import org.springframework.amqp.rabbit.config.RetryInterceptorBuilder;
import org.springframework.amqp.rabbit.config.SimpleRabbitListenerContainerFactory;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.retry.RejectAndDontRequeueRecoverer;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.amqp.autoconfigure.SimpleRabbitListenerContainerFactoryConfigurer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.retry.RetryPolicy;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.time.Duration;

@Configuration
@EnableScheduling
public class AircraftSagaRabbitMQConfig {

    public static final String RK_CMD_RESERVE = "aircraft.saga.cmd.reserve";
    public static final String RK_CMD_RELEASE = "aircraft.saga.cmd.release";
    public static final String RK_REPLY_RESERVED = "aircraft.saga.reply.reserved";
    public static final String RK_REPLY_REJECTED = "aircraft.saga.reply.rejected";
    public static final String RK_REPLY_RELEASED = "aircraft.saga.reply.released";

    @Bean
    public TopicExchange sagaExchange(@Value("${sidis.rabbitmq.saga.exchange}") String name) {
        return new TopicExchange(name, true, false);
    }

    @Bean
    public DirectExchange sagaDlx(@Value("${sidis.rabbitmq.saga.dlx}") String name) {
        return new DirectExchange(name, true, false);
    }

    // Filas PARTILHADAS entre as 2 réplicas (competing consumers) como quorum queues
    @Bean
    public Queue sagaReserveQueue(
            @Value("${sidis.rabbitmq.saga.reserve.queue}") String queueName,
            @Value("${sidis.rabbitmq.saga.dlx}") String dlx) {
        return QueueBuilder.durable(queueName)
                .quorum()
                .withArgument("x-dead-letter-exchange", dlx)
                .withArgument("x-dead-letter-routing-key", queueName + ".dlq")
                .withArgument("x-dead-letter-strategy", "at-least-once")
                .withArgument("x-overflow", "reject-publish")
                .withArgument("x-delivery-limit", 10)
                .build();
    }

    @Bean
    public Queue sagaReleaseQueue(
            @Value("${sidis.rabbitmq.saga.release.queue}") String queueName,
            @Value("${sidis.rabbitmq.saga.dlx}") String dlx) {
        return QueueBuilder.durable(queueName)
                .quorum()
                .withArgument("x-dead-letter-exchange", dlx)
                .withArgument("x-dead-letter-routing-key", queueName + ".dlq")
                .withArgument("x-dead-letter-strategy", "at-least-once")
                .withArgument("x-overflow", "reject-publish")
                .withArgument("x-delivery-limit", 10)
                .build();
    }

    @Bean
    public Queue sagaReserveDlq(@Value("${sidis.rabbitmq.saga.reserve.queue}") String queueName) {
        return QueueBuilder.durable(queueName + ".dlq").quorum().build();
    }

    @Bean
    public Queue sagaReleaseDlq(@Value("${sidis.rabbitmq.saga.release.queue}") String queueName) {
        return QueueBuilder.durable(queueName + ".dlq").quorum().build();
    }

    @Bean
    public Queue sagaRepliesQueue() {
        return QueueBuilder.durable("aircraft.saga.replies").quorum().build();
    }

    @Bean
    public Binding sagaReserveBinding(
            @Qualifier("sagaReserveQueue") Queue q,
            @Qualifier("sagaExchange") TopicExchange ex) {
        return BindingBuilder.bind(q).to(ex).with(RK_CMD_RESERVE);
    }

    @Bean
    public Binding sagaReleaseBinding(
            @Qualifier("sagaReleaseQueue") Queue q,
            @Qualifier("sagaExchange") TopicExchange ex) {
        return BindingBuilder.bind(q).to(ex).with(RK_CMD_RELEASE);
    }

    @Bean
    public Binding sagaReserveDlqBinding(
            @Qualifier("sagaReserveDlq") Queue q,
            @Qualifier("sagaDlx") DirectExchange dlx,
            @Value("${sidis.rabbitmq.saga.reserve.queue}") String queueName) {
        return BindingBuilder.bind(q).to(dlx).with(queueName + ".dlq");
    }

    @Bean
    public Binding sagaReleaseDlqBinding(
            @Qualifier("sagaReleaseDlq") Queue q,
            @Qualifier("sagaDlx") DirectExchange dlx,
            @Value("${sidis.rabbitmq.saga.release.queue}") String queueName) {
        return BindingBuilder.bind(q).to(dlx).with(queueName + ".dlq");
    }

    @Bean
    public Binding sagaRepliesBinding(
            @Qualifier("sagaRepliesQueue") Queue q,
            @Qualifier("sagaExchange") TopicExchange ex) {
        return BindingBuilder.bind(q).to(ex).with("aircraft.saga.reply.*");
    }

    @Bean(name = "sagaRabbitListenerContainerFactory")
    public SimpleRabbitListenerContainerFactory sagaRabbitListenerContainerFactory(
            SimpleRabbitListenerContainerFactoryConfigurer configurer,
            ConnectionFactory connectionFactory) {

        SimpleRabbitListenerContainerFactory factory = new SimpleRabbitListenerContainerFactory();
        configurer.configure(factory, connectionFactory);
        factory.setDefaultRequeueRejected(false);

        // Retry exponencial + jitter (Spring Framework 7): 1 inicial + 3 retries = 4 tentativas
        RetryPolicy policy = RetryPolicy.builder()
                .maxRetries(3)
                .delay(Duration.ofMillis(500))
                .multiplier(2.0)
                .maxDelay(Duration.ofSeconds(5))
                .jitter(Duration.ofMillis(200))
                .build();

        Advice retryAdvice = RetryInterceptorBuilder.stateless()
                .retryPolicy(policy)
                .recoverer(new RejectAndDontRequeueRecoverer())
                .build();

        factory.setAdviceChain(retryAdvice);
        return factory;
    }
}