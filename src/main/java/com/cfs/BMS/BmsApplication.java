package com.cfs.BMS;

import com.cfs.BMS.service.ShowScheduleService;
import com.cfs.BMS.service.TmdbService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@Slf4j
public class BmsApplication {

	public static void main(String[] args) {
		SpringApplication.run(BmsApplication.class, args);
	}

	@Bean
	@ConditionalOnProperty(name = "app.schedule.startup-enabled", matchIfMissing = true)
	ApplicationRunner prepareCatalog(
			ShowScheduleService schedule,
			TmdbService tmdb,
			@Value("${app.demo.seed-enabled:false}") boolean seedDemoCatalog) {
		return args -> {
			schedule.refresh(seedDemoCatalog);
			if (tmdb.isConfigured()) {
				try {
					tmdb.syncNowPlaying(null, null);
				} catch (RuntimeException ex) {
					log.warn("Startup TMDB sync could not complete: {}", ex.getMessage());
				}
			}
		};
	}
}
