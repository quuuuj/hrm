package com.qiujie.leave.service;
import com.qiujie.leave.entity.Leave;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.qiujie.common.dto.Response;
import com.qiujie.common.dto.ResponseDTO;
import com.qiujie.security.ServiceException;
import com.qiujie.staff.entity.Staff;
import com.qiujie.leave.entity.Leave;
import com.qiujie.leave.entity.StaffLeave;
import com.qiujie.leave.enums.AuditStatusEnum;
import com.qiujie.leave.enums.LeaveEnum;
import com.qiujie.common.enums.BusinessStatusEnum;
import com.qiujie.leave.approval.LeaveNotifier;
import com.qiujie.leave.dto.StaffLeaveExportRow;
import com.qiujie.leave.mapper.LeaveMapper;
import com.qiujie.leave.mapper.StaffLeaveMapper;
import com.qiujie.overtime.service.StaffOvertimeService;
import com.qiujie.staff.mapper.StaffMapper;
import com.qiujie.util.EnumUtil;
import com.qiujie.util.EasyExcelUtil;
import com.qiujie.staff.service.SecurityUtil;
import com.qiujie.leave.vo.StaffLeaveVO;
import com.qiujie.util.DatetimeUtil;
import cn.hutool.core.date.DateUtil;
import org.flowable.common.engine.api.FlowableException;
import org.flowable.common.engine.api.FlowableOptimisticLockingException;
import org.flowable.common.engine.api.FlowableTaskAlreadyClaimedException;
import org.flowable.engine.RuntimeService;
import org.flowable.engine.TaskService;
import org.flowable.engine.runtime.ProcessInstance;
import org.flowable.task.api.Task;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.*;
import java.util.stream.Collectors;

/**
 * <p>
 * 服务类
 * </p>
 *
 * @author qiujie
 * @since 2022-04-05
 */
@Service
public class StaffLeaveService extends ServiceImpl<StaffLeaveMapper, StaffLeave> {

    private static final Logger log = LoggerFactory.getLogger(StaffLeaveService.class);

    /**
     * 请假审批台管理权限：查看他人记录、代他人撤销/删除时使用。
     * 本人操作自己的记录不走权限校验。
     */
    private static final String MANAGE_AUTHORITY = "performance:leave:list";

    /**
     * 请假审批操作权限：拾取、归还、批准、驳回共用。
     * <p>
     * 拾取会把任务认领到本人名下，若拾取与审批分属不同权限码，
     * 只开通拾取的账号会长期占住任务却无法处理，单据就此卡住。
     * 因此四个动作合并为一个权限码，保证能拾取的人一定能审批。
     * </p>
     */
    private static final String AUDIT_AUTHORITY = "performance:leave:audit";

    @Autowired
    private StaffLeaveMapper staffLeaveMapper;

    @Autowired
    private LeaveMapper leaveMapper;

    @Autowired
    private StaffMapper staffMapper;

    @Autowired
    private StaffOvertimeService staffOvertimeService;

    @Autowired
    private RuntimeService runtimeService;

    @Autowired
    private TaskService taskService;

    @Autowired
    private SecurityUtil securityUtil;

    @Autowired
    private LeaveNotifier leaveNotifier;

    @Autowired
    private DatetimeUtil datetimeUtil;

    /**
     * 获取当前登录用户的工号
     *
     * @return 工号，如果未登录或用户不存在则返回 null
     */
    private String getCurrentStaffCode() {
        Integer currentStaffId = securityUtil.getCurrentOperatorId();
        if (currentStaffId == null) {
            return null;
        }
        Staff currentStaff = this.staffMapper.selectById(currentStaffId);
        return currentStaff != null ? currentStaff.getCode() : null;
    }

