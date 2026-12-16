package com.campusmarket;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration;
import org.springframework.scheduling.annotation.EnableScheduling;

/*
 * @EnableScheduling 放在启动类上，而不是某个定时任务类上：
 * 以前它挂在 AuctionSettlementJob 上，而那个类带 @ConditionalOnProperty ——
 * 一旦关掉拍卖结算，预约超时任务也会跟着一起失效。调度开关应该独立于具体任务。
 */
@EnableScheduling
@SpringBootApplication(exclude = UserDetailsServiceAutoConfiguration.class)
public class CampusMarketApplication {
    public static void main(String[] args) {
        SpringApplication.run(CampusMarketApplication.class, args);
    }
}
