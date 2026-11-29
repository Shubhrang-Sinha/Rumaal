package com.cfs.BMS.controller;

import com.cfs.BMS.service.TmdbService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping({"/api/movies", "/api/v1/movies"})
@RequiredArgsConstructor
@Tag(name = "TMDB Live Sync", description = "Endpoints for synchronizing currently running movies from TMDB API")
public class TmdbSyncController {

    private final TmdbService tmdbService;
}
