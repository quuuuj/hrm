# 数智人事系统（二十）：异步文件任务与批量导入

第 18 期接入了 MinIO 对象存储，第 19 期通过三阶段协议实现了分片上传，支持大文件切片传输、断点续传，并在服务端合并为一个完整对象。

文件上传完成，并不意味着数据已经入库。在考勤打卡、加班核算、薪资核对等场景中，业务人员通常需要导入包含数百至数万行数据的 Excel 文件。如果在 HTTP 请求线程中同步解析文件并逐行写入数据库，请求就会长时间占用工作线程。大文件容易触发网关超时，并发导入多个文件时，还可能耗尽 Web 容器的工作线程。

另一个问题是错误数据的处理。如果某些行存在格式错误，或者关联员工不存在，整体事务回滚会导致同一批次中合法的数据也无法入库；如果直接跳过异常，又无法让导入人员了解具体哪些行存在问题，以及对应的错误原因。

本期在前两期的基础上，实现通用的异步文件任务执行引擎 `FileTaskEngine`。文件完成上传与合并后，系统创建一条任务记录，并将任务提交到独立线程池异步执行。引擎负责文件读取、状态与进度维护、错误行收集、错误文件生成和通知推送；各业务模块通过 `ImportProcessor` 接入，只负责批次内的数据校验与入库。

## 任务与错误明细两张表

异步任务需要在多个请求之间持续跟踪执行状态、记录处理进度并保存错误详情，因此需要一张任务主表。表结构见 `db/mysql/hrm.sql:1316`：

```sql
CREATE TABLE IF NOT EXISTS `file_task` (
    `id` bigint NOT NULL AUTO_INCREMENT,
    `task_type` varchar(20) NOT NULL COMMENT 'IMPORT / EXPORT',
    `module` varchar(50) NOT NULL COMMENT '业务模块',
    `status` varchar(30) NOT NULL COMMENT 'PENDING / RUNNING / SUCCESS / PARTIAL_SUCCESS / FAILED',
    `file_name` varchar(255) DEFAULT NULL COMMENT '下载文件名',
    `source_file_path` varchar(500) DEFAULT NULL COMMENT '源文件路径',
    `result_file_path` varchar(500) DEFAULT NULL COMMENT '导出结果文件路径',
    `error_file_path` varchar(500) DEFAULT NULL COMMENT '错误文件路径',
    `query_params` text COMMENT '导出参数',
    `total_count` int NOT NULL DEFAULT 0,
    `processed_count` int NOT NULL DEFAULT 0,
    `success_count` int NOT NULL DEFAULT 0,
    `fail_count` int NOT NULL DEFAULT 0,
    `fail_reason` varchar(1000) DEFAULT NULL,
    `operator_id` int DEFAULT NULL,
    `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `start_time` datetime DEFAULT NULL,
    `finish_time` datetime DEFAULT NULL,
    `update_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    KEY `idx_file_task_operator` (`operator_id`),
    KEY `idx_file_task_module_type` (`module`, `task_type`),
    KEY `idx_file_task_status` (`status`),
    KEY `idx_file_task_create_time` (`create_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='导入导出任务表';
