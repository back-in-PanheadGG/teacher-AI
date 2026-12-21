package com.teacherai.block3.service;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.Objects;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 单实例内按会话串行化“教师发言提取”和“生成启动”，避免同一会话的并发读写丢失更新。
 *
 * <p>锁按会话 ID 哈希分片为固定数量，不随会话数增长；调用前必须先完成会话存在性与
 * 项目归属校验。生成启动和异步收尾都以数据库行锁 {@code SELECT ... FOR UPDATE} 作为
 * 最终一致性保障，因此异步收尾不再等待此锁，避免被同会话慢 LLM 调用阻塞。</p>
 *
 * <p><strong>部署约束：</strong>当前“同一会话并发发言”的串行化只在单实例内完整成立；
 * 多实例部署需在网关按会话粘性路由，或进一步将意图提取改造成带版本校验的乐观重试。</p>
 */
@Component
@ConditionalOnProperty(name = "teacherai.mock.block3-chat", havingValue = "false", matchIfMissing = false)
public class SessionLockRegistry {

    private static final int STRIPE_COUNT = 64;

    private final ReentrantLock[] locks = new ReentrantLock[STRIPE_COUNT];

    public SessionLockRegistry() {
        for (int i = 0; i < locks.length; i++) {
            locks[i] = new ReentrantLock();
        }
    }

    public ReentrantLock forSession(String sessionId) {
        Objects.requireNonNull(sessionId, "sessionId 不能为空");
        return locks[Math.floorMod(sessionId.hashCode(), locks.length)];
    }
}
