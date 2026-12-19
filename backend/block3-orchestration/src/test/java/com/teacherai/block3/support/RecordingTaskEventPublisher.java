package com.teacherai.block3.support;

import com.teacherai.contract.task.TaskEventPublisher;
import com.teacherai.contract.task.TaskStatus;
import com.teacherai.contract.task.TaskType;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

/** 线程安全的任务事件记录桩，供异步编排测试等待终态并断言分阶段进度。 */
public class RecordingTaskEventPublisher implements TaskEventPublisher {

    private final AtomicInteger sequence = new AtomicInteger();
    private final ConcurrentHashMap<String, List<PublishedEvent>> events = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, CompletableFuture<PublishedEvent>> terminals = new ConcurrentHashMap<>();

    public void reset() {
        sequence.set(0);
        events.clear();
        terminals.clear();
    }

    @Override
    public String createTask(String projectId, TaskType type, String initMessage) {
        String taskId = "task-test-" + sequence.incrementAndGet();
        events.put(taskId, new CopyOnWriteArrayList<>());
        terminals.put(taskId, new CompletableFuture<>());
        publish(new PublishedEvent(taskId, TaskStatus.PENDING, 0, initMessage, null));
        return taskId;
    }

    @Override
    public void updateProgress(String taskId, TaskStatus status, int progress, String message, Object payload) {
        publish(new PublishedEvent(taskId, status, progress, message, payload));
    }

    private void publish(PublishedEvent event) {
        events.computeIfAbsent(event.taskId(), ignored -> new CopyOnWriteArrayList<>()).add(event);
        if (event.status() == TaskStatus.SUCCEEDED || event.status() == TaskStatus.FAILED) {
            terminals.computeIfAbsent(event.taskId(), ignored -> new CompletableFuture<>()).complete(event);
        }
    }

    public PublishedEvent awaitTerminal(String taskId, Duration timeout) {
        try {
            return terminals.get(taskId).get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (Exception exception) {
            throw new AssertionError("等待任务 " + taskId + " 终态超时/失败", exception);
        }
    }

    public List<PublishedEvent> events(String taskId) {
        return List.copyOf(events.getOrDefault(taskId, List.of()));
    }

    public List<Integer> runningProgress(String taskId) {
        return events(taskId).stream()
                .filter(event -> event.status() == TaskStatus.RUNNING)
                .map(PublishedEvent::progress)
                .collect(Collectors.toList());
    }

    public record PublishedEvent(String taskId, TaskStatus status, int progress, String message, Object payload) {
    }
}