    /**
     * 复核部门假期额度与调休余额（与前端 checkDays 保持同口径）
     *
     * @param staff      请假发起人
     * @param staffLeave 请假信息
     * @return 校验不通过的错误信息，通过则返回 null
     */
    private String checkQuota(Staff staff, StaffLeave staffLeave) {
        if (staffLeave.getTypeNum() == null || staffLeave.getDays() == null || staffLeave.getStartDate() == null) {
            return "请假类型、天数与起始日期不能为空！";
        }
        if (staffLeave.getDays() < 1) {
            return "请假天数必须大于0！";
        }

        // 部门额度校验
        Leave leave = this.leaveMapper.selectOne(new QueryWrapper<Leave>()
                .eq("dept_id", staff.getDeptId())
                .eq("type_num", staffLeave.getTypeNum()));
        if (leave == null) {
            return "所在部门未配置该假期类型的额度！";
        }
        if (Integer.valueOf(0).equals(leave.getStatus())) {
            return "该假期类型已停用！";
        }
        if (staffLeave.getDays() > leave.getDays()) {
            return "部门规定，" + leave.getTypeNum().getMessage() + "休假天数不超过" + leave.getDays() + "天!";
        }

        // 调休余额校验：按工作日折算（补班日/非周末且非节假日），与前端 checkDays 及审批侧考勤写入同口径
        if (staffLeave.getTypeNum() == LeaveEnum.TIME_OFF) {
            int required = 0;
            for (int i = 0; i < staffLeave.getDays(); i++) {
                if (datetimeUtil.isWorkday(DateUtil.offsetDay(staffLeave.getStartDate(), i).toSqlDate())) {
                    required++;
                }
            }
            long balance = this.staffOvertimeService.countTimeOffDays(staff.getId());
            if (required > balance) {
                return "所需调休天数为" + required + "，而你仅仅只有" + balance + "天的调休余额！";
            }
        }
        return null;
    }

    public ResponseDTO add(StaffLeave staffLeave) {
        if (save(staffLeave)) {
            return Response.success();
        }
        return Response.error();
    }

    /**
     * 判断当前登录人能否操作指定员工的请假记录。
     * <p>
     * 请假记录属于个人信息，撤销、删除、查看详情等操作不单独设权限码：
     * 本人可直接操作；操作他人记录才要求持有请假模块的管理权限。
     * </p>
     *
     * @param ownerStaffId 记录所属员工 id
     * @return 本人或具备管理权限时返回 true
     */
    private boolean canOperate(Integer ownerStaffId) {
        Integer currentStaffId = this.securityUtil.getCurrentOperatorId();
        if (currentStaffId == null) {
            return false;
        }
        if (currentStaffId.equals(ownerStaffId)) {
            return true;
        }
        return this.securityUtil.hasAuthority(MANAGE_AUTHORITY);
    }

    public ResponseDTO delete(Integer id) {
        StaffLeave persisted = getById(id);
        if (persisted == null) {
            return Response.error("请假记录不存在");
        }
        if (!canOperate(persisted.getStaffId())) {
            return Response.error(BusinessStatusEnum.FORBIDDEN);
        }
        if (removeById(id)) {
            return Response.success();
        }
        return Response.error();
    }


    /**
     * 批量删除请假记录。
     * 逐条校验归属：本人记录可直接删，他人记录需具备管理权限。
     *
     * @param ids 请假记录 id 列表
     * @return 操作结果
     */
    @Transactional
    public ResponseDTO deleteBatch(List<Integer> ids) {
        if (ids == null || ids.isEmpty()) {
            return Response.error("请选择要删除的记录");
        }
        List<StaffLeave> records = listByIds(ids);
        if (records.size() != ids.size()) {
            return Response.error("请假记录不存在");
        }
        for (StaffLeave record : records) {
            if (!canOperate(record.getStaffId())) {
                return Response.error(BusinessStatusEnum.FORBIDDEN);
            }
        }
        if (removeBatchByIds(ids)) {
            return Response.success();
        }
        return Response.error();
    }

    /**
     * @param staffLeave
     * @return
     */
    public ResponseDTO edit(StaffLeave staffLeave) {
        if (updateById(staffLeave)) {
            return Response.success();
        }
        return Response.error();
    }


