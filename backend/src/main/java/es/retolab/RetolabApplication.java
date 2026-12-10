package es.retolab;

import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@SpringBootApplication
@EnableScheduling
@EnableConfigurationProperties(RetolabApplication.Settings.class)
public class RetolabApplication {
    public static void main(String[] args) {
        SpringApplication.run(RetolabApplication.class, args);
    }

    @Bean
    ThreadPoolTaskScheduler taskScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(4);
        scheduler.setThreadNamePrefix("retolab-");
        scheduler.setWaitForTasksToCompleteOnShutdown(false);
        scheduler.setErrorHandler(error -> LoggerFactory.getLogger(RetolabApplication.class)
                .warn("Fallo de tarea programada ({})", error.getClass().getSimpleName()));
        return scheduler;
    }

    @ConfigurationProperties("retolab")
    record Settings(String runnerUrl, String runnerToken, String aiUrl, String aiKey, String aiModel,
                    boolean loadSamples) {}
}
