package com.campusmarket.reservation;

import java.util.UUID;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.campusmarket.item.ItemStatus;
import com.campusmarket.item.MarketItemMapper;

import static com.campusmarket.item.MarketItemService.requireState;

@Service
public class ReservationService {
    private final ReservationMapper reservations;
    private final MarketItemMapper items;
    private final ApplicationEventPublisher events;

    public ReservationService(ReservationMapper reservations, MarketItemMapper items,
                              ApplicationEventPublisher events) {
        this.reservations = reservations;
        this.items = items;
        this.events = events;
    }

    /*
     * 【需求-08 · 已落地】预约超时机制见 ReservationExpiryJob。
     *
     * 关键实现选择：定时任务**只找 id**，真正的取消复用下面的 close() ——
     * 因为"取消预约要顺带把商品状态改回 ON_SALE / OFF_SHELF"是一条业务规则，
     * 在 SQL 里再写一遍 UPDATE 就等于这条规则有两份实现，早晚不一致。
     */
    @Transactional
    public long reserve(long buyer, long itemId, UUID requestId) {
        if (requestId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "缺少预约请求编号。");
        }
        MarketItemMapper.LockedItem item = items.lock(itemId);
        String key = requestId.toString();
        ReservationMapper.RequestMatch match = reservations.existing(buyer, key);
        if (match != null) {
            requireState(match.getItemId() == itemId, "该请求编号已用于其他商品。");
            return match.getId();
        }
        /*
         * 【BUG-09 · 状态码语义】✅ 已修复（你已补：item == null → 404「商品不存在或已删除。」）
         *
         * 原来的问题：item == null 时走到 requireState，抛的是 409 CONFLICT（requireState 固定 409），
         * "商品不存在"（应该是 404）和"商品已售出不能预约"（才是 409）混在同一条消息里，
         * 前端没法区分"刷新一下就好"和"这个商品没了"。
         */
        if (item == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "商品不存在或已删除。");
        }
        requireState(ItemStatus.ON_SALE.matches(item.getStatus()) && "FIXED_PRICE".equals(item.getSaleType())
                && item.getSellerId() != buyer, "该商品当前无法预约。");
        reservations.reserve(itemId, buyer, key, item.getPrice());
        ReservationMapper.RequestMatch created = reservations.existing(buyer, key);
        requireState(created != null && created.getItemId() == itemId, "预约已被其他请求占用，请刷新。");
        items.setStatus(itemId, ItemStatus.RESERVED.db());
        return created.getId();
    }

    @Transactional
    public void finish(long user, long id, boolean cancel) {
        /*
         * 【说明-10 · 语义】这里用两次查询"探路"：先查 itemId，再按 id 锁预约。
         *
         * 顺序是：reservations.itemId(id) → items.lock(itemId) → reservations.lock(id)。
         * 注意它是"先锁商品、再锁预约"，和 reserve() 里"先锁商品、再插预约"是同一个加锁顺序。
         * 这个顺序不能乱 —— 两个入口顺序相反就会互相等锁（死锁）。
         * 你自己加新的写操作时，沿用"商品 → 拍卖/预约/会话"这个固定顺序。
         *
         * 补充（已修）：itemId 查不到时补了中文提示，不再落到全局兜底的"服务暂时不可用"。
         * 同理 items.lock 返回 null 也要单独兜住 —— 否则下面 item.getStatus() 直接 NPE 变 500。
         */
        Long itemId = reservations.itemId(id);
        if (itemId == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "未找到预约");
        }
        MarketItemMapper.LockedItem item = items.lock(itemId);
        if (item == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "商品不存在。");
        }
        ReservationMapper.Reservation reservation = reservations.lock(id);
        if (reservation == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "未找到预约");
        }
        boolean isBuyer = reservation.getBuyerId() == user;
        boolean isSeller = reservation.getSellerId() == user;
        if (!isBuyer && !isSeller) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "预约不存在或无权操作。");
        }
        close(itemId, item, reservation, cancel, isBuyer);
    }

    /**
     * 超时自动取消（【需求-08】）。
     *
     * <p>和 {@link #finish} 走**同一段**状态流转，唯一区别是不做"必须是买卖双方"的权限判断 ——
     * 定时任务没有登录用户。返回值表示"这次真的改了状态"，用于日志只打一条 INFO。
     *
     * <p>幂等：进去先看状态，已经不是 ACTIVE 就直接 return false。
     * 定时任务是轮询的，同一条预约可能被连续捞到两次，靠状态判断而不是靠"只跑一次"。
     */
    @Transactional
    public boolean expire(long id) {
        Long itemId = reservations.itemId(id);
        if (itemId == null) {
            return false;
        }
        MarketItemMapper.LockedItem item = items.lock(itemId);
        if (item == null) {
            return false;
        }
        ReservationMapper.Reservation reservation = reservations.lock(id);
        if (reservation == null || !"ACTIVE".equals(reservation.getStatus())) {
            return false;
        }
        close(itemId, item, reservation, true, false);
        return true;
    }

    /**
     * 预约终局动作的唯一实现：取消或确认。
     *
     * <p>拆出来的原因很实际 —— 用户点的取消和定时任务的超时取消必须走同一套规则，
     * 否则"拍卖成交的预约取消后商品该去哪"这种分支就会出现两份不同答案。
     */
    private void close(long itemId, MarketItemMapper.LockedItem item,
                       ReservationMapper.Reservation reservation, boolean cancel, boolean isBuyer) {
        /*
         * 【优化-11 · 已落地】加括号。
         * 原来写成 cancel && A || !cancel && B：结果对（&& 优先级高于 ||），
         * 但读的人得在心里跑一遍优先级才敢确认没写错。三条件以上的布尔表达式加括号是行业默认习惯。
         */
        if ((cancel && "CANCELLED".equals(reservation.getStatus()))
                || (!cancel && "COMPLETED".equals(reservation.getStatus()))) {
            return;
        }
        requireState("ACTIVE".equals(reservation.getStatus()) && ItemStatus.RESERVED.matches(item.getStatus()),
                "预约已结束。");
        if (cancel) {
            reservations.cancel(reservation.getId());
            /*
             * 【需求-12 · 业务闭环，方案 a：维持现状 + 通知卖家】
             *
             * 这行的分支语义不对称：一口价预约取消 → 商品回 ON_SALE，立刻能再卖；
             * 拍卖成交生成的预约取消 → 商品被打成 OFF_SHELF，而 OFF_SHELF 不能直接 submit，
             * 卖家必须先 revise（回 DRAFT）再重新提交审核。也就是说买家反悔，卖家要陪跑一遍审核。
             *
             * 三个方案里选了 a：
             *   a) 维持现状 + 取消时给卖家推一条 WebSocket 通知（已实现，见 ReservationClosed）；
             *   b) 允许 UNSOLD/OFF_SHELF 直接 submit —— 省审核，但"拍卖成交"和"流拍"就没区别了，风险更大；
             *   c) 拍卖成交后买家不能单方取消 —— 要加权限判断，属于改产品契约。
             * 选 a 的理由：不动状态机（回归风险最小），但至少让卖家第一时间知道。
             */
            boolean auctionOrigin = reservation.getAuctionId() != null;
            items.setStatus(itemId, auctionOrigin ? ItemStatus.OFF_SHELF.db() : ItemStatus.ON_SALE.db());
            if (auctionOrigin) {
                events.publishEvent(new ReservationClosed(reservation.getSellerId(), itemId, reservation.getId()));
            }
            return;
        }
        boolean otherConfirmed = isBuyer
                ? reservation.getSellerConfirmedAt() != null
                : reservation.getBuyerConfirmedAt() != null;
        reservations.confirm(reservation.getId(), isBuyer, otherConfirmed ? "COMPLETED" : "ACTIVE");
        if (otherConfirmed) {
            items.setStatus(itemId, ItemStatus.SOLD.db());
        }
    }
}
