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

    private final JdbcTemplate jdbcTemplate;

    @Transactional
    public void refresh(boolean seedDemoCatalog) {
        lockRefresh();
        if (seedDemoCatalog) {
            runScript("demo-catalog.sql");
        }
        runScript("show-schedule.sql");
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
