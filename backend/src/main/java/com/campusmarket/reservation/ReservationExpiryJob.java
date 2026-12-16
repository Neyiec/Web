package com.campusmarket.reservation;

import java.time.Duration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 预约超时自动取消（【需求-08 · 已落地】）。
 *
 * <p>问题：买家点了预约就一直占着商品，只要双方都不取消，商品永远停在 RESERVED。
 * 这是现实里最常见的纠纷来源（"我约了但人联系不上"）。
 *
 * <p>三个实现要点：
 * <ol>
 *   <li><b>只查 id，不直接 UPDATE</b>：状态流转（预约置 CANCELLED + 商品回 ON_SALE/OFF_SHELF）
 *       必须复用 {@link ReservationService#expire(long)}，否则这条规则会出现两份实现。</li>
 *   <li><b>一条一条处理，每条一个事务</b>：批量在一个事务里，任何一条失败会把整批回滚；
 *       而且失败的那条会每轮重试，日志被刷爆。逐条处理，失败只影响自己。</li>
 *   <li><b>每轮限量 50 条</b>：避免积压几千条时一次任务跑很久、长时间持有行锁。
 *       剩下的下一轮继续，本来就是 fixedDelay 轮询，不急。</li>
 * </ol>
 *
 * <p>验收方式：把某条预约的 created_at 改成两天前（`UPDATE reservations SET created_at = ... WHERE id = ?`），
 * 等一个轮询周期，预约变 CANCELLED、商品回 ON_SALE，日志里只有一条 INFO。
 */
@Component
@ConditionalOnProperty(name = "app.reservation.enabled", havingValue = "true", matchIfMissing = true)
public class ReservationExpiryJob {
    private static final Logger log = LoggerFactory.getLogger(ReservationExpiryJob.class);
    private static final int BATCH = 50;

    private final ReservationMapper reservations;
    private final ReservationService service;
    private final long expireMinutes;

    public ReservationExpiryJob(ReservationMapper reservations, ReservationService service,
                                @Value("${app.reservation.expire-after:48h}") Duration expireAfter) {
        this.reservations = reservations;
        this.service = service;
        // 至少 1 分钟，避免配置成 0 时把刚创建的预约当超时处理掉。
        this.expireMinutes = Math.max(1, expireAfter.toMinutes());
    }

    @Scheduled(fixedDelayString = "${app.reservation.expire-interval:5m}")
    public void expireOverdue() {
        for (long id : reservations.findExpiredActiveIds(expireMinutes, BATCH)) {
            try {
                if (service.expire(id)) {
                    log.info("预约 {} 超过 {} 分钟未完成，已自动取消", id, expireMinutes);
                }
            } catch (RuntimeException failure) {
                // 单条失败不影响其余；下一轮还会再捞到它（除非状态已经变了）。
                log.warn("自动取消预约 {} 失败", id, failure);
            }
        }
    }
}