    public ResponseDTO query(Integer id) {
        StaffLeave staffLeave = getById(id);
        if (staffLeave == null) {
            return Response.error();
        }
        if (!canOperate(staffLeave.getStaffId())) {
            return Response.error(BusinessStatusEnum.FORBIDDEN);
        }
        return Response.success(staffLeave);
    }


    public ResponseDTO list(Integer current, Integer size, String name, Integer deptId, String code) {
        IPage<StaffLeaveVO> config = new Page<>(current, size);
        // 查询当前用户的组任务以及个人任务
        List<Task> taskList = this.taskService.createTaskQuery().processDefinitionKey("leave").taskCandidateOrAssigned(code).list();
        List<Integer> ids = new ArrayList<>();
        for (Task task : taskList) {
            if (task != null) {
                ProcessInstance instance = this.runtimeService.createProcessInstanceQuery().processInstanceId(task.getProcessInstanceId()).singleResult();
                ids.add(Integer.valueOf(instance.getBusinessKey()));
            }
        }
        IPage<StaffLeaveVO> page = this.staffLeaveMapper.listStaffLeaveVO(config, name, deptId, ids);
        List<StaffLeaveVO> staffLeaveVOList = page.getRecords();
        List<HashMap<String, Object>> list = new ArrayList<>();
        for (StaffLeaveVO staffLeaveVO : staffLeaveVOList) {
            HashMap<String, Object> map = new HashMap<>();
            map.put("staffLeave", staffLeaveVO);
            map.put("tagType", staffLeaveVO.getStatus().getTagType());
            map.put("approve", AuditStatusEnum.APPROVE);
            map.put("reject", AuditStatusEnum.REJECT);
            map.put("unaudited", AuditStatusEnum.UNAUDITED);
            map.put("auditing", AuditStatusEnum.AUDITING);
            list.add(map);
        }
        // 将响应数据填充到map中
        Map map = new HashMap();
        map.put("pages", page.getPages());
        map.put("total", page.getTotal());
        map.put("list", list);
        return Response.success(map);
    }

    /**
     * 数据导出。
     *
     * <p>导出全部请假记录，不按审批台的流程任务过滤——审批台只展示待处理与审核中的单据，
     * 归档则需要包含已通过、已驳回、已撤销的记录。列定义为
     * {@link StaffLeaveExportRow}，不含内部 id 与工号。</p>
     *
     * @param response HTTP 响应
     * @param filename 文件名（不含扩展名）
     */
    public void export(HttpServletResponse response, String filename) throws IOException {
        List<StaffLeaveVO> records = this.staffLeaveMapper.listAllStaffLeaveVO();
        List<StaffLeaveExportRow> rows = new ArrayList<>();
        for (StaffLeaveVO record : records) {
            StaffLeaveExportRow row = new StaffLeaveExportRow();
            row.setName(record.getName());
            row.setDeptName(record.getDeptName());
            row.setPhone(record.getPhone());
            row.setCreateTime(record.getCreateTime() == null
                    ? null
                    : DateUtil.format(record.getCreateTime(), "yyyy-MM-dd HH:mm:ss"));
            row.setTypeNum(record.getTypeNum());
            row.setStartDate(record.getStartDate());
            row.setDays(record.getDays());
            row.setStatus(record.getStatus());
            row.setAuditRemark(record.getAuditRemark());
            row.setRemark(record.getRemark());
            rows.add(row);
        }
        EasyExcelUtil.write(response, rows, filename, StaffLeaveExportRow.class);
    }

