package com.campusmarket.chat;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.socket.*;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import com.campusmarket.auction.AuctionPriceChanged;
import com.campusmarket.reservation.ReservationClosed;
import com.campusmarket.security.LoginSessions;
import com.campusmarket.security.MarketPrincipal;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;

/**
 * 单条 WebSocket 连接，承载两类推送：
 *
 * <ul>
 *   <li><b>按人推</b>（{@code clients}）：私聊有新消息、拍卖结算、预约关闭 —— 只发给当事人。</li>
 *   <li><b>按商品推</b>（{@code watchers}）：有人出价后把新价格推给所有正在看这件商品的人。</li>
 * </ul>
 *
 * <p>客户端可以发的消息只有订阅指令（白名单，其他一律断开）：
 * <pre>
 *   {"type":"watch","itemId":12}
 *   {"type":"unwatch","itemId":12}
 * </pre>
 * 为什么必须白名单：一次出价会扇出给该商品的所有订阅者，如果允许任意订阅，
 * 一个人订阅一万个商品就能把一次出价放大成一万次 send。
 *
 * <p>多实例注意：{@code clients} / {@code watchers} 都在 JVM 内存里，只对本地连接有效。
 * 部署多个副本时，A 实例上收到的出价推不到 B 实例上的观众 —— 需要把
 * {@link #auctionPriceChanged} 改成"先 PUBLISH 到 Redis 频道，各实例订阅后再推本地连接"。
 * 单机部署（当前形态）不需要。
 */
@Component
public class MarketSocket extends TextWebSocketHandler {
    private static final Logger log = LoggerFactory.getLogger(MarketSocket.class);
    /**
     * 同一条连接的鉴权结果复用时长（【优化-22 · 已落地】）。
     *
     * 取舍：原来每条推送都要跑 mayReceive（1 次 Redis + 2 次 MySQL），一个用户开 3 个标签页
     * 就是 9 次外部访问。但 Redis 里存的只有一个 sessionId，真正需要的是"别重复校验"。
     * 代价是踢人/降权最多延迟 10 秒 —— 对课程设计完全可接受，且比"每条都查"值得多。
     * 如果要求"秒级踢人"，正确做法是在 revoke 时主动 close 这个用户的连接（方向 2），
     * 而不是把时间窗调到 0。
     */
    private static final long RECHECK_MILLIS = 10_000;

    /**
     * 单条连接最多同时订阅多少个商品。
     *
     * 10 已经远大于正常浏览行为（用户同时开着十件商品的详情页？）。设上限是因为
     * 广播成本与订阅数成正比：没有上限时，一个恶意客户端可以订阅全站商品，
     * 让每一次出价都变成对他的一次推送。
     */
    private static final int MAX_WATCHED = 10;

    private final LoginSessions sessions;
    private final ObjectMapper json;
    /** 账号 id → 该账号的所有连接（一个用户可开多个标签页）。 */
    private final ConcurrentHashMap<Long, Set<Connection>> clients = new ConcurrentHashMap<>();
    /** 商品 id → 正在看这件商品的连接。按商品广播就是查这一张表。 */
    private final ConcurrentHashMap<Long, Set<Connection>> watchers = new ConcurrentHashMap<>();

    public MarketSocket(LoginSessions sessions, ObjectMapper json) {
        this.sessions = sessions;
        this.json = json;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession socket) throws IOException {
        MarketPrincipal account = identity(socket);
        if (account == null || !sessions.mayReceive(account)) {
            socket.close(CloseStatus.POLICY_VIOLATION);
            return;
        }

        Connection connection = new Connection(account, new ConcurrentWebSocketSessionDecorator(socket, 5000, 64 * 1024),
                System.currentTimeMillis());
        clients.compute(account.getId(), (id, existing) -> {
            Set<Connection> set = existing == null ? ConcurrentHashMap.<Connection>newKeySet() : existing;
            set.add(connection);
            return set;
        });
    }

    @Override
    public void afterConnectionClosed(WebSocketSession socket, CloseStatus status) {
        MarketPrincipal account = identity(socket);
        if (account == null) {
            return;
        }
        /*
         * 断开时必须清两张表。只清 clients 会留下一堆"已关闭但还挂在订阅表里"的连接：
         * 推送时每次 send 都失败（socket.isOpen() 为 false，只打 debug 日志），
         * Set 还会越攒越大 —— 表现为内存缓慢上涨，且很难从日志看出来。
         */
        Connection closed = connection(socket);
        if (closed != null) {
            for (Long itemId : closed.getWatching()) {
                watchers.computeIfPresent(itemId, (id, set) -> {
                    set.remove(closed);
                    return set.isEmpty() ? null : set;
                });
            }
        }
        clients.computeIfPresent(account.getId(), (id, set) -> {
            set.removeIf(client -> client.getSocket().getId().equals(socket.getId()));
            return set.isEmpty() ? null : set;
        });
    }

