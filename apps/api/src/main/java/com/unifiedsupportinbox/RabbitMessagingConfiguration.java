package com.unifiedsupportinbox;

import org.springframework.amqp.core.TopicExchange;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;

@Configuration
@EnableScheduling
class RabbitMessagingConfiguration implements SchedulingConfigurer {

    private final InstanceLeadership leadership;

    RabbitMessagingConfiguration(InstanceLeadership leadership) {
        this.leadership = leadership;
    }

    /** Every scheduled job runs only on the instance that currently owns background work. */
    @Bean(defaultCandidate = false)
    ThreadPoolTaskScheduler scheduledWorkScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(Math.max(8, Runtime.getRuntime().availableProcessors()));
        scheduler.setThreadNamePrefix("scheduled-");
        scheduler.setRemoveOnCancelPolicy(true);
        scheduler.setTaskDecorator(work -> () -> { if (leadership.active()) work.run(); });
        return scheduler;
    }

    @Override
    public void configureTasks(ScheduledTaskRegistrar registrar) {
        registrar.setTaskScheduler(scheduledWorkScheduler());
    }


    @Bean
    TopicExchange usiOutboxExchange(OutboxProperties properties) {
        return new TopicExchange(properties.exchange(), true, false);
    }
}
