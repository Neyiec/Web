package com.campusmarket.chat;

import java.time.LocalDateTime;
import java.util.List;

import org.apache.ibatis.annotations.*;
import lombok.Data;

@Mapper
public interface ChatMapper {
    String CONVERSATIONS = """
            SELECT c.id,c.item_id,i.title,c.buyer_id,i.seller_id,
                   IF(c.buyer_id=#{user},s.nickname,b.nickname) AS peer,
                   EXISTS(SELECT 1 FROM chat_messages m WHERE m.conversation_id=c.id AND m.sender_id<>#{user}
                          AND m.id>IF(c.buyer_id=#{user},c.buyer_last_read_message_id,c.seller_last_read_message_id)) AS unread
            FROM conversations c JOIN items i ON i.id=c.item_id
            JOIN users b ON b.id=c.buyer_id JOIN users s ON s.id=i.seller_id
            """;
    String MEMBERS = "(c.buyer_id=#{user} OR i.seller_id=#{user})";

    @Select(CONVERSATIONS + "WHERE " + MEMBERS + " ORDER BY c.last_message_at DESC,c.id DESC")
    List<Conversation> list(long user);

    @Select(CONVERSATIONS + "WHERE c.id=#{id} AND " + MEMBERS)
    Conversation member(@Param("id") long id, @Param("user") long user);

    @Insert("""
            INSERT INTO conversations(item_id,buyer_id) VALUES(#{item},#{buyer})
            ON DUPLICATE KEY UPDATE id=id
            """)
    void open(@Param("item") long item, @Param("buyer") long buyer);

    @Select("SELECT id FROM conversations WHERE item_id=#{item} AND buyer_id=#{buyer}")
    long findId(@Param("item") long item, @Param("buyer") long buyer);

    @Select("""
            SELECT id,sender_id,body,created_at FROM (
                SELECT id,sender_id,body,created_at FROM chat_messages
                WHERE conversation_id=#{id} AND id<#{before}
                ORDER BY id DESC LIMIT 50
            ) history ORDER BY id
            """)
    List<Message> messages(@Param("id") long id, @Param("before") long before);

    @Select("""
            SELECT id,sender_id,body,created_at FROM chat_messages
            WHERE conversation_id=#{id} AND id>#{after} ORDER BY id LIMIT 50
            """)
    List<Message> messagesAfter(@Param("id") long id, @Param("after") long after);

    @Select("SELECT id FROM conversations WHERE id=#{id} FOR UPDATE")
    long lockConversation(long id);

    /**
     * 插入消息。
     *
     * 【优化-18】不再用 {@code ON DUPLICATE KEY UPDATE id=id} 静默吞掉冲突 ——
     * 现在冲突是有意义的信息（说明另一个请求抢先插了），要让它抛 DuplicateKeyException，
     * 由 ChatService 捕获后回查比对。冲突判定交给唯一键 uk_chat_messages_client。
     */
    @Insert("""
            INSERT INTO chat_messages(conversation_id,sender_id,client_message_id,body)
            VALUES(#{id},#{user},#{key},#{body})
            """)
    void insert(@Param("id") long id, @Param("user") long user, @Param("key") String key,
                @Param("body") String body);

    /**
     * 按幂等键查一条消息（普通读，不加锁）。
     *
     * 以前这里是 {@code FOR UPDATE}：因为旧写法要"插了再去锁回来"。现在调用方持有会话行锁
     * （{@code lockConversation}）已经串行化了同一会话的写入，再对消息行加锁是多余的 ——
     * 而且是那种"看起来更安全、实际只是多一次锁开销"的写法。
     */
    @Select("""
            SELECT id,sender_id,body,created_at FROM chat_messages
            WHERE conversation_id=#{id} AND sender_id=#{user} AND client_message_id=#{key}
            """)
    Message findMessage(@Param("id") long id, @Param("user") long user, @Param("key") String key);

    @Update("UPDATE conversations SET last_message_at=GREATEST(COALESCE(last_message_at,#{time}),#{time}) WHERE id=#{id}")
    void touch(@Param("id") long id, @Param("time") LocalDateTime time);

    /**
     * 该消息是否属于这个会话：1 属于，0 不属于。
     *
     * <p>用于已读上报前的归属校验。走 chat_messages 主键 + conversation_id 过滤，
     * 一次主键查，代价可以忽略。
     */
    @Select("SELECT COUNT(*) FROM chat_messages WHERE id=#{message} AND conversation_id=#{id}")
    int messageIn(@Param("id") long id, @Param("message") long message);

    /**
     * 把会话的已读位置推进到 message 这条消息（只前进，不回退）。
     *
     * <p>返回受影响行数，**但这个值不能用来判断消息是否属于本会话**：
     * 消息不属于会话时 JOIN 匹配不到行返回 0；同一条消息重复已读时值没变化，
     * MySQL 也返回 0。两种情况的 0 无法区分，所以归属校验放在 {@link #messageIn} 里单独做，
     * 这里的返回值只留给调用方做诊断/日志。
     */
    @Update("""
            UPDATE conversations c JOIN chat_messages m ON m.conversation_id=c.id AND m.id=#{message}
            SET c.buyer_last_read_message_id=IF(c.buyer_id=#{user},GREATEST(c.buyer_last_read_message_id,m.id),c.buyer_last_read_message_id),
                c.seller_last_read_message_id=IF(c.buyer_id=#{user},c.seller_last_read_message_id,GREATEST(c.seller_last_read_message_id,m.id))
            WHERE c.id=#{id}
            """)
    int read(@Param("id") long id, @Param("user") long user, @Param("message") long message);

    /** 会话列表项。peer 是对端昵称，unread 由 SQL 的 EXISTS 子查询给出。 */
    @Data
    static class Conversation {
        private long id;
        private long itemId;
        private String title;
        private long buyerId;
        private long sellerId;
        private String peer;
        private boolean unread;
    }

    /** 聊天消息，直接作为接口响应体返回。 */
    @Data
    static class Message {
        private long id;
        private long senderId;
        private String body;
        private LocalDateTime createdAt;
    }
}
