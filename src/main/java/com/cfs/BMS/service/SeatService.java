package com.cfs.BMS.service;


import com.cfs.BMS.entity.Seat;
import com.cfs.BMS.entity.Theater;
import com.cfs.BMS.repository.SeatRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
@RequiredArgsConstructor
public class SeatService {

    private final SeatRepository seatRepository;
    private final ScreenService screenService;
}
