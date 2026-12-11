package com.teacherai.block5.runtime.mock;

import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import com.teacherai.contract.lesson.CodeBlockDTO;
import com.teacherai.contract.lesson.LessonCodeQueryService;
import com.teacherai.contract.sandbox.CodeSessionDTO;
import com.teacherai.contract.sandbox.CreateCodeSessionRequest;
import com.teacherai.contract.sandbox.DebugCommandRequest;
import com.teacherai.contract.sandbox.DebugCommandType;
import com.teacherai.contract.sandbox.DebugEventDTO;
import com.teacherai.contract.sandbox.DebugEventType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 区块 5 代码沙箱 Mock 内核单元测试（本轮「单变量对照调试增强」必过用例）。
 *
 * <ol>
 *   <li>versionId + codeBlockId：断点 → 运行 PAUSED → 单步 → 继续 → 结束 COMPLETED 全流程；</li>
 *   <li>customCode 单变量变体：无 codeBlockId 亦可运行，locals 键序确定、跨多次运行稳定；</li>
 *   <li>死循环：RUN 立即推送带中文教学提示的 TIMEOUT，不空转；</li>
 *   <li>补充：越权关键字提交即被 40301 拦截；长值 locals 按 ≤200 字符截断。</li>
 * </ol>
 */
class CodeSandboxControllerTest {

    private static final String ARRAY_SOURCE = """
            nums = [10, 20, 30, 40]
            total = 0
            for i, val in enumerate(nums):
                total = total + val
                print(f"step {i}: val={val}, total={total}")
            print("final total =", total)
            """.stripTrailing();

    private static final String BASE_LINKED = """
            class Node:
                def __init__(self, val, nxt=None):
                    self.val = val
                    self.next = nxt

            head = Node(10, Node(20, Node(30)))
            curr = head
            total = 0
            while curr is not None:
                total += curr.val
                print("visit:", curr.val, "total:", total)
                curr = curr.next
            print("done, sum =", total)
            """.stripTrailing();

    // 单变量对照变体：把累加改成覆盖赋值（同一份代码仅改 1 个运算符/写法）
    private static final String VARIANT_LINKED = BASE_LINKED.replace("total += curr.val", "total = curr.val");

    private static MockCodeSandboxController controllerWith(CodeBlockDTO... blocks) {
        StubLessonCodeQuery stub = new StubLessonCodeQuery();
        for (CodeBlockDTO block : blocks) {
            stub.put(block);
        }
        return new MockCodeSandboxController(stub);
    }

    private static String newSession(MockCodeSandboxController controller, CreateCodeSessionRequest req) {
        return controller.createSession(req).data().sessionId();
    }

    private static void command(MockCodeSandboxController controller, String sessionId,
                                DebugCommandType type, List<Integer> breakpoints) {
        controller.sendCommand(sessionId, new DebugCommandRequest(type, breakpoints));
    }

    /** 反复单步直到 COMPLETED / TIMEOUT / ERROR，返回全部事件。 */
    private static List<DebugEventDTO> stepToEnd(MockCodeSandboxController controller, String sessionId) {
        for (int guard = 0; guard < 500; guard++) {
            String status = controller.sendCommand(sessionId, new DebugCommandRequest(DebugCommandType.STEP, null))
                    .data().sessionStatus();
            if ("COMPLETED".equals(status) || "TIMEOUT".equals(status) || "ERROR".equals(status)) {
                break;
            }
        }
        return controller.eventHistory(sessionId);
    }

    private static String signature(List<DebugEventDTO> events) {
        StringBuilder sb = new StringBuilder();
        for (DebugEventDTO e : events) {
            sb.append(e.eventType()).append('@').append(e.currentLine()).append('=')
                    .append(new java.util.TreeMap<>(e.locals())).append('|').append(e.stdoutDelta()).append('\n');
        }
        return sb.toString();
    }

    private static void assertLocalsSorted(Map<String, String> locals) {
        List<String> keys = new ArrayList<>(locals.keySet());
        List<String> sorted = new ArrayList<>(keys);
        sorted.sort(Comparator.naturalOrder());
        assertThat(keys).as("locals 键序必须按变量名升序稳定").isEqualTo(sorted);
    }

    @Test
    @DisplayName("① versionId + codeBlockId：断点→运行→单步→继续→结束 全流程")
    void blockIdFullFlow() {
        MockCodeSandboxController controller = controllerWith(
                new CodeBlockDTO("v1", "arr", "数组求和", "python", ARRAY_SOURCE));
        String sid = newSession(controller,
                new CreateCodeSessionRequest("v1", "arr", null, null));
        assertThat(sid).isNotBlank();

        // 设置第 3 行断点并运行 → 恰在第 3 行 PAUSED，带回 nums / total
        command(controller, sid, DebugCommandType.SET_BREAKPOINT, List.of(3));
        command(controller, sid, DebugCommandType.RUN, null);
        DebugEventDTO firstPause = lastEvent(controller, sid);
        assertThat(firstPause.eventType()).isEqualTo(DebugEventType.PAUSED);
        assertThat(firstPause.currentLine()).isEqualTo(3);
        assertThat(firstPause.locals()).containsKeys("nums", "total");
        assertLocalsSorted(firstPause.locals());

        // 单步 → 第 4 行 PAUSED，带回 i / val / total
        command(controller, sid, DebugCommandType.STEP, null);
        DebugEventDTO stepPause = lastEvent(controller, sid);
        assertThat(stepPause.eventType()).isEqualTo(DebugEventType.PAUSED);
        assertThat(stepPause.currentLine()).isEqualTo(4);
        assertThat(stepPause.locals()).containsKeys("i", "val", "total");
        assertLocalsSorted(stepPause.locals());

        // 继续直到结束
        for (int guard = 0; guard < 50; guard++) {
            String status = controller.sendCommand(sid,
                    new DebugCommandRequest(DebugCommandType.CONTINUE, null)).data().sessionStatus();
            if ("COMPLETED".equals(status)) {
                break;
            }
        }
        DebugEventDTO completed = lastEvent(controller, sid);
        assertThat(completed.eventType()).isEqualTo(DebugEventType.COMPLETED);
        assertThat(completed.locals()).containsEntry("total", "100");

        // 清理会话
        assertThat(controller.closeSession(sid).data().closed()).isTrue();
        assertThat(controller.eventHistory(sid)).isEmpty();
    }