    public ResponseDTO queryByStaffId(Integer current, Integer size, Integer id) {
        IPage<StaffLeave> config = new Page<>(current, size);
        IPage<StaffLeave> page = this.staffLeaveMapper.listStaffLeaveByStaffId(config, id);
        List<StaffLeave> records = page.getRecords();
        List<HashMap<String, Object>> list = new ArrayList<>();
        for (StaffLeave staffLeave : records) {
            HashMap<String, Object> map = new HashMap<>();
            map.put("staffLeave", staffLeave);
            map.put("tagType", staffLeave.getStatus().getTagType());
            map.put("unaudited", AuditStatusEnum.UNAUDITED);
            map.put("approve", AuditStatusEnum.APPROVE);
            map.put("reject", AuditStatusEnum.REJECT);
            map.put("cancel", AuditStatusEnum.CANCEL);
            list.add(map);
        }
        // 将响应数据填充到map中
        Map map = new HashMap();
        map.put("pages", page.getPages());
        map.put("total", page.getTotal());
        map.put("list", list);
        return Response.success(map);
    }

    public ResponseDTO queryAll() {
        List<Map<String, Object>> enumList = EnumUtil.getEnumList(AuditStatusEnum.class);
        for (Map<String, Object> map : enumList) {
            for (AuditStatusEnum auditStatusEnum : AuditStatusEnum.values()) {
                if (map.get("code") == auditStatusEnum.getCode()) {
                    map.put("tagType", auditStatusEnum.getTagType());
                }
            }
        }
        return Response.success(enumList);
    }

    /**
     * 请假申请
     *
     * @param staffLeave 请假信息
     * @return 操作结果
     */
    @Transactional
    public ResponseDTO apply(StaffLeave staffLeave) {
        // 验证当前用户并获取员工信息
        Integer currentStaffId = securityUtil.getCurrentOperatorId();
        if (currentStaffId == null) {
            return Response.error(BusinessStatusEnum.UNAUTHORIZED);
        }
        Staff currentStaff = this.staffMapper.selectById(currentStaffId);
        if (currentStaff == null) {
            return Response.error("用户信息不存在");
        }
        String code = currentStaff.getCode();

        // 验证请假归属
        if (!staffLeave.getStaffId().equals(currentStaffId)) {
            log.warn("Unauthorized leave application: currentStaffId={}, targetStaffId={}",
                     currentStaffId, staffLeave.getStaffId());
            return Response.error(BusinessStatusEnum.FORBIDDEN);
        }

        // 复核部门额度与调休余额（与前端 checkDays 同口径，防止绕过前端直接调接口）
        // 起始日期由前端日期控件限制为今天及以后，后端同步校验，避免直接调接口补录历史请假
        if (staffLeave.getStartDate() != null
                && staffLeave.getStartDate().before(DateUtil.beginOfDay(new Date()).toSqlDate())) {
            return Response.error("起始日期不能早于今天！");
        }
        String quotaError = checkQuota(currentStaff, staffLeave);
        if (quotaError != null) {
            return Response.error(quotaError);
        }

        // 检查是否有待审核的请假
        List<StaffLeave> staffLeaveList = this.staffLeaveMapper.selectList(new QueryWrapper<StaffLeave>().eq("staff_id", staffLeave.getStaffId())
                .and(i -> i
                        .eq("status", AuditStatusEnum.UNAUDITED).or()
                        .eq("status", AuditStatusEnum.REJECT).or()
                        .eq("status", AuditStatusEnum.AUDITING))
        );
        if (!staffLeaveList.isEmpty()) {
            return Response.error("你有待审核、被驳回、正在审核中的请假申请！");
        }

        // 先确认人事审批人：查不到时不能保存请假或启动流程（业务库与流程库共用同一事务）
        List<Staff> hrStaffList = this.staffMapper.queryByRole("hr");
        if (hrStaffList.isEmpty()) {
            log.warn("No HR staff found for approval");
            return Response.error("未找到人事审批人员，请联系管理员");
        }

        // 保存请假记录
        if (!save(staffLeave)) {
            return Response.error("提交失败！");
        }

        try {
            // 启动流程实例
            Map<String, Object> map = new HashMap<>();
            map.put("staff", code);
            ProcessInstance instance = this.runtimeService.startProcessInstanceByKey("leave", String.valueOf(staffLeave.getId()), map);

            log.info("Started leave process: instanceId={}, businessKey={}, staff={}",
                     instance.getId(), staffLeave.getId(), code);

            // 自动完成第一个任务(请假申请节点)
            Task task = this.taskService.createTaskQuery().processDefinitionKey("leave")
                    .processInstanceBusinessKey(String.valueOf(staffLeave.getId()))
                    .taskAssignee(code).singleResult();
            if (task == null) {
                throw new IllegalStateException("Leave apply task not found after process start: businessKey=" + staffLeave.getId());
            }

            Map<String, Object> hrVariables = new HashMap<>();
            hrVariables.put("hr", hrStaffList.stream().map(Staff::getCode).collect(Collectors.joining(",")));
            taskService.complete(task.getId(), hrVariables);

            log.info("Completed leave apply task: taskId={}, hrCount={}", task.getId(), hrStaffList.size());

            // 推送通知（不阻塞主流程）
            leaveNotifier.onLeaveSubmitted(staffLeave, hrStaffList.stream().map(Staff::getId).collect(Collectors.toList()));

            return Response.success();
        } catch (Exception e) {
            log.error("Failed to start leave process: staffLeaveId={}", staffLeave.getId(), e);
            // 同一事务内抛出，请假记录与流程实例一起回滚
            throw new ServiceException(BusinessStatusEnum.ERROR.getCode(), "流程启动失败，请稍后再试");
        }
    }

