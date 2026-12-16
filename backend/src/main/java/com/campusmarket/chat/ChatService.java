package com.campusmarket.chat;

import java.util.List;
import java.util.UUID;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.campusmarket.item.MarketItem;
import com.campusmarket.item.MarketItemService;

import static com.campusmarket.item.MarketItemService.requireState;

/**
 * 会话与消息的业务逻辑。
 *
 * 【优化-17 · 已落地】原来这些代码全在 {@code ChatController} 里：@Transactional、行锁、
 * 幂等判断、发领域事件。判据很简单 —— 一个方法既有 @Transactional 又超过 15 行，就该在 Service 里。
 *
 * 搬家的收益不只是"好看"：
 *   - 以后加"撤回消息""敏感词过滤"不用再往 Controller 堆；
 *   - 可以脱离 HTTP 写单测（以前想测幂等，得用 MockMvc 起整个 MVC）。
 *
 * 注意这里**没有**把 read/membership 也塞进一个"大而全"的 Service 就完事：
 * membership 是纯查询（不加事务），read 只有两句 SQL —— 它们的价值是"权限判断只有一份实现"，
 * 不是"分层好看"。分层是为了能测试和复用，不是为了套模板。
 */
@Service
public class ChatService {
    private final ChatMapper chat;
    private final MarketItemService items;
    private final ApplicationEventPublisher events;

    public ChatService(ChatMapper chat, MarketItemService items, ApplicationEventPublisher events) {
        this.chat = chat;
        this.items = items;
        this.events = events;
    }

    public List<ChatMapper.Conversation> list(long user) {
        return chat.list(user);
    }

    @Transactional
    public long open(long user, long itemId) {
        MarketItem item = items.publicItem(itemId);
        MarketItemService.requireState(item.getSellerId() != user, "不能联系自己。");
        chat.open(item.getId(), user);
        return chat.findId(item.getId(), user);
    }

    public List<ChatMapper.Message> messages(long user, long id, Long before, Long after) {
        membership(user, id);
        if (after != null) {
            return chat.messagesAfter(id, after);
        }
        return chat.messages(id, before == null ? Long.MAX_VALUE : before);
    }

    /**
     * 发送消息（幂等：同一个 requestId 只会落一条）。
     *
     * 【优化-18 · 已落地】幂等路径从"乐观插 + 回查 + 比对"三步改成了"先查 + 插 + 兜底"。
     *
     * 旧写法能扛住并发，但读代码的人要同时理解：ON DUPLICATE KEY UPDATE id=id 是什么意思、
     * FOR UPDATE 在这里锁什么、"查到了但内容不同"为什么算冲突。三种隐含约定叠在一起，
     * 出错时很难判断是哪一层的问题。
     *
     * 新写法就三步：先按唯一键查（uk 索引，很快）→ 命中就比对内容 → 没命中才 INSERT，
     * 并且捕获 DuplicateKeyException 兜住真正的并发（两个请求同时通过了 SELECT）。
     * 语义完全等价，但每一步都能单独讲清楚。
     *
     * 为什么还留着 lockConversation：它串行化的是"同一个会话里的写入"，
     * 保证 last_message_at 不会被两个并发发送写成回退值；幂等本身不依赖它。
     */
    @Transactional
    public ChatMapper.Message send(long user, long id, UUID requestId, String body) {
        ChatMapper.Conversation conversation = membership(user, id);
        MarketItemService.requireText(body, 2000, "请输入 1 至 2000 字的消息。");
        if (requestId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "缺少消息编号。");
        }
        String key = requestId.toString();
        String text = body.strip();

        chat.lockConversation(id);

        ChatMapper.Message existing = chat.findMessage(id, user, key);
        if (existing != null) {
            requireState(existing.getBody().equals(text), "该消息编号已被使用。");
            return existing;
        }
        try {
            chat.insert(id, user, key, text);
        } catch (DuplicateKeyException duplicate) {
            // 两个请求几乎同时通过了上面的 SELECT，后插的那个会撞 uk_chat_messages_client。
            ChatMapper.Message raced = chat.findMessage(id, user, key);
            requireState(raced != null && raced.getBody().equals(text), "该消息编号已被使用。");
            return raced;
        }

        ChatMapper.Message created = chat.findMessage(id, user, key);
        chat.touch(id, created.getCreatedAt());
        events.publishEvent(new ChatChanged(conversation.getBuyerId(), conversation.getSellerId(), id));
        return created;
    }

    /**
     * 上报已读。
     *
     * 【BUG-19 · 已修复】先校验 messageId 是否属于这个会话，再推进已读位置。
     * 旧写法直接 UPDATE ... JOIN，messageId 不属于会话时影响 0 行、照样返回 200，
     * 前端表现就是"未读小红点怎么点都不消失"。
     * 没有用"受影响行数 != 1"判断，因为 MySQL 在"值没变化"时也返回 0，重复已读会误报。
     */
    public void read(long user, long id, long messageId) {
        membership(user, id);
        if (chat.messageIn(id, messageId) == 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "该消息不属于当前会话。");
        }
        chat.read(id, user, messageId);
    }

    /** 会话成员校验。不是买家也不是卖家时统一 404，不暴露"这个会话存在"。 */
    private ChatMapper.Conversation membership(long user, long id) {
        ChatMapper.Conversation member = chat.member(id, user);
        if (member == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "会话不存在。");
        }
        return member;
    }
}
