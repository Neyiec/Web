package com.campusmarket.reservation;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 拍卖成交生成的预约被取消时发布的事件（【需求-12 · 方案 a】）。
 *
 * <p>为什么需要它：这类取消会把商品打成 {@code OFF_SHELF}，而 {@code OFF_SHELF} 不能直接
 * {@code submit}，卖家必须先 {@code revise} 再重新提交审核。买家自己点的取消他知道，
 * 卖家不知道 —— 不通知他，他就只能等下次打开"我的发布"才发现商品没了。
 *
 * <p>由 {@code MarketSocket} 以 {@code @TransactionalEventListener} 监听，转成 WebSocket 推送。
 */
@Data
@AllArgsConstructor
@NoArgsConstructor
public class ReservationClosed {
    private long sellerId;
    private long itemId;
    private long reservationId;
}