    /**
     * 拾取请假申请任务
     *
     * @param staffLeave 请假信息
     * @return 操作结果
     */
    @Transactional
    public ResponseDTO claim(StaffLeave staffLeave) {
        String code = getCurrentStaffCode();
        if (code == null) {
            return Response.error(BusinessStatusEnum.UNAUTHORIZED);
        }
        if (staffLeave.getId() == null) {
            return Response.error("请假记录不存在");
        }

        // 先校验任务，任务不存在时不能把业务状态改错
        Task task = this.taskService.createTaskQuery().processDefinitionKey("leave")
                .processInstanceBusinessKey(staffLeave.getId().toString())
                .taskCandidateUser(code).singleResult();
        if (task == null) {
            return Response.error("任务不存在或无权拾取");
        }

        // 条件更新充当并发闸门：只有把状态从待审改为审核中的请求才继续 claim
        boolean updated = this.update(new LambdaUpdateWrapper<StaffLeave>()
                .eq(StaffLeave::getId, staffLeave.getId())
                .eq(StaffLeave::getStatus, AuditStatusEnum.UNAUDITED)
                .set(StaffLeave::getStatus, AuditStatusEnum.AUDITING));
        if (!updated) {
            return Response.error("任务状态已变更，请刷新后重试");
        }

        try {
            this.taskService.claim(task.getId(), code);
        } catch (FlowableTaskAlreadyClaimedException e) {
            log.warn("Leave task already claimed: taskId={}, staff={}", task.getId(), code);
            throw new ServiceException(BusinessStatusEnum.ERROR.getCode(), "任务已被他人拾取，请刷新后重试");
        } catch (FlowableOptimisticLockingException e) {
            log.warn("Leave task claim conflict: taskId={}, staff={}", task.getId(), code);
            throw new ServiceException(BusinessStatusEnum.ERROR.getCode(), "任务已被他人处理，请刷新后重试");
        }
        log.info("Claimed leave task: taskId={}, staff={}", task.getId(), code);

        return Response.success();
    }


