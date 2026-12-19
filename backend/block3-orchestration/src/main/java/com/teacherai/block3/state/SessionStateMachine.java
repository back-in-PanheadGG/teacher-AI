package com.teacherai.block3.state;

import com.teacherai.contract.chat.SessionStatus;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * 备课会话显式状态机。
 *
 * <p>核心约束：GENERATING 只能由一次确认生成进入；生成期间再次触发必须返回 40903；
 * 生成无论成功或失败都必须收敛到 COMPLETED 或 READY_TO_GENERATE，不允许永久停留在 GENERATING。</p>
 */
public final class SessionStateMachine {

    private static final Map<SessionStatus, Set<SessionStatus>> ALLOWED = new EnumMap<>(SessionStatus.class);

    static {
        ALLOWED.put(SessionStatus.COLLECTING,
                EnumSet.of(SessionStatus.COLLECTING, SessionStatus.READY_TO_GENERATE, SessionStatus.GENERATING));
        ALLOWED.put(SessionStatus.READY_TO_GENERATE,
                EnumSet.of(SessionStatus.COLLECTING, SessionStatus.READY_TO_GENERATE, SessionStatus.GENERATING));
        ALLOWED.put(SessionStatus.GENERATING,
                EnumSet.of(SessionStatus.GENERATING, SessionStatus.COMPLETED,
                        SessionStatus.READY_TO_GENERATE, SessionStatus.COLLECTING));
        ALLOWED.put(SessionStatus.COMPLETED,
                EnumSet.of(SessionStatus.COLLECTING, SessionStatus.READY_TO_GENERATE, SessionStatus.GENERATING));
    }

    private SessionStateMachine() {
    }

    /**
     * 一条新的教师发言已成功提取意图后，计算下一会话状态。
     * 生成中的会话允许继续修改“当前意图草稿”，但冻结快照与生成状态保持不变。
     */
    public static SessionStatus afterIntentUpdated(SessionStatus current, boolean intentComplete) {
        if (current == SessionStatus.GENERATING) {
            return SessionStatus.GENERATING;
        }
        SessionStatus target = intentComplete ? SessionStatus.READY_TO_GENERATE : SessionStatus.COLLECTING;
        return transition(current, target);
    }

    /**
     * 教师确认生成时原子推进到 GENERATING；生成中重复触发返回业务错误 40903。
     */
    public static SessionStatus afterGenerationStarted(SessionStatus current) {
        if (current == SessionStatus.GENERATING) {
            throw new BusinessException(ErrorCode.GENERATION_IN_PROGRESS);
        }
        return transition(current, SessionStatus.GENERATING);
    }

    public static SessionStatus afterGenerationSucceeded(SessionStatus current) {
        if (current != SessionStatus.GENERATING) {
            throw new IllegalStateException("只有 GENERATING 会话可以进入 COMPLETED，当前状态: " + current);
        }
        return transition(current, SessionStatus.COMPLETED);
    }

    /**
     * 生成失败/中断后的失败回滚：无论原因为何都恢复到可重试状态，绝不卡死。
     */
    public static SessionStatus afterGenerationFailed(SessionStatus current) {
        return afterGenerationFailed(current, true);
    }

    /**
     * 生成期间教师仍可修改当前意图草稿；回滚时按草稿完整性选择 READY 或 COLLECTING，
     * 避免不完整草稿被标成可生成。
     */
    public static SessionStatus afterGenerationFailed(SessionStatus current, boolean intentComplete) {
        if (current == SessionStatus.GENERATING) {
            return transition(current, intentComplete
                    ? SessionStatus.READY_TO_GENERATE : SessionStatus.COLLECTING);
        }
        return current;
    }

    public static SessionStatus transition(SessionStatus current, SessionStatus target) {
        if (current == null || target == null) {
            throw new IllegalStateException("会话状态与目标状态均不能为空");
        }
        if (!ALLOWED.getOrDefault(current, Set.of()).contains(target)) {
            throw new IllegalStateException("非法会话状态流转: " + current + " -> " + target);
        }
        return target;
    }
}