    /**
     * 客户端唯一允许发送的消息：订阅/取消订阅。
     *
     * <p>以前任何文本都会 {@code close(POLICY_VIOLATION)} —— 服务端不需要接收业务消息，
     * 所以"收到什么都不理，直接断"是安全的。现在开了这个口子，就必须严格白名单：
     * 未知 type、非法 itemId、解析失败三种情况都直接断开，不给攻击者探测空间。
     */
    @Override
    protected void handleTextMessage(WebSocketSession socket, TextMessage message) throws IOException {
        Connection connection = connection(socket);
        if (connection == null) {
            socket.close(CloseStatus.POLICY_VIOLATION);
            return;
        }
        JsonNode command;
        try {
            command = json.readTree(message.getPayload());
        } catch (JsonProcessingException malformed) {
            socket.close(CloseStatus.BAD_DATA);
            return;
        }
        String type = command.path("type").asText("");
        long itemId = command.path("itemId").asLong(0);
        if (itemId <= 0) {
            socket.close(CloseStatus.BAD_DATA);
            return;
        }
        switch (type) {
            case "watch" -> watch(connection, itemId);
            case "unwatch" -> unwatch(connection, itemId);
            default -> socket.close(CloseStatus.POLICY_VIOLATION);
        }
    }

    /*
     * 【优化-21 · 已落地】不再手拼 JSON。
     *
     * 手拼的三个坑现在都没了：
     *   1) 值不转义（昵称带引号 JSON 就废）→ 由 ObjectMapper 负责；
     *   2) 字段名是字符串字面量（前端也有一份，改一处忘一处就静默失联）→ 由下面的类定义，改字段编译器会报错；
     *   3) 两个方法各拼一遍 → 现在只有一个 push() 出口。
     */
    @TransactionalEventListener
    public void chatChanged(ChatChanged event) {
        ChatNotice notice = new ChatNotice("chat", event.getConversationId());
        push(event.getBuyerId(), notice);
        push(event.getSellerId(), notice);
    }

    public void auctionSettled(long seller, Long buyer, long auctionId, Long reservationId, String outcome) {
        SettledNotice notice = new SettledNotice("auction-settled", auctionId, reservationId, outcome);
        push(seller, notice);
        if (buyer != null) {
            push(buyer, notice);
        }
    }

    /**
     * 有人出价成功，把新价格推给所有正在看这件商品的人（【需求-29 · 实时行情】）。
     *
     * <p>为什么用 {@code @TransactionalEventListener}：{@code BidService.bid()} 是事务方法，
     * 默认 phase 是 AFTER_COMMIT —— 只有事务提交成功才推送。若在事务内直接推，
     * 一旦后续回滚，观众会看到一个并不存在的最高价，而且这个假价格不会自己纠正。
     *
     * <p>推送内容只含价格，不含出价人：这是扇出给所有围观者的消息，
     * 带上 bidderId 等于向全站广播"谁在买这件东西"。
     */
    @TransactionalEventListener
    public void auctionPriceChanged(AuctionPriceChanged event) {
        PriceNotice notice = new PriceNotice("auction-price", event.getItemId(), event.getAuctionId(),
                event.getHighestPrice(), event.getNextMinimum());
        String message = serialize(notice);
        if (message == null) {
            return;
        }
        for (Connection watcher : watchers.getOrDefault(event.getItemId(), Set.of())) {
            deliver(watcher, message);
        }
    }

    /**
     * 拍卖成交生成的预约被取消时通知卖家（【需求-12 · 方案 a】）。
     *
     * 为什么只通知卖家：买家自己点的取消，他自己知道；卖家不知道 ——
     * 而这单取消之后商品会变成 OFF_SHELF，卖家必须重新 revise + 提交审核才能再上架。
     * 不通知他，他就只能等下次打开"我的发布"才发现商品没了。
     */
    @TransactionalEventListener
    public void reservationClosed(ReservationClosed event) {
        push(event.getSellerId(), new ClosedNotice("reservation-closed", event.getItemId(), event.getReservationId()));
    }

    /** 按账号推送：序列化一次，发给这个账号的所有连接。 */
    private void push(long accountId, Object payload) {
        String message = serialize(payload);
        if (message == null) {
            return;
        }
        for (Connection connection : clients.getOrDefault(accountId, Set.of())) {
            deliver(connection, message);
        }
    }

    private String serialize(Object payload) {
        try {
            return json.writeValueAsString(payload);
        } catch (JsonProcessingException failure) {
            log.warn("Could not serialize websocket payload {}", payload.getClass().getSimpleName(), failure);
            return null;
        }
    }

