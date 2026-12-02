package com.cfs.BMS.dto;

import jakarta.validation.constraints.NotNull;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.List;

@Getter
@Setter
@NoArgsConstructor
public class SeatHoldRequest {

    @NotNull
    private List<@NotNull Long> seatIds;
}
