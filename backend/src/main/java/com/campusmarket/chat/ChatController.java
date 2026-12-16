package com.campusmarket.chat;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import com.campusmarket.common.Result;
import com.campusmarket.security.MarketPrincipal;
import lombok.Data;

/**
 * 会话与消息接口。
 *
 * 【优化-17 · 已落地】Controller 只做三件事：绑定参数、调 Service、包 {@link Result}。
 * 加锁、幂等、发事件全在 {@link ChatService} 里。
 */
@RestController
@RequestMapping("/api/conversations")
public class ChatController {
    private final ChatService service;

    public ChatController(ChatService service) {
        this.service = service;
    }

    @GetMapping
    public Result<List<ChatMapper.Conversation>> list(@AuthenticationPrincipal MarketPrincipal account) {
        return Result.ok(service.list(account.getId()));
    }

    @PostMapping
    public Result<Map<String, Long>> open(@AuthenticationPrincipal MarketPrincipal account,
                                          @RequestBody OpenInput input) {
        return Result.ok(Map.of("id", service.open(account.getId(), input.getItemId())));
    }

    @GetMapping("/{id}/messages")
    public Result<List<ChatMapper.Message>> messages(@AuthenticationPrincipal MarketPrincipal account,
                                                     @PathVariable long id,
                                                     @RequestParam(required = false) Long before,
                                                     @RequestParam(required = false) Long after) {
        return Result.ok(service.messages(account.getId(), id, before, after));
    }

    @PostMapping("/{id}/messages")
    public Result<ChatMapper.Message> send(@AuthenticationPrincipal MarketPrincipal account,
                                           @PathVariable long id, @RequestBody SendInput input) {
        return Result.ok(service.send(account.getId(), id, input.getRequestId(), input.getBody()));
    }

    @PostMapping("/{id}/read")
    public Result<Void> read(@AuthenticationPrincipal MarketPrincipal account, @PathVariable long id,
                             @RequestBody ReadInput input) {
        service.read(account.getId(), id, input.getMessageId());
        return Result.ok();
    }

    /** 创建或打开会话的请求体。 */
    @Data
    public static class OpenInput {
        private long itemId;
    }

    /** 发送消息的请求体。 */
    @Data
    public static class SendInput {
        private UUID requestId;
        private String body;
    }

    /** 已读上报的请求体。 */
    @Data
    public static class ReadInput {
        private long messageId;
    }
}