```

主要字段的作用如下：

- `task_type` 与 `module` 分别对应 `TaskTypeEnum`（`IMPORT`、`EXPORT`）和 `TaskModuleEnum`（`ATTENDANCE`、`STAFF_OVERTIME`、`SALARY`）。联合索引 `idx_file_task_module_type` 用于业务页面按模块和任务类型筛选任务。
- `source_file_path`、`result_file_path`、`error_file_path` 分别保存源文件、导出结果和错误文件在 MinIO 中的对象键。`MinioArtifactStore.resolveSource`（`MinioArtifactStore.java:26`）读取源对象时，会先将其下载到本地临时目录，处理结束后由引擎在 `finally` 中删除临时文件；源对象本身则在任务进入终态后通过 `deleteSourceFile` 删除。任务记录中的路径统一按 MinIO 对象键解释，没有兼容本地绝对路径的分支。
- `total_count`、`processed_count`、`success_count`、`fail_count` 分别记录总行数、已处理行数、成功行数和失败行数。这些字段都以数据行为统计单位。由于流式读取无法在开始时确定文件总行数，因此 `total_count` 初始为 0，文件读取结束后再回填。前端根据这些字段展示处理进度和结果分布。
- `status` 定义了五种状态：初始状态 `PENDING`、执行状态 `RUNNING`，以及三个终态：全部成功时为 `SUCCESS`，存在错误行但合法数据已入库时为 `PARTIAL_SUCCESS`，流程抛出异常或文件读取阶段整体失败时为 `FAILED`。

另一张表用于保存行级错误明细，见 `db/mysql/hrm.sql:1346`：

```sql
CREATE TABLE IF NOT EXISTS `file_task_error` (
    `id` bigint NOT NULL AUTO_INCREMENT,
    `task_id` bigint NOT NULL,
    `row_num` int DEFAULT NULL,
    `raw_data` text,
    `error_message` varchar(1000) DEFAULT NULL,
    `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    KEY `idx_file_task_error_task` (`task_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='导入导出错误明细表';
```

每当一行数据校验失败，就会在这张表中记录一条错误明细，包括 Excel 行号 `row_num`、原始数据 `raw_data` 和错误原因 `error_message`。

`raw_data` 的具体格式由业务处理器决定：考勤处理器保存的是 `staffId=…、attendanceDate=…` 这样的摘要信息（`AttendanceImportProcessor.java:200-203`），加班和薪资处理器则直接序列化整行 DTO。

行号由引擎统一维护，业务处理器不需要自行计算。`ImportRow` 只声明了一个写入口 `setRowNum`（`ImportRow.java:11`），引擎在 `AnalysisEventListener.invoke` 中将 EasyExcel 的 0 基行下标加一后写回：

```java
// FileTaskEngine.java:84-87
if (data instanceof ImportRow row) {
    // EasyExcel 行下标从 0 开始，Excel 行号从 1 开始
    row.setRowNum(context.readRowHolder().getRowIndex() + 1);
}
```

考勤、加班和薪资三个行 DTO 都实现了 `ImportRow`，并使用 `@ExcelIgnore` 标记 `rowNum`。这个字段不由 Excel 内容决定，也不允许用户填写。业务处理器创建 `FileTaskError` 时直接读取 `row.getRowNum()`，保存的就是用户在 Excel 中看到的行号。

借助 `idx_file_task_error_task`，任务详情页既可以在线分页查询错误明细，也可以在任务结束后将错误记录导出为 Excel 文件。

## 线程池与任务认领

文件解析同时涉及 CPU 计算与 I/O 操作。如果直接使用 Spring 默认的异步线程池执行导入任务，大文件解析和数据写入可能长时间占用工作线程，进而影响其他异步任务的执行。

因此，项目在 `FileTaskExecutorConfig.java:11` 中单独声明了一个线程池：

```java
@Configuration
public class FileTaskExecutorConfig {

    @Primary
    @Bean("fileTaskExecutor")
    public ThreadPoolTaskExecutor fileTaskExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(4);
        executor.setMaxPoolSize(8);
        executor.setQueueCapacity(50);
        executor.setThreadNamePrefix("file-task-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.CallerRunsPolicy());
        executor.initialize();
        return executor;
    }
}
```

线程池的核心参数考虑如下：

- **核心线程数 4、最大线程数 8**：按照常见的 4 到 8 核运行环境设置，避免并发解析时线程过多，增加 CPU 竞争和内存压力。
- **队列容量 50 + `CallerRunsPolicy`**：队列容量有限，当线程池和队列都达到容量上限时，由提交任务的线程直接执行该任务，从而限制新任务的提交速度。代价是任务提交线程可能需要执行耗时的导入操作，导致 HTTP 请求响应变慢。
- **`@Primary`**：知识库文档摄入流水线（第 22 期）同样属于离线批处理任务，也复用了这个线程池。复用线程池可以控制异步任务的线程总量，但也意味着 Excel 导入与知识库文档摄入会竞争线程资源。当两类任务同时大量提交时，可能出现相互排队的情况。

任务提交入口是 `FileTaskService.submitImport`（`FileTaskService.java:70-76`）：先调用 `taskStore.create(...)` 插入一条 `PENDING` 状态的任务记录，再通过 `fileTaskExecutor.execute(...)`（`FileTaskService.java:74`）将 `runImport` 提交到线程池，接口随即返回任务 ID。

在多实例部署或任务被重复触发时，需要保证同一个任务只会被一个线程执行。项目通过 `FileTaskMapper.java:10` 中的一条带条件的 UPDATE 语句完成任务认领：

```java
@Update("update file_task set status = 'RUNNING', start_time = current_timestamp, update_time = current_timestamp " +
        "where id = #{id} and status = 'PENDING'")
int claimRunning(@Param("id") Long id);
```

`WHERE` 条件中包含 `status = 'PENDING'`，因此只有第一次执行时才能成功修改任务状态。执行引擎在正式处理文件之前先调用这条 SQL，返回 1 表示认领成功，可以继续执行；返回 0 则说明任务已被其他线程认领，或者已经不再处于待执行状态，当前线程直接退出：

```java
// FileTaskEngine.java:70
if (!taskStore.claimRunning(taskId)) {
    return;
}
```

这里没有引入分布式锁。UPDATE 语句在 InnoDB 的行锁机制下原子执行，同一条任务记录只有一个并发事务能够将 `PENDING` 更新为 `RUNNING`。

这种方式的能力边界也比较明确：任务认领依赖同一个数据库实例，认领成功后如果进程崩溃，任务状态会停留在 `RUNNING`，不会自动回收或重新派发。本期暂未实现超时恢复机制。

![文件任务状态机](https://cdn.jsdelivr.net/gh/quuuuj/img@master/hrm/note/20/03-engine-state.png)

## ImportProcessor 与批次回调

导入流程中，引擎负责文件读取、进度更新和异常处理，业务模块则负责数据校验与入库。为了分离文件处理流程与业务数据处理逻辑，项目定义了 `ImportProcessor<T>` 接口，见 `ImportProcessor.java:16`：

```java
public interface ImportProcessor<T> {

    Class<T> getRowClass();

    void processBatch(List<T> rows, Long taskId, Consumer<FileTaskError> errorCollector);
}
```

`getRowClass()`（`ImportProcessor.java:21`）用于告诉引擎当前处理器对应的 DTO 类型，EasyExcel 根据该类型完成 `@ExcelProperty` 字段映射。

`processBatch`（`ImportProcessor.java:32`）是唯一的业务处理入口。接口只提供批次回调，没有额外拆分逐行处理的 `processRow` 方法，主要考虑了以下因素：

- **候选方案**：采用逐行回调，由引擎每读取一行就调用一次 `processRow(T row)`，业务侧只需要编写单行校验逻辑，实现比较直观。
- **否决理由**：逐行回调容易导致逐行查库。以考勤导入为例，校验一行数据需要确认员工是否存在、部门是否存在，以及当天是否已有考勤记录。如果每行都执行三次数据库查询，一万行数据就可能产生三万次数据库往返，导入耗时也会明显增加。此外，每个业务模块都需要重复编写关联数据查询逻辑。
- **保留的代价**：业务处理器需要自行维护批次内的集合与映射，以便批量查询关联数据。下面是 `AttendanceImportProcessor.java:70-95` 中的实现，为了减少数据库往返，需要先提取工号、部门和日期集合，再进行批量查询：

```java
Set<Integer> staffIds = rows.stream()
        .map(AttendanceImportRow::getStaffId)
        .filter(item -> item != null)
        .collect(Collectors.toSet());
Map<Integer, Staff> staffMap = staffIds.isEmpty()
        ? new HashMap<>()
        : staffMapper.selectBatchIds(staffIds).stream()
        .collect(Collectors.toMap(Staff::getId, item -> item));

Set<Integer> deptIds = staffMap.values().stream()
        .map(Staff::getDeptId)
        .filter(item -> item != null)
        .collect(Collectors.toSet());
Map<Integer, Dept> deptMap = deptIds.isEmpty()
        ? new HashMap<>()
        : deptMapper.selectBatchIds(deptIds).stream()
        .collect(Collectors.toMap(Dept::getId, item -> item));

Set<Date> attendanceDates = rows.stream()
        .map(AttendanceImportRow::getAttendanceDate)
        .filter(item -> item != null)
        .map(this::toSqlDate)
        .collect(Collectors.toCollection(HashSet::new));

Map<String, Attendance> existingMap = new HashMap<>();
if (!staffIds.isEmpty() && !attendanceDates.isEmpty()) {
    existingMap = attendanceMapper.queryByStaffIdsAndDates(staffIds, attendanceDates).stream()
            .collect(Collectors.toMap(this::buildAttendanceKey, item -> item, (left, right) -> left));
}
```

这一批数据先批量查询员工信息，再根据员工所属部门查询部门信息，最后查询本批次涉及的已有考勤记录。整个批次只需要执行三次主要查询，后续逐行处理则通过内存中的 Map 完成关联数据查找和业务判断。

数据入库放在 `TransactionTemplate` 中执行（`AttendanceImportProcessor.java:141-143`）：

```java
if (!saveList.isEmpty()) {
    transactionTemplate.executeWithoutResult(status -> saveOrUpdate(saveList));
}
```

`saveOrUpdate` 不再逐行执行 `INSERT` 或 `UPDATE`，而是利用唯一索引 `uk_attendance_staff_date` 实现批量 Upsert（`AttendanceImportProcessor.java:149-154`）：

```java
private void saveOrUpdate(List<Attendance> attendances) {
    for (int from = 0; from < attendances.size(); from += UPSERT_BATCH_SIZE) {
        int to = Math.min(from + UPSERT_BATCH_SIZE, attendances.size());
        attendanceMapper.upsertBatch(attendances.subList(from, to));
    }
}
```

对应的 SQL 在 `AttendanceMapper.java:62-77` 中，通过一条 `INSERT ... ON DUPLICATE KEY UPDATE` 最多写入 500 行数据。发生唯一键冲突时，会覆盖四个打卡时间和考勤状态，并将逻辑删除的记录恢复为未删除状态。

这里的 `UPSERT_BATCH_SIZE` 固定为 500，与引擎的读取批次大小是两个独立的配置。`processBatch` 属于 SPI 接口，不能假设调用方永远传入 500 行数据（`AttendanceImportProcessor.java:42-47`）。

考勤处理器本身是一个 `@Component`，直接实现 `ImportProcessor<AttendanceImportRow>`（`AttendanceImportProcessor.java:40`）。`AttendanceService` 注入该处理器，并在 `createImportTask` 中将其直接传给 `submitImport`（`AttendanceService.java:65`、`AttendanceService.java:214-219`），不再额外包装一层内部 Handler。

目前项目中接入该 SPI 的业务模块有三个：

| 模块 | 处理器 | 底层实现 |
| --- | --- | --- |
| 考勤 | `AttendanceImportProcessor`（`AttendanceImportProcessor.java:40`） | `@Component` 直接实现；批次内预加载员工、部门和已有考勤，逐行判断迟到、早退、旷工，最后通过 `upsertBatch` 幂等写入 |
| 加班 | `OvertimeImportProcessor`（`StaffOvertimeService.java:286`） | 批次内按“部门 + 类型”缓存加班配置，按员工缓存最近一月薪资，逐行调用 `OvertimeUtil.calculate`，再按员工和日期保存 |
| 薪资 | `SalaryImportProcessor`（`SalaryService.java:260`） | `static final` 内部类，构造时传入 `SalaryService`，逐行调用 `setSalary`（`SalaryService.java:297`），日薪和时薪由 `applyDerivedSalary`（`SalaryService.java:231-234`）根据基础工资折算 |

## 流式读取与单批结算

文件读取逻辑直接实现在引擎内部。通过 `EasyExcel.read` 指定 `processor.getRowClass()`，注册一个 `AnalysisEventListener`，每攒满 `IMPORT_BATCH_SIZE`（500 行）就调用一次业务处理器，文件读取结束后再处理剩余数据。主流程见 `FileTaskEngine.java:69`：

```java
public <T> void runImport(Long taskId, ImportProcessor<T> processor) {
    if (!taskStore.claimRunning(taskId)) {
        return;
    }
    FileTask task = taskStore.getById(taskId);
    if (task == null) {
        return;
    }
    File sourceFile = null;
    try {
        sourceFile = artifactStore.resolveSource(task.getSourceFilePath());
        List<T> rows = new ArrayList<>(IMPORT_BATCH_SIZE);
        EasyExcel.read(sourceFile, processor.getRowClass(), new AnalysisEventListener<T>() {
            @Override
            public void invoke(T data, AnalysisContext context) {
                if (data instanceof ImportRow row) {
                    // EasyExcel 行下标从 0 开始，Excel 行号从 1 开始
                    row.setRowNum(context.readRowHolder().getRowIndex() + 1);
                }
                rows.add(data);
                if (rows.size() >= IMPORT_BATCH_SIZE) {
                    processBatch(new ArrayList<>(rows), taskId, processor);
                    rows.clear();
                }
            }

            @Override
            public void doAfterAllAnalysed(AnalysisContext context) {
                if (!rows.isEmpty()) {
                    processBatch(new ArrayList<>(rows), taskId, processor);
                    rows.clear();
                }
            }
        }).headRowNumber(HEAD_ROW_NUMBER).sheet().doRead();

        // 省略 …… 回填 total_count、按 fail_count 分流终态、生成错误文件
    } catch (Exception e) {
        taskStore.fail(taskId, e);
    } finally {
        deleteTemporaryFile(sourceFile);
        // 所有终态都清理源文件，避免敏感数据长期驻留
        try {
            taskStore.deleteSourceFile(taskId);
        } catch (Exception e) {
            log.warn("Failed to delete source file: taskId={}", taskId, e);
        }
        fileTaskNotifier.onTaskTerminal(taskId);
    }
}
```

`HEAD_ROW_NUMBER` 设置为 2（`FileTaskEngine.java:46`），表示 Excel 第 1 行是标题，第 2 行是表头，数据从第 3 行开始。

每次调用处理器时，引擎都会通过 `new ArrayList<>(rows)` 创建一个新的列表副本。这样，处理器可以修改自己的列表，而不会影响引擎维护的读取缓冲区。代价是每批需要额外复制最多 500 个元素，这部分开销相对较小。

该方法没有添加 `@Transactional`，这是有意的设计。每个批次独立提交事务，前面的批次成功入库后，即使后续批次执行失败，也不会回滚已经提交的数据。失败的任务会在 `file_task` 中留下 `FAILED` 状态和对应的 `fail_reason`。

如果将整个导入过程放在一个大事务中，随着文件规模增大，事务持续时间、锁持有时间和相关资源开销都会增加。

这种设计也有代价：整个文件的导入结果不是原子的。发生异常后，之前成功提交的批次仍然保留在数据库中，重试前需要明确哪些数据已经入库。本期暂未实现重复数据识别或断点续导。

单批处理逻辑见 `FileTaskEngine.java:129`：

```java
private <T> void processBatch(List<T> rows, Long taskId, ImportProcessor<T> processor) {
    List<FileTaskError> errors = new ArrayList<>();
    processor.processBatch(rows, taskId, errors::add);
    if (!errors.isEmpty()) {
        fileTaskErrorService.saveBatch(errors, DB_BATCH_SIZE);
    }
    taskStore.increaseProgress(taskId, 0, rows.size(),
            rows.size() - errors.size(), errors.size());
}
```

业务处理器通过 `errorCollector` 上报本批次的失败行，引擎每 200 条（`DB_BATCH_SIZE`）批量保存一次错误记录。

这里的成功数量采用简单的计算方式：已读取行数减去处理器上报的错误行数。只要处理器没有上报错误，对应的数据行就会被计入成功数量。这个统计口径后面会涉及一个实际存在的边界问题。

`increaseProgress` 的第一个参数 `total` 传入的是 0，因此文件处理过程中，`total_count` 一直保持不变，直到文件读取结束后，`runImport` 才根据 `processed_count` 回填总行数（`FileTaskEngine.java:104-108`）。这次回填本身不会推送事件，前端是在下一次终态推送时看到 `total_count` 的变化。

进度更新没有采用先读取、修改再整行写回的方式，而是通过 `FileTaskMapper.java:14` 中的原子增量 SQL 完成：

```java
@Update("update file_task set total_count = total_count + #{total}, processed_count = processed_count + #{processed}, " +
        "success_count = success_count + #{success}, fail_count = fail_count + #{fail}, update_time = current_timestamp " +
        "where id = #{id}")
int increaseProgress(@Param("id") Long id, @Param("total") Integer total, @Param("processed") Integer processed,
                     @Param("success") Integer success, @Param("fail") Integer fail);
```

每次更新任务状态或进度后，`FileTaskStore.java:113` 中的 `pushTaskEvent` 都会读取最新的任务记录，并通过 SSE 推送给任务提交人：

```java
private void pushTaskEvent(Long id) {
    FileTask task = getById(id);
    if (task != null && task.getOperatorId() != null) {
        sseService.emit(task.getOperatorId(), "task-update", task);
    }
}
```

前端收到 `task-update` 事件后，就会刷新任务进度和状态，不需要额外轮询。

整个异步导入流程可以分成两个阶段。

**异步导入前半段：提交流程 → 线程池执行 → CAS 抢占 → 流式读取与批次处理**

![异步导入前半段](https://cdn.jsdelivr.net/gh/quuuuj/img@master/hrm/note/20/04-import-flow-a.png)

后半段负责读取结束后的统计结算、错误文件生成和资源清理。

**异步导入后半段：回填总量 → 按失败数分流 → 生成错误文件 → 清理源文件 → 推送终态通知**

![异步导入后半段](https://cdn.jsdelivr.net/gh/quuuuj/img@master/hrm/note/20/05-import-flow-b.png)

## 错行收集与错误文件导出

一张月度考勤表可能只有少数几行存在问题，例如新入职员工尚未建立档案。如果因为少量错误就要求整张表重新导入，不仅增加操作成本，也会影响正常的数据处理。

因此，引擎采用容错处理方式：校验通过的数据正常入库，校验失败的数据则通过 `errorCollector` 收集。读取结束后，如果 `failCount > 0`，任务就会被标记为 `PARTIAL_SUCCESS`，同时调用 `generateErrorFile` 生成错误文件。

实现见 `FileTaskEngine.java:203`：

```java
private void generateErrorFile(Long taskId) {
    File errorFile = artifactStore.createTaskFile("task-error", "import-errors.xlsx");
    ExcelWriter excelWriter = EasyExcel.write(errorFile, FileTaskErrorExportRow.class).build();
    try {
        WriteSheet writeSheet = EasyExcel.writerSheet("errors").build();
        long lastId = 0;
        while (true) {
            QueryWrapper<FileTaskError> queryWrapper = new QueryWrapper<>();
            queryWrapper.eq("task_id", taskId).gt("id", lastId)
                    .orderByAsc("id").last("limit " + ERROR_EXPORT_PAGE_SIZE);
            List<FileTaskError> errors = fileTaskErrorService.list(queryWrapper);
            if (errors.isEmpty()) {
                break;
            }
            List<FileTaskErrorExportRow> rows = errors.stream()
                    .map(error -> new FileTaskErrorExportRow()
                            .setRowNum(error.getRowNum())
                            .setRawData(error.getRawData())
                            .setErrorMessage(error.getErrorMessage()))
                    .collect(Collectors.toList());
            excelWriter.write(rows, writeSheet);
            lastId = errors.get(errors.size() - 1).getId();
        }
    } finally {
        excelWriter.finish();
    }
    String key = artifactStore.upload(errorFile, "task-error");
    taskStore.setErrorFile(taskId, key);
}
```

分页查询采用主键游标 `gt("id", lastId)`，而不是 `offset`，每页读取 1000 条记录（`ERROR_EXPORT_PAGE_SIZE`）。

随着偏移量增大，`offset` 分页需要扫描并跳过越来越多的记录；主键游标则可以从上次读取的位置继续查询，避免这一额外开销。同时，内存中只保留当前页的数据，不需要一次性加载全部错误记录。

`excelWriter` 在 `finally` 中调用 `finish()`，确保写入缓冲区得到处理，即使发生异常也能执行收尾操作。

导出模型 `FileTaskErrorExportRow.java:9` 包含三列：`行号`（`rowNum`）、`原始数据`（`rawData`）和 `错误原因`（`errorMessage`）。

错误文件生成后会上传到 MinIO 的 `task-error/` 目录，并将对象键写回 `file_task.error_file_path`（`FileTaskStore.java:101`）。前端根据这个字段判断是否显示“下载错误文件”入口。

这里还有一个需要明确的边界：`PARTIAL_SUCCESS` 的判定只看 `failCount > 0`，而 `failCount` 来自处理器主动上报的错误数量。

如果处理器遇到不符合业务预期的数据行，既没有调用 `errorCollector`，也没有抛出异常，而是直接通过 `continue` 跳过，那么这些行仍然会被计入 `successCount`。最终任务可能被标记为 `SUCCESS`，但实际上并没有产生对应的入库操作。

考勤导入中存在两处这样的情况：

- 周末日期直接跳过（`AttendanceImportProcessor.java:121-123`）。这是正常的业务过滤，非工作日不产生考勤记录。
- 已有考勤记录的状态为请假或调休时，保留原记录并跳过导入数据（`AttendanceImportProcessor.java:124-128`）。这是为了保证人工标记优先于导入数据。

这两种情况在业务上都有合理性，但在任务统计中都会被计为成功。

加班导入原先对缺失上下班时间的行也采用静默跳过，现在已经改为主动上报错误（`StaffOvertimeService.java:313-317`），目前只剩考勤模块存在这类统计口径上的问题。

## 终态通知

任务进入终态后，引擎会在 `finally` 中调用 `FileTaskNotifier.onTaskTerminal(taskId)`。实现见 `FileTaskNotifier.java:44`：

```java
public void onTaskTerminal(Long taskId) {
    try {
        FileTask task = fileTaskMapper.selectById(taskId);
        if (task == null || task.getOperatorId() == null || !isTerminal(task.getStatus())) {
            return;
        }

        NotificationMessage message = buildMessage(task);
        if (message != null) {
            notificationService.sendIfAbsent(message);
        }
    } catch (Exception e) {
        log.warn("Failed to notify file task terminal state: taskId={}", taskId, e);
    }
}
```

通知内容根据任务状态分为三类：

- `SUCCESS`：成功类通知，正文为“共 X 条，全部导入成功”。
- `PARTIAL_SUCCESS`：警告类通知，正文为“成功 X 条，失败 Y 条，可在任务列表下载错误文件”。
- `FAILED`：错误类通知，正文会摘取任务的 `fail_reason`（`FileTaskNotifier.java:70-83`）。

通知幂等性依赖业务键，而不是额外增加字段。构造消息时，固定设置 `bizType=FILE_TASK`、`bizId=taskId`（`FileTaskNotifier.java:95-99`）。

`sendIfAbsent` 会先在 `sys_notification` 表中查询是否存在同一员工、相同 `bizType`、相同 `bizId` 和相同通知类型的记录。如果已经存在，就不再重复插入。因此，即使 `finally` 被重复触发，也只会保留一条对应通知。

通知写入数据库后，再通过 SSE 推送给前端。如果通知发送失败，只记录 `warn` 日志，不影响任务本身的执行状态。

## 效果验证

本期通过手工构造三个小 Excel 文件和一个 798 行的大 Excel 文件，在本地实际提交异步任务，验证任务认领、批次处理、错误收集、进度推送和错误文件生成等功能。

中间件通过 `docker compose` 在本机启动。登录系统后，先调用第 19 期实现的分片上传接口，将文件上传并合并为 MinIO 对象，再调用对应业务模块的导入任务接口，创建异步任务：

```bash
POST /file-upload/init                        # scope=IMPORT，返回 uploadId
POST /file-upload/chunks?uploadId=&chunkIndex= # 逐片上传
POST /attendance/import/task?uploadId=         # 也可是 /staff-overtime/import/task 或 /salary/import/task
```

`scope=IMPORT` 不启用秒传，合并后的对象只用于创建业务导入任务。同样通过 `/file-upload` 上传的文件中心文档使用 `scope=DOCS`，命中本人同 hash 的文档时则直接秒传。

### 1. 考勤导入：混合错行、SSE 推进与错误文件

测试文件第 1 行是标题“员工考勤记录表”，第 2 行是表头（员工 id、四个上下班时间、考勤日期），下面包含 5 行数据。

其中两行故意设置错误：Excel 第 6 行的 `staffId` 填写了不存在的 99999，第 7 行的 `staffId` 为空；其余 3 行数据均合法，日期为 2026-12-01，三个员工各一行。

```csv
员工考勤记录表
员工id,上午上班时间,上午下班时间,下午上班时间,下午下班时间,考勤日期
1,09:05,12:00,13:00,18:00,2026-12-01
2,06:00,12:00,13:30,17:30,2026-12-01
3,06:00,11:00,14:00,17:30,2026-12-01
99999,06:00,12:00,13:30,17:30,2026-12-01
,06:00,12:00,13:30,17:30,2026-12-01
```

使用 `curl -N` 连接 `/notification/subscribe`，然后完成文件上传和任务创建。任务 ID 为 27，SSE 通道依次收到以下事件：

- `event:connected`：SSE 长连接建立成功。
- `event:task-update` × 3：
  - 第一次推送：`status=PENDING`，任务创建成功。
  - 第二次推送：`status=RUNNING`，`startTime` 已写入。
  - 第三次推送：状态仍为 `RUNNING`，但 `processedCount=5 / successCount=3 / failCount=2`，说明 5 行数据已经处理完成。

  由于文件只有 5 行，没有达到 `IMPORT_BATCH_SIZE=500`，因此只触发了一次批次回调，进度也只更新了一次。这三次推送中的 `totalCount` 都是 0。
- `event:task-update`（终态）：`status=PARTIAL_SUCCESS`，`totalCount` 回填为 5，`errorFilePath` 指向 `task-error/f60b193317d643a9857f5ad6712d80f4.xlsx`，`finishTime` 已写入。
- `event:notification`：收到一条错误行通知：

```json
{
  "type": "FILE_TASK_PARTIAL_SUCCESS",
  "category": "WARNING",
  "title": "导入部分成功",
  "body": "attendance_import.xlsx 成功 3 条，失败 2 条，可在任务列表下载错误文件"
}
```

![考勤导入任务卡片](https://cdn.jsdelivr.net/gh/quuuuj/img@master/hrm/note/20/02-attendance-task-card.png)

SSE 推送中还发现一处时间不一致：`createTime`、`startTime` 都是 `10:49:09`，而同一帧中的 `finishTime` 却是 `18:49:12`，相差 8 小时。

原因在于，这些时间字段分别由 MySQL 和 JVM 生成。`claimRunning` 中的 `start_time` 以及列的 `current_timestamp` 默认值由 MySQL 写入，本地 Compose 启动的 MySQL 容器使用 UTC 时区；`finish()` 写入 `finish_time` 时使用的是 Java 侧的 `Timestamp.valueOf(LocalDateTime.now())`（`FileTaskStore.java:73-79`），而 JVM 时区为 `+08:00`。

本期没有统一这两处时间的生成来源。生产环境需要确保数据库容器和 JVM 使用一致的时区，避免出现类似的时间偏差。

数据库中的结果与 SSE 推送一致：

- `file_task` 中的 `total / processed / success / fail` 分别为 `5 / 5 / 3 / 2`。
- `file_task_error` 中有两条记录，`row_num` 分别为 6 和 7，`error_message` 依次为“员工不存在”和“员工id不能为空”。考勤处理器保存的是摘要文本，`raw_data` 分别为 `staffId=99999, attendanceDate=2026-12-01` 和 `staffId=null, attendanceDate=2026-12-01`。行号能够准确对应原始 Excel 行，是引擎统一回填 `rowNum` 的直接结果。
- 查询 `att_attendance`，可以看到 2026-12-01 新增了 3 条合法数据：
  - 员工 1 的打卡时间为 `09:05 / 12:00 / 13:00 / 18:00`，相对于所在部门 06:00 的上班时间较晚，因此判定为 `LATE`。
  - 员工 2 的四个打卡时间与部门规定的 `06:00 / 12:00 / 13:30 / 17:30` 完全一致，因此状态为 `NORMAL`。
  - 员工 3 所在部门的上下班时间为 `06:00 / 11:00 / 14:00 / 17:30`，四个打卡时间也与规定时间一致，因此状态为 `NORMAL`。

  随后任务 30 导入的 798 行数据覆盖了同一批日期。现在数据库中 2026-12-01 的 38 条记录都来自任务 30，员工 1 至 3 的打卡时间也更新为 798 行文件中的值。这验证了 `ON DUPLICATE KEY UPDATE` 的覆盖语义。
- 使用 `mc stat` 检查，源对象已经不存在，但 `file_task.source_file_path` 仍然保留原来的对象键。这是因为 `deleteSourceFile` 只删除 MinIO 对象，不会回填或清空数据库字段（`FileTaskStore.java:105-111`）。

通过 `GET /file-task/27/download?fileType=ERROR` 下载错误文件 `import-errors.xlsx`，工作表名称为 `errors`，三列表头分别为“行号 / 原始数据 / 错误原因”，与 `FileTaskErrorExportRow` 中的注解一致，两条错误记录的行号分别为 6 和 7。

### 2. 加班导入：批次内缓存引用数据

加班表的必填项比考勤更多，四个上下班时间中任意一个为空都需要报错。

测试文件包含 4 行数据，其中 3 行合法，另有 1 行的 `staffId` 设置为不存在的 99999。

```csv
员工加班记录表
员工id,上午上班时间,上午下班时间,下午上班时间,下午下班时间,加班日期
1,09:00,12:00,13:00,21:12,2026-12-05
2,09:00,12:00,13:00,18:30,2026-12-05
3,09:00,12:00,13:00,23:00,2026-12-06
99999,09:00,12:00,13:00,18:00,2026-12-05
```

任务 28 最终状态为 `PARTIAL_SUCCESS`，总行数、已处理行数、成功行数和失败行数分别为 4、4、3、1。

`file_task_error` 中有一条“员工不存在”的错误记录，`row_num=6`，`raw_data` 保存的是完整的行 JSON。`att_staff_overtime` 中则新增了 3 条记录：

- 员工 1、员工 2 的加班日期都是 2026-12-05（周六），`type_num=2`，表示休息日加班。两人所在部门 12 的休息日配置允许调休（`is_time_off=1`），加班时长都超过 8 小时，因此 `status=2`，即判定为调休，`overtime_salary` 为空。
- 员工 3 的加班日期为 2026-12-06（周日），`type_num=2`。所在部门 13 的休息日配置不允许调休（`is_time_off=0`），因此 `status=1`，即计为加班，`overtime_salary=1888.116`。

这里可以看到批次内缓存的作用：加班配置按“部门 + 类型”查询一次即可（`StaffOvertimeService.java:334-337`），最近一月的薪资则按员工查询并缓存（`StaffOvertimeService.java:338-341`）。整批数据只在缓存未命中时才需要查询数据库。

随后将配置和薪资作为参数传给 `OvertimeUtil.calculate`（`StaffOvertimeService.java:342-347`）进行计算。计算规则本身是纯函数，可以与手工设置加班记录的入口共用。

![加班导入任务卡片](https://cdn.jsdelivr.net/gh/quuuuj/img@master/hrm/note/20/01-overtime-task-card.png)

### 3. 薪资导入：行级校验与派生字段

薪资导入只接收人工录入的字段。测试文件包含 4 行数据，其中 3 行故意设置错误：

- `month` 填写为 `2027-01`，而不是要求的 `202701`。
- 员工 ID 填写为不存在的 99999。
- 基础工资为空。

```csv
员工薪资导入表
员工id,月份,基础工资,生活补贴,奖金,备注
1,202701,12000,800,1500,薪资校验A
2,2027-01,9500,500,0,
99999,202701,10000,500,0,
3,202701,,500,0,
```

任务 29 最终状态为 `PARTIAL_SUCCESS`，总行数、已处理行数、成功行数和失败行数分别为 4、4、1、3。

`file_task_error` 中记录了三条错误，`row_num` 依次为 4、5、6，`error_message` 依次为“月份格式应为 yyyyMM”“员工不存在”“基础工资不能为空”。

`sal_salary` 中只新增了一条记录（id=64），具体数据如下：

- 员工：1
- 月份：`202701`
- 基础工资：`12000.000`
- 补贴：`800.000`
- 奖金：`1500.000`
- 备注：薪资校验A
- 日薪：`551.724`
- 时薪：`68.966`

![薪资导入任务卡片](https://cdn.jsdelivr.net/gh/quuuuj/img@master/hrm/note/20/06-salary-task-card.png)

日薪和时薪由 `applyDerivedSalary` 计算：日薪为基础工资除以 21.75，时薪为基础工资除以 174，结果保留三位小数并四舍五入。

```text
12000 / 21.75 = 551.7241...
12000 / 174 = 68.9655...
```

计算结果与数据库中的值一致。

扣款和总工资不参与导入，而是在查询时根据当月考勤和加班数据实时计算。

三条错误分别来自不同的校验环节：

- 月份格式错误：`@ExcelProperty` 将 `2027-01` 解析为字符串后，正则校验不通过。
- 员工不存在：关联员工的数据库查询未找到对应记录。
- 基础工资为空：基础工资字段为 `null`，未通过非空校验。

同一批次中的三类错误互不影响，合法数据仍然可以正常入库。这正是容错导入机制希望实现的效果。

### 4. 多批次导入：798 行与两次进度推送

前三份文件都只有 4 到 5 行，无法覆盖批次循环的完整过程。因此，第四份考勤文件专门构造了 38 名员工 × 21 个工作日的数据，日期范围为 2026-12-01 至 2026-12-29，共 798 行，全部合法。

```csv
员工考勤记录表
员工id,上午上班时间,上午下班时间,下午上班时间,下午下班时间,考勤日期
1,06:00,12:00,13:30,17:30,2026-12-01
1,06:00,12:00,13:30,17:30,2026-12-02
1,06:00,12:00,13:30,17:30,2026-12-03
1,06:00,12:00,13:30,17:30,2026-12-04
1,06:00,12:00,13:30,17:30,2026-12-07
...
```

前 21 行数据为员工 1 在 12 月全部工作日的数据（周末日期跳过），其余员工按相同格式依次排列。

任务 30 最终状态为 `SUCCESS`，总行数、已处理行数、成功行数和失败行数分别为 798、798、798 和 0。

在 SSE 推送中，任务处于 `RUNNING` 状态时收到了两次进度更新：

- 第一次：`processedCount=500`，第一批数据达到批次大小，触发处理。
- 第二次：`processedCount=798`，剩余 298 行作为尾批处理。

终态推送中，`totalCount` 最终回填为 798。

整个过程符合预期：

```text
798 = 500 + 298
```

两次 `increaseProgress` 分别累加处理数量，最终统计结果与文件中的数据行数一致。查询 `att_attendance`，2026-12-01 至 2026-12-29 之间也正好有 798 条记录。

任务 30 没有错误行，因此 `error_file_path` 为空，`FileTaskNotifier` 最终发送的是 `SUCCESS` 类通知。

### 5. 覆盖范围

四次导入基本覆盖了本期异步任务引擎的主要功能：

- **任务认领与状态机**：通过 SSE 事件可以观察到 `PENDING → RUNNING → PARTIAL_SUCCESS` 和 `PENDING → RUNNING → SUCCESS` 两条状态流转路径。`FAILED` 分支由历史任务 18 佐证：Excel 时间列被识别为数字，EasyExcel 转换失败，异常被 `catch` 捕获后将任务置为 `FAILED`，`fail_reason` 为 `Converter not found, convert NUMBER to java.sql.Timestamp`。
- **批次回调**：任务 27、28、29 都只有 4 到 5 行数据，只触发一次 `increaseProgress`，因此进度只更新一次。任务 30 则覆盖了多批次处理场景。
- **部分成功、错误文件与通知**：任务 27、28、29 的失败行被保存到 `file_task_error`，随后通过 `generateErrorFile` 导出为错误文件，再由 `FileTaskNotifier` 生成一条 `WARNING` 通知。
- **源文件清理**：四个任务的源对象都已经从 MinIO 删除，`source_file_path` 字段则保留了原来的对象键。

仍有两部分没有覆盖：

- 没有模拟多个线程并发提交同一个 `taskId`，因此 `claimRunning` 第二次返回 0 的分支尚未实际触发。
- `runExport` 本期没有单独完成端到端验证，相关导出任务由第 18 期的实现佐证。

## 小结

本期实现了通用的异步文件任务执行引擎，将文件导入从 HTTP 请求线程中分离出来，并通过批次回调接入考勤、加班和薪资三个业务模块。

主要实现包括：

- `fileTaskExecutor` 负责异步执行文件任务，`claimRunning` 通过带条件的 UPDATE 保证同一任务只会被成功认领一次。
- `ImportProcessor` 通过 `getRowClass` 和 `processBatch` 两个方法接入业务处理器。业务模块可以在批次内批量查询关联数据，减少逐行查询带来的数据库往返；行号由引擎统一维护，错误明细可以准确定位到原始 Excel 行。
- 文件读取逻辑直接实现在引擎内部，通过 EasyExcel 的监听回调按 500 行一批处理数据。读取过程不需要一次性加载整个文件，内存中只保留当前批次的数据。
- 考勤处理器通过 `INSERT ... ON DUPLICATE KEY UPDATE` 完成批量写入。同一唯一键的数据会被更新，逻辑删除的记录也会恢复为未删除状态。
- 错误处理形成了完整链路：错误行写入 `file_task_error`，任务进入 `PARTIAL_SUCCESS`，引擎通过游标分页生成 `import-errors.xlsx`，最后由通知模块推送任务结果。

实现过程中也留下了一些需要明确的边界：

- **批次之间独立提交**：前面的批次成功入库后，即使后续批次失败，也不会回滚已经提交的数据。因此，重试前需要明确哪些数据已经入库，本期暂未实现重复数据识别和断点续导。
- **成功数量的统计口径**：`successCount` 按照“读取行数减去处理器上报的错误行数”计算。考勤处理器对周末日期和已有请假、调休记录采用静默 `continue`，这些数据行会被计入成功数量，但不一定产生新的入库操作。
- **并发写入问题**：预加载已有考勤记录与 `upsertBatch` 写入之间存在时间窗口。如果多个任务并发修改同一员工同一天的考勤记录，后执行的写入可能覆盖先执行的结果。
- **任务异常恢复**：任务认领成功后，如果进程发生崩溃，任务会停留在 `RUNNING` 状态，目前没有自动回收和重新派发机制。
- **时间字段不一致**：本地 MySQL 容器与 JVM 时区不同，可能导致任务时间字段出现八小时偏差，生产环境需要统一时区配置。

## 下期预告

文件任务引擎解决的是结构化表格的异步导入问题。而员工手册、规章制度、技术规范等非结构化文档，需要另一套处理方式：检索增强生成（RAG）。

下一期进入 AI 阶段，先从知识库的数据建模开始：`kb_chunk` 为什么要将切片原文、文档名快照与向量保存在同一行？文档从上传到变得可检索，又需要经历哪些状态？

**GitHub**：[https://github.com/quuuuj/hrm](https://github.com/quuuuj/hrm)
