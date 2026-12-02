package com.cfs.BMS.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.List;

@Getter
@Setter
@NoArgsConstructor
public class SeatHoldRequest {

    @NotNull
    @Size(max = 10, message = "You can hold up to 10 seats at a time")
    private List<@NotNull Long> seatIds;
}
