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
}
