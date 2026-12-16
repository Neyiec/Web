package com.campusmarket.reservation;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import com.campusmarket.common.Result;
import com.campusmarket.security.MarketPrincipal;
import lombok.Data;

@RestController
@RequestMapping("/api/reservations")
public class ReservationController {
    private final ReservationService service;
    private final ReservationMapper reservations;

    public ReservationController(ReservationService service, ReservationMapper reservations) {
        this.service = service;
        this.reservations = reservations;
    }

    @GetMapping
    public Result<List<ReservationMapper.Reservation>> list(@AuthenticationPrincipal MarketPrincipal account) {
        return Result.ok(reservations.list(account.getId()));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Result<Map<String, Long>> reserve(@AuthenticationPrincipal MarketPrincipal account,
                                             @RequestBody ReserveInput input) {
        return Result.created(Map.of("id", service.reserve(account.getId(), input.getItemId(), input.getRequestId())));
    }

    @PostMapping("/{id}/confirm")
    public Result<Void> confirm(@AuthenticationPrincipal MarketPrincipal account, @PathVariable long id) {
        service.finish(account.getId(), id, false);
        return Result.ok();
    }

    @PostMapping("/{id}/cancel")
    public Result<Void> cancel(@AuthenticationPrincipal MarketPrincipal account, @PathVariable long id) {
        service.finish(account.getId(), id, true);
        return Result.ok();
    }

    /** 预约请求体。 */
    @Data
    public static class ReserveInput {
        private long itemId;
        private UUID requestId;
    }
}