    /**
     * 归还请假任务
     *
     * @param staffLeave 请假信息
     * @return 操作结果
     */
    @Transactional
    public ResponseDTO revert(StaffLeave staffLeave) {
        String code = getCurrentStaffCode();
        if (code == null) {
            return Response.error(BusinessStatusEnum.UNAUTHORIZED);
        }
        if (staffLeave.getId() == null) {
            return Response.error("请假记录不存在");
        }

        // 只有任务当前受理人才能归还，未持有任务时不能改业务状态
        Task task = this.taskService.createTaskQuery().processDefinitionKey("leave")
                .processInstanceBusinessKey(staffLeave.getId().toString())
                .taskAssignee(code).singleResult();
        if (task == null) {
            return Response.error("任务不存在或未分配给你");
        }

        boolean updated = this.update(new LambdaUpdateWrapper<StaffLeave>()
                .eq(StaffLeave::getId, staffLeave.getId())
                .eq(StaffLeave::getStatus, AuditStatusEnum.AUDITING)
                .set(StaffLeave::getStatus, AuditStatusEnum.UNAUDITED));
        if (!updated) {
            return Response.error("任务状态已变更，请刷新后重试");
        }

        try {
            this.taskService.setAssignee(task.getId(), null);
        } catch (FlowableException e) {
            log.warn("Leave task revert conflict: taskId={}, staff={}", task.getId(), code, e);
            throw new ServiceException(BusinessStatusEnum.ERROR.getCode(), "任务状态已变更，请刷新后重试");
        }
        log.info("Reverted leave task: taskId={}, staff={}", task.getId(), code);

        return Response.success();
    }


    /**
     * 完成审批任务
     *
     * @param staffLeave 请假信息
     * @return 操作结果
     */
    @Transactional
    public ResponseDTO complete(StaffLeave staffLeave) {
        String code = getCurrentStaffCode();
        if (code == null) {
            return Response.error(BusinessStatusEnum.UNAUTHORIZED);
        }

        // 先校验任务归属：重复提交/任务已被他人处理时直接返回，避免业务状态被误更新
        Task task = this.taskService.createTaskQuery().processDefinitionKey("leave")
                .processInstanceBusinessKey(staffLeave.getId().toString())
                .taskAssignee(code).singleResult();

        if (task == null) {
            log.warn("Leave audit task not found: leaveId={}, assignee={}", staffLeave.getId(), code);
            return Response.error("任务不存在或未分配给你（可能已被归还或他人已处理）");
        }

        // 申请人节点（驳回后重新提交）属于个人操作：任务的受理人即申请人本人，
        // 只需把状态改回「待审核」，不需要审批权限；人事/经理节点才校验审批权限与结果值。
        boolean applicantStage = Objects.equals(task.getTaskDefinitionKey(), "leave_apply");
        if (applicantStage) {
            if (!AuditStatusEnum.UNAUDITED.equals(staffLeave.getStatus())) {
                return Response.error("申请人重新提交只能回到待审核状态");
            }
        } else {
            if (!this.securityUtil.hasAuthority(AUDIT_AUTHORITY)) {
                return Response.error(BusinessStatusEnum.FORBIDDEN);
            }
            if (!AuditStatusEnum.APPROVE.equals(staffLeave.getStatus())
                    && !AuditStatusEnum.REJECT.equals(staffLeave.getStatus())) {
                return Response.error("审批结果只能是审核通过或驳回");
            }
        }

        if (!updateById(staffLeave)) {
            return Response.error();
        }

        // 请求体通常只带 id + status，通知所需的 staffId/days 从库中重新加载
        StaffLeave persisted = this.getById(staffLeave.getId());
        if (persisted == null) {
            // 与 updateById 同一事务，抛异常回滚
            throw new ServiceException(BusinessStatusEnum.ERROR.getCode(), "请假记录不存在");
        }

        Map<String, Object> map = new HashMap<>();
        if (Objects.equals(task.getTaskDefinitionKey(), "hr_audit")) {
            map.put("hrAuditStatus", persisted.getStatus().getCode());
        } else if (Objects.equals(task.getTaskDefinitionKey(), "manager_audit")) {
            map.put("managerAuditStatus", persisted.getStatus().getCode());
        }

        boolean hrStage = Objects.equals(task.getTaskDefinitionKey(), "hr_audit");
        boolean approved = AuditStatusEnum.APPROVE.equals(persisted.getStatus());

        // 经理候选人需在流程推进前查询：查询失败时流程尚未流转，
        // 不会出现流程已进入经理审批、通知所需数据却未取到的状态
        List<Integer> managerIds = null;
        List<Integer> hrIds = null;
        if (!applicantStage && hrStage && approved) {
            managerIds = staffMapper.queryByRole("manager").stream()
                    .map(Staff::getId).collect(Collectors.toList());
        }
        // 申请人重新提交后会重新进入人事审批，需要再次通知 HR 有待办
        if (applicantStage) {
            hrIds = staffMapper.queryByRole("hr").stream()
                    .map(Staff::getId).collect(Collectors.toList());
        }

        taskService.complete(task.getId(), map);
        log.info("Completed leave audit task: taskId={}, staff={}, status={}",
                 task.getId(), code, persisted.getStatus());

        if (applicantStage) {
            // 申请人驳回后重新提交：通知申请人已提交，并再次通知 HR 有新的待审申请
            leaveNotifier.onLeaveSubmitted(persisted, hrIds);
        } else if (hrStage && approved) {
            // HR 通过后流程进入经理审批：通知经理待办，申请人结果等经理审批结束再发
            leaveNotifier.onManagerPending(persisted, managerIds);
        } else {
            // HR 驳回、经理通过/驳回：流程结束或回到申请人，通知申请人结果
            leaveNotifier.onLeaveCompleted(persisted);
        }

        return Response.success();
    }

