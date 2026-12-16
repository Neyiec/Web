package com.campusmarket.chat;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 消息落库后发布的领域事件。
 *
 * 【优化-17】从 {@code ChatController} 的内部类提成独立类：
 * 现在发布者是 {@link ChatService}、监听者是 {@code MarketSocket}，
 * 事件夹在 Controller 里会让"谁负责业务"更模糊。放在包内独立文件里，一眼能看出这是领域事件。
 */
@Data
@AllArgsConstructor
@NoArgsConstructor
public class ChatChanged {
    private long buyerId;
    private long sellerId;
    private long conversationId;
}