    /**
     * 发给一条连接。按账号推送和按商品广播共用这一段，鉴权复用窗口也只有这一处实现。
     */
    private void deliver(Connection connection, String message) {
        WebSocketSession socket = connection.getSocket();
        try {
            if (System.currentTimeMillis() - connection.getCheckedAt() > RECHECK_MILLIS) {
                if (!sessions.mayReceive(connection.getAccount())) {
                    socket.close(CloseStatus.POLICY_VIOLATION);
                    return;
                }
                connection.setCheckedAt(System.currentTimeMillis());
            }
            if (socket.isOpen()) {
                socket.sendMessage(new TextMessage(message));
            }
        } catch (IOException | DataAccessException | IllegalStateException failure) {
            log.debug("WebSocket notification failed for {}", socket.getId(), failure);
        }
    }

    private void watch(Connection connection, long itemId) {
        if (!connection.getWatching().add(itemId)) {
            return;   // 已订阅，幂等：重连重放、多条指令重复发都不该报错
        }
        if (connection.getWatching().size() > MAX_WATCHED) {
            connection.getWatching().remove(itemId);
            log.debug("WebSocket {} exceeded {} watched items", connection.getSocket().getId(), MAX_WATCHED);
            return;
        }
        watchers.compute(itemId, (id, existing) -> {
            Set<Connection> set = existing == null ? ConcurrentHashMap.<Connection>newKeySet() : existing;
            set.add(connection);
            return set;
        });
    }

    private void unwatch(Connection connection, long itemId) {
        if (!connection.getWatching().remove(itemId)) {
            return;
        }
        watchers.computeIfPresent(itemId, (id, set) -> {
            set.remove(connection);
            return set.isEmpty() ? null : set;
        });
    }

    /** 按 socket id 找到注册时创建的那个 Connection 对象（Set 里存的不是 session 本身）。 */
    private Connection connection(WebSocketSession socket) {
        MarketPrincipal account = identity(socket);
        if (account == null) {
            return null;
        }
        for (Connection connection : clients.getOrDefault(account.getId(), Set.of())) {
            if (connection.getSocket().getId().equals(socket.getId())) {
                return connection;
            }
        }
        return null;
    }

    private MarketPrincipal identity(WebSocketSession socket) {
        return socket.getPrincipal() instanceof Authentication auth && auth.getPrincipal() instanceof MarketPrincipal principal
                ? principal : null;
    }

    /**
     * 一条已建立的连接。
     *
     * 【必须保留 equals / hashCode】clients 的值是 Set（ConcurrentHashMap.newKeySet()），
     * add / removeIf 都依赖相等性判断。少了这两个方法，equals 退化成引用比较，
     * 断线时 set.removeIf 清不掉，Set 会越攒越大（内存泄漏 + 重复推送）。
     *
     * 【注意】{@link #checkedAt} 是可变字段，**绝不能**参与 equals/hashCode：
     * 元素放进 HashSet 后改 hashCode，removeIf 就再也定位不到它（表现为"连接关不掉、越积越多"）。
     * 所以这里显式限定只有 account + socket 参与相等性判断。
     *
     * 【watching 为什么不参与 equals】它也是可变的（订阅/取消订阅会改），
     * 参与相等性会出现和 checkedAt 一样的问题；它只用于断开时精确清理，不需要相等语义。
     */
    @Data
    @EqualsAndHashCode(onlyExplicitlyIncluded = true)
    private static class Connection {
        @EqualsAndHashCode.Include
        private final MarketPrincipal account;
        @EqualsAndHashCode.Include
        private final WebSocketSession socket;
        private volatile long checkedAt;
        private final Set<Long> watching = ConcurrentHashMap.newKeySet();

        Connection(MarketPrincipal account, WebSocketSession socket, long checkedAt) {
            this.account = account;
            this.socket = socket;
            this.checkedAt = checkedAt;
        }
    }

    /** 有新消息。前端收到后去拉增量，不指望推送里带正文。 */
    @Data
    @AllArgsConstructor
    @NoArgsConstructor
    public static class ChatNotice {
        private String type;
        private long conversationId;
    }

    /** 拍卖结算完成。 */
    @Data
    @AllArgsConstructor
    @NoArgsConstructor
    public static class SettledNotice {
        private String type;
        private long auctionId;
        private Long reservationId;
        private String outcome;
    }

    /** 拍卖成交的预约被取消（告诉卖家商品已下架，需要重新提交审核）。 */
    @Data
    @AllArgsConstructor
    @NoArgsConstructor
    public static class ClosedNotice {
        private String type;
        private long itemId;
        private long reservationId;
    }

    /**
     * 有人出价了，价格变了。
     *
     * <p>不带出价人任何信息（id、昵称都没有）：这条消息会发给所有围观者，
     * 前端要显示"某某出价了"时，应该自己按 itemId 去查公开信息，而不是靠广播带货。
     */
    @Data
    @AllArgsConstructor
    @NoArgsConstructor
    public static class PriceNotice {
        private String type;
        private long itemId;
        private long auctionId;
        private BigDecimal highestPrice;
        private BigDecimal nextMinimum;
    }
}