    /**
     * 撤销请假申请。
     * <p>
     * 撤销属于个人操作，不设权限码：申请人本人可随时撤销自己的在途申请；
     * 审批台管理员代他人撤销时要求持有请假模块管理权限。
     * 只有处于「待审核」「审核中」「被驳回」的记录可撤销，其余状态流程已结束或已通过。
     * </p>
     *
     * @param staffLeave 请假信息（仅需 id）
     * @return 操作结果
     */
    @Transactional
    public ResponseDTO cancel(StaffLeave staffLeave) {
        if (staffLeave.getId() == null) {
            return Response.error("请假记录不存在");
        }

        // 以库中记录为准校验归属与状态，不信任请求体传入的 staffId/status
        StaffLeave persisted = getById(staffLeave.getId());
        if (persisted == null) {
            return Response.error("请假记录不存在");
        }
        if (!canOperate(persisted.getStaffId())) {
            return Response.error(BusinessStatusEnum.FORBIDDEN);
        }
        // 待审核、审核中、被驳回（流程仍停在申请人节点）三种状态才有在途实例可撤销
        boolean cancellable = AuditStatusEnum.UNAUDITED.equals(persisted.getStatus())
                || AuditStatusEnum.AUDITING.equals(persisted.getStatus())
                || AuditStatusEnum.REJECT.equals(persisted.getStatus());
        if (!cancellable) {
            return Response.error("当前状态不可撤销");
        }

        // 先确认流程实例存在：流程已结束时不能把业务状态改成撤销
        ProcessInstance instance = this.runtimeService.createProcessInstanceQuery()
                .processDefinitionKey("leave")
                .processInstanceBusinessKey(persisted.getId().toString()).singleResult();
        if (instance == null) {
            return Response.error();
        }

        boolean updated = this.update(new LambdaUpdateWrapper<StaffLeave>()
                .eq(StaffLeave::getId, persisted.getId())
                .in(StaffLeave::getStatus, AuditStatusEnum.UNAUDITED,
                        AuditStatusEnum.AUDITING, AuditStatusEnum.REJECT)
                .set(StaffLeave::getStatus, AuditStatusEnum.CANCEL));
        if (!updated) {
            return Response.error("任务状态已变更，请刷新后重试");
        }
        runtimeService.deleteProcessInstance(instance.getProcessInstanceId(),
                AuditStatusEnum.CANCEL.getMessage());
        return Response.success();
    }

}




