package com.teacherai.block1.task;

import com.teacherai.contract.task.TaskStatus;
import com.teacherai.contract.task.TaskType;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;

/**
 * {@code sys_async_task} 数据访问接口。
 */
public interface SysAsyncTaskRepository extends JpaRepository<SysAsyncTaskEntity, String> {

    List<SysAsyncTaskEntity> findTop50ByProjectIdOrderByCreatedAtDesc(String projectId);

    List<SysAsyncTaskEntity> findByTaskTypeAndStatusInOrderByCreatedAtAsc(TaskType taskType, Collection<TaskStatus> statuses);
}
