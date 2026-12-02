package com.cfs.BMS.service;

import lombok.RequiredArgsConstructor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class ShowScheduleService {

    private static final String INITIAL_CATALOG_KEY = "initial_catalog";

    private final JdbcTemplate jdbcTemplate;

    @Transactional
    public void refresh(boolean seedDemoCatalog) {
        lockRefresh();
        if (seedDemoCatalog) {
            runScript("demo-venues.sql");
            runScript("demo-catalog.sql");
        }
        runScript("show-schedule.sql");
    }

    @Transactional
    public void seedVenues() {
        lockRefresh();
        runScript("demo-venues.sql");
    }

    @Transactional
    public boolean isInitialSeedComplete() {
        lockRefresh();
        Integer recorded = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM seed_state WHERE seed_key = ?",
                Integer.class,
                INITIAL_CATALOG_KEY);
        if (recorded != null && recorded > 0) {
            return true;
        }
        Integer existingMovies = jdbcTemplate.queryForObject("SELECT count(*) FROM movies", Integer.class);
        if (existingMovies != null && existingMovies > 0) {
            markInitialSeedComplete("EXISTING");
            return true;
        }
        return false;
    }

    @Transactional
    public void markInitialSeedComplete(String source) {
        jdbcTemplate.update(
                "INSERT INTO seed_state (seed_key, source) VALUES (?, ?) ON CONFLICT (seed_key) DO NOTHING",
                INITIAL_CATALOG_KEY,
                source);
    }

    void lockRefresh() {
        // Serialize catalog and schedule updates across application instances.
        jdbcTemplate.execute("SELECT pg_advisory_xact_lock(1381322049, 1)");
    }

    private void runScript(String filename) {
        jdbcTemplate.execute((ConnectionCallback<Void>) connection -> {
            ScriptUtils.executeSqlScript(connection, new ClassPathResource("db/seed/" + filename));
            return null;
        });
    }
}
