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

import java.util.Map;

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
			if (schedule.isInitialSeedComplete()) {
				log.info("Initial catalog already seeded; skipping startup TMDB/demo seed.");
				return;
			}
			schedule.seedVenues();
			if (tmdb.isConfigured()) {
				try {
					Map<String, Object> result = tmdb.syncNowPlaying(null, null);
					int syncedCount = ((Number) result.getOrDefault("syncedCount", 0)).intValue();
					if (syncedCount > 0) {
						schedule.markInitialSeedComplete("TMDB");
						log.info("Seeded initial catalog with {} movies and shows from TMDB.", syncedCount);
						return;
					}
					log.warn("TMDB returned 0 movies during initial seed.");
				} catch (RuntimeException ex) {
					log.warn("Initial TMDB seed could not complete: {}", ex.getMessage());
				}
			}
			if (seedDemoCatalog) {
				schedule.refresh(true);
				schedule.markInitialSeedComplete("DEMO");
				log.info("Seeded initial catalog with fallback demo movies and shows.");
			}
		};
	}
}