    @Test
    @DisplayName("② customCode 单变量变体：无 codeBlockId 可运行，locals 键序稳定且跨运行一致")
    void customVariantStableLocals() {
        MockCodeSandboxController controller = controllerWith();

        // 变体：仅传 customCode（不带 versionId / codeBlockId），应正常创建、不报 40406
        String variantA = newSession(controller,
                new CreateCodeSessionRequest(null, null, VARIANT_LINKED, "python"));
        List<DebugEventDTO> eventsA = stepToEnd(controller, variantA);
        assertThat(controller.eventHistory(variantA)).isNotEmpty();

        String variantB = newSession(controller,
                new CreateCodeSessionRequest(null, null, VARIANT_LINKED, "python"));
        List<DebugEventDTO> eventsB = stepToEnd(controller, variantB);

        // 稳定性：同一 customCode 两次运行的完整事件序列（含 locals 顺序与值）完全一致
        assertThat(signature(eventsB)).isEqualTo(signature(eventsA));

        // 所有 PAUSED / COMPLETED 的 locals 键序升序
        for (DebugEventDTO e : eventsA) {
            assertLocalsSorted(e.locals());
        }
        DebugEventDTO variantDone = eventsA.get(eventsA.size() - 1);
        assertThat(variantDone.eventType()).isEqualTo(DebugEventType.COMPLETED);
        assertThat(variantDone.locals()).containsEntry("total", "30");

        // 对照：原代码块（累加）结果应为 60，体现单变量差异
        String base = newSession(controller,
                new CreateCodeSessionRequest(null, null, BASE_LINKED, "python"));
        List<DebugEventDTO> baseEvents = stepToEnd(controller, base);
        DebugEventDTO baseDone = baseEvents.get(baseEvents.size() - 1);
        assertThat(baseDone.locals()).containsEntry("total", "60");
    }

    @Test
    @DisplayName("③ 死循环：RUN 立即推送带中文教学提示的 TIMEOUT，不空转")
    void infiniteLoopTimesOut() {
        MockCodeSandboxController controller = controllerWith();
        String sid = newSession(controller,
                new CreateCodeSessionRequest(null, null, "while True:\n    pass", "python"));

        command(controller, sid, DebugCommandType.RUN, null);
        DebugEventDTO timeout = lastEvent(controller, sid);
        assertThat(timeout.eventType()).isEqualTo(DebugEventType.TIMEOUT);
        assertThat(timeout.message()).contains("超时").contains("死循环").contains("沙箱已安全中止");
        assertThat(controller.sendCommand(sid, new DebugCommandRequest(DebugCommandType.STEP, null))
                .data().sessionStatus()).isEqualTo("TIMEOUT");
    }

    @Test
    @DisplayName("补充：越权关键字提交即被 40301 拦截")
    void blacklistedCodeRejected() {
        MockCodeSandboxController controller = controllerWith();
        assertThatThrownBy(() -> controller.createSession(
                new CreateCodeSessionRequest(null, null, "import os\nprint(os.getcwd())", "python")))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.SANDBOX_SECURITY_BLOCKED);
    }

    @Test
    @DisplayName("补充：locals 单值按 ≤200 字符截断")
    void localsValueTruncated() {
        MockCodeSandboxController controller = controllerWith();
        String longLiteral = "\"" + "a".repeat(260) + "\"";
        String sid = newSession(controller,
                new CreateCodeSessionRequest(null, null, "big = " + longLiteral + "\n", "python"));
        List<DebugEventDTO> events = stepToEnd(controller, sid);
        DebugEventDTO done = events.get(events.size() - 1);
        assertThat(done.locals()).containsKey("big");
        assertThat(done.locals().get("big")).hasSize(200);
    }

    private static DebugEventDTO lastEvent(MockCodeSandboxController controller, String sessionId) {
        List<DebugEventDTO> events = controller.eventHistory(sessionId);
        assertThat(events).isNotEmpty();
        return events.get(events.size() - 1);
    }

    /** 只读代码块桩：模拟区块 4 的 LessonCodeQueryService。 */
    private static final class StubLessonCodeQuery implements LessonCodeQueryService {
        private final Map<String, CodeBlockDTO> blocks = new HashMap<>();

        void put(CodeBlockDTO block) {
            blocks.put(block.versionId() + "/" + block.blockId(), block);
        }

        @Override
        public List<CodeBlockDTO> getCodeBlocks(String versionId) {
            return blocks.values().stream().filter(b -> b.versionId().equals(versionId)).toList();
        }

        @Override
        public Optional<CodeBlockDTO> getCodeBlock(String versionId, String blockId) {
            return Optional.ofNullable(blocks.get(versionId + "/" + blockId));
        }
    }
}
