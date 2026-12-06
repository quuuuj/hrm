package com.qiujie.overtime.service;

import cn.hutool.core.date.DateUtil;
import com.alibaba.fastjson.JSON;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.qiujie.common.dto.Response;
import com.qiujie.common.dto.ResponseDTO;
import com.qiujie.filetask.entity.FileTask;
import com.qiujie.filetask.entity.FileTaskError;
import com.qiujie.filetask.enums.TaskModuleEnum;
import com.qiujie.filetask.service.FileTaskService;
import com.qiujie.filetask.service.FileUploadService;
import com.qiujie.filetask.spi.ExportProcessor;
import com.qiujie.filetask.spi.ImportProcessor;
import com.qiujie.overtime.dto.OvertimeImportRow;
import com.qiujie.overtime.entity.Overtime;
import com.qiujie.overtime.entity.StaffOvertime;
import com.qiujie.overtime.enums.OvertimeEnum;
import com.qiujie.overtime.enums.OvertimeStatusEnum;
import com.qiujie.overtime.mapper.OvertimeMapper;
import com.qiujie.overtime.mapper.StaffOvertimeMapper;
import com.qiujie.overtime.vo.OvertimeMonthVO;
import com.qiujie.overtime.vo.StaffOvertimeVO;
import com.qiujie.salary.entity.Salary;
import com.qiujie.salary.mapper.SalaryMapper;
import com.qiujie.staff.entity.Staff;
import com.qiujie.staff.mapper.StaffMapper;
import com.qiujie.util.DatetimeUtil;
import com.qiujie.overtime.util.OvertimeUtil;
import com.qiujie.staff.service.SecurityUtil;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * <p>
 * 员工加班表 服务类
 * </p>
 *
 * @author qiujie
 * @since 2024-03-20
 */
@Service
public class StaffOvertimeService extends ServiceImpl<StaffOvertimeMapper, StaffOvertime> {

    /** 一天最多 24 小时，手工填写的加班时长不能超过 */
    private static final BigDecimal MAX_DAILY_OVERTIME = new BigDecimal("24");

    /** 列表与导出共用的月份格式 yyyyMM，月份限定 01-12 */
    private static final Pattern MONTH_PATTERN = Pattern.compile("^\\d{4}(0[1-9]|1[0-2])$");

    /** 详情接口的日期格式，严格解析（禁止 2026-13-01 这类越界日期进位） */
    private static final DateTimeFormatter DATE_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    @Autowired
    private StaffOvertimeMapper staffOvertimeMapper;

    @Autowired
    private StaffMapper staffMapper;

    @Autowired
    private DatetimeUtil datetimeUtil;

    @Autowired
    private FileTaskService fileTaskService;

    @Autowired
    private SecurityUtil securityUtil;

    @Autowired
    private FileUploadService fileUploadService;

    @Autowired
    private OvertimeMapper overtimeMapper;

    @Autowired
    private SalaryMapper salaryMapper;

    public ResponseDTO add(StaffOvertime staffOvertime) {
        return setOvertime(staffOvertime);
    }

    public ResponseDTO delete(Integer id) {
        if (removeById(id)) {
            return Response.success();
        }
        return Response.error();
    }

    public ResponseDTO deleteBatch(List<Integer> ids) {
        if (removeBatchByIds(ids)) {
            return Response.success();
        }
        return Response.error();
    }


    public ResponseDTO edit(StaffOvertime staffOvertime) {
        if (staffOvertime.getId() == null) {
            return Response.error("加班记录id不能为空");
        }
        StaffOvertime existing = getById(staffOvertime.getId());
        if (existing == null) {
            return Response.error("加班记录不存在");
        }
        if (staffOvertime.getStaffId() != null
                && !staffOvertime.getStaffId().equals(existing.getStaffId())) {
            return Response.error("员工不可修改");
        }
        if (staffOvertime.getOvertimeDate() != null
                && !staffOvertime.getOvertimeDate().equals(existing.getOvertimeDate())) {
            return Response.error("加班日期不可修改");
        }
        staffOvertime.setStaffId(existing.getStaffId()).setOvertimeDate(existing.getOvertimeDate());
        return setOvertime(staffOvertime);
    }


    public ResponseDTO query(Integer id) {
        StaffOvertime staffOvertime = getById(id);
        if (staffOvertime != null) {
            return Response.success(staffOvertime);
        }
        return Response.error();
    }


    public ResponseDTO list(Integer current, Integer size, String name, Integer deptId, String month) {
        // 如果没有指明月份，就默认显示当前月份的加班数据；月份非法时直接拒绝，不落到日期解析里抛原始异常
        if (month == null) {
            month = DateUtil.format(new java.util.Date(), "yyyyMM");
        }
        if (!MONTH_PATTERN.matcher(month).matches()) {
            return Response.error("月份格式不正确，应为 yyyyMM");
        }
        IPage<StaffOvertimeVO> config = new Page<>(current, size);
        // 解决当搜索条件为空时，默认查询所有数据
        if (name == null) {
            name = "";
        }
        IPage<StaffOvertimeVO> page;
        if (deptId == null) {
            page = this.staffOvertimeMapper.listStaffOvertimeVO(config, name);
        } else {
            page = this.staffOvertimeMapper.listStaffDeptOvertimeVO(config, name, deptId);
        }
        // 每页展示的数据
        List<StaffOvertimeVO> staffDeptVOList = page.getRecords();
        String[] monthDayList = this.datetimeUtil.getMonthDayList(month);
        // 批量加载：一次 SQL 查出本页员工整月的加班记录，避免每人每天各查一次
        List<Integer> staffIds = staffDeptVOList.stream()
                .map(StaffOvertimeVO::getStaffId).collect(Collectors.toList());
        Map<String, StaffOvertime> overtimeMap = new HashMap<>();
        if (!staffIds.isEmpty()) {
            LocalDate firstDay = LocalDate.parse(month + "01",
                    DateTimeFormatter.ofPattern("yyyyMMdd"));
            Date start = Date.valueOf(firstDay);
            Date end = Date.valueOf(firstDay.plusMonths(1));
            for (StaffOvertime overtime : this.staffOvertimeMapper.queryByStaffIdsAndRange(staffIds, start, end)) {
                overtimeMap.put(overtime.getStaffId() + "_" + DateUtil.format(overtime.getOvertimeDate(), "yyyyMMdd"),
                        overtime);
            }
        }
        for (StaffOvertimeVO staffDeptVO : staffDeptVOList) {
            // 获取当前月的日期，格式为yyyyMMdd
            List<HashMap<String, Object>> list = new ArrayList<>();
            for (String day : monthDayList) {
                HashMap<String, Object> map = new HashMap<>();
                StaffOvertime staffOvertime = overtimeMap.get(staffDeptVO.getStaffId() + "_" + day);
                // 如果加班数据不存在，就重新设置数据
                if (staffOvertime == null) {
                    Date date = DateUtil.parse(day, "yyyyMMdd").toSqlDate();
                    map.put("message", OvertimeStatusEnum.NORMAL.getMessage());
                    map.put("tagType", OvertimeStatusEnum.NORMAL.getTagType());
                    map.put("overtimeDate", date);
                } else {
                    map.put("message", staffOvertime.getStatus().getMessage());
                    map.put("tagType", staffOvertime.getStatus().getTagType());
                    map.put("overtimeDate", staffOvertime.getOvertimeDate());
                }
                list.add(map);
            }
            staffDeptVO.setOvertimeList(list);
        }
        // 将响应数据填充到map中
        Map map = new HashMap();
        map.put("pages", page.getPages());
        map.put("total", page.getTotal());
        map.put("list", staffDeptVOList);
        map.put("dayNum", monthDayList.length);
        map.put("month", month);
        return Response.success(map);
    }


    public ResponseDTO queryByStaffIdAndDate(Integer id, String date) {
        // 严格校验日期：Hutool 默认宽松解析，2026-13-01 会被进位成 2027-01-01
        Date day;
        try {
            LocalDate parsed = LocalDate.parse(date, DATE_FORMATTER);
            day = Date.valueOf(parsed);
        } catch (Exception e) {
            return Response.error("日期格式不正确，应为 yyyy-MM-dd");
        }
        StaffOvertime staffOvertime = this.staffOvertimeMapper.queryByStaffIdAndDate(id,
                day.toString().replace("-", ""));
        if (staffOvertime == null) {
            staffOvertime = new StaffOvertime();
            staffOvertime.setStaffId(id).setOvertimeDate(day);
            staffOvertime.setTypeNum(OvertimeUtil.classifyType(day, datetimeUtil::isHoliday));
        }
        return Response.success(staffOvertime);
    }


    /**
     * 设置加班
     *
     * @param staffOvertime
     * @return
     */
    public ResponseDTO setOvertime(StaffOvertime staffOvertime) {
        if (staffOvertime.getStaffId() == null || staffOvertime.getOvertimeDate() == null) {
            return Response.error("员工与加班日期不能为空");
        }
        if (staffOvertime.getTotalOvertime() != null) {
            // 页面弹窗只填时长、没有起止时间：先挡掉明显非法的值，避免把 0 小时或几十小时的记录写进库。
            // 起止时间原样保留（导入写入的明细），时长以手工填写的为准，计算不会再回头用时间覆盖它。
            String error = checkTotalOvertime(staffOvertime.getTotalOvertime());
            if (error != null) {
                return Response.error(error);
            }
        }
        Staff staff = staffMapper.selectById(staffOvertime.getStaffId());
        if (staff == null) {
            return Response.error("员工不存在");
        }
        // 先定类型（手动指定优先，否则按日期分类），配置按「部门 + 类型」查找
        OvertimeEnum type = OvertimeUtil.resolveType(staffOvertime, datetimeUtil::isHoliday);
        Overtime config = overtimeMapper.selectOne(new QueryWrapper<Overtime>()
                .eq("type_num", type).eq("dept_id", staff.getDeptId()));
        Salary latestSalary = salaryMapper.selectList(new QueryWrapper<Salary>()
                .eq("staff_id", staffOvertime.getStaffId()).orderByDesc("month"))
                .stream().findFirst().orElse(null);
        Map<String, Object> result = OvertimeUtil.calculate(staffOvertime, staff, config,
                latestSalary, datetimeUtil::isHoliday);
        BigDecimal totalOvertime = (BigDecimal) result.get("totalOvertime");
        // 按起止时间折算的时长同样要校验：起止时间倒填会算出负数
        String totalError = checkTotalOvertime(totalOvertime);
        if (totalError != null) {
            return Response.error(totalError);
        }
        staffOvertime.setTypeNum((OvertimeEnum) result.get("typeNum"))
                .setStatus((OvertimeStatusEnum) result.get("status"))
                .setTotalOvertime(totalOvertime)
                .setOvertimeSalary((BigDecimal) result.get("overtimeSalary"));
        if (saveOrUpdateByStaffAndDate(staffOvertime)) {
            return Response.success();
        }
        return Response.error();
    }

    /** 加班时长校验：必须大于 0 且不超过 24 小时；合法返回 null */
    private String checkTotalOvertime(BigDecimal totalOvertime) {
        if (totalOvertime == null) {
            return "加班时长不能为空";
        }
        if (totalOvertime.compareTo(BigDecimal.ZERO) <= 0) {
            return "加班时长必须大于 0，请检查起止时间";
        }
        if (totalOvertime.compareTo(MAX_DAILY_OVERTIME) > 0) {
            return "加班时长不能超过 24 小时";
        }
        return null;
    }

    /**
     * 按「员工 + 日期」更新，更新不到再插入。
     * 并发插入同一员工同一天时，唯一索引会拦下后到的 insert，此时改为更新。
     * <p>
     * 更新走 {@link UpdateWrapper} 逐列 set：MyBatis-Plus 的实体更新会跳过 null 字段，
     * 而调休记录没有加班费（{@code overtimeSalary} 为 null），不清空就会残留旧金额，
     * 被薪资汇总继续算进工资。起止时间同理，只填时长时要把上一版的时间一起清掉。
     */
    private boolean saveOrUpdateByStaffAndDate(StaffOvertime staffOvertime) {
        staffOvertime.setId(null);
        staffOvertime.setDeleteFlag(0);
        UpdateWrapper<StaffOvertime> updateWrapper = new UpdateWrapper<>();
        updateWrapper.eq("staff_id", staffOvertime.getStaffId())
                .eq("overtime_date", staffOvertime.getOvertimeDate())
                // 逐列 set（含 null）：MyBatis-Plus 的实体更新会跳过 null 字段，旧值会残留
                .set("mor_start_time", staffOvertime.getMorStartTime())
                .set("mor_end_time", staffOvertime.getMorEndTime())
                .set("aft_start_time", staffOvertime.getAftStartTime())
                .set("aft_end_time", staffOvertime.getAftEndTime())
                .set("total_overtime", staffOvertime.getTotalOvertime())
                .set("overtime_salary", staffOvertime.getOvertimeSalary())
                .set("type_num", staffOvertime.getTypeNum() == null ? null : staffOvertime.getTypeNum().getCode())
                .set("status", staffOvertime.getStatus() == null ? null : staffOvertime.getStatus().getCode())
                .set("remark", staffOvertime.getRemark())
                .set("is_deleted", 0);
        if (update(updateWrapper)) {
            return true;
        }
        try {
            return save(staffOvertime);
        } catch (DuplicateKeyException e) {
            return update(updateWrapper);
        }
    }

    /**
     * 查询员工的调休余额
     *
     * @param id 员工id
     * @return
     */
    public ResponseDTO queryTimeOffDaysByStaffId(Integer id) {
        return Response.success(countTimeOffDays(id));
    }

    /**
     * 统计员工的调休余额（调休记录条数）
     *
     * @param staffId 员工id
     * @return 调休余额（天）
     */
    public long countTimeOffDays(Integer staffId) {
        return this.staffOvertimeMapper.selectCount(new QueryWrapper<StaffOvertime>().eq("staff_id", staffId).eq("status", OvertimeStatusEnum.TIME_OFF));
    }

    // ==================== 异步导入导出 ====================

    public ResponseDTO createImportTask(String uploadId) {
        String mergedKey = fileUploadService.completeUpload(uploadId, securityUtil.getCurrentOperatorId());
        FileTask task = fileTaskService.submitImport(TaskModuleEnum.STAFF_OVERTIME, "overtime_import.xlsx",
                mergedKey, null, securityUtil.getCurrentOperatorId(), new OvertimeImportProcessor());
        Map<String, Object> data = new HashMap<>();
        data.put("taskId", task.getId());
        return Response.success("已提交", data);
    }

    public ResponseDTO createExportTask(String month, String filename) {
        // 列表已校验月份格式，导出走同一口径，避免生成全 0 的无效报表
        if (month == null || !MONTH_PATTERN.matcher(month).matches()) {
            return Response.error("月份格式不正确，应为 yyyyMM");
        }
        Map<String, String> params = new HashMap<>();
        params.put("month", month);
        FileTask task = fileTaskService.submitExport(TaskModuleEnum.STAFF_OVERTIME, filename,
                JSON.toJSONString(params), securityUtil.getCurrentOperatorId(), new OvertimeExportProcessor());
        Map<String, Object> data = new HashMap<>();
        data.put("taskId", task.getId());
        return Response.success("已提交", data);
    }

    class OvertimeImportProcessor implements ImportProcessor<OvertimeImportRow> {

        @Override
        public Class<OvertimeImportRow> getRowClass() {
            return OvertimeImportRow.class;
        }

        @Override
        public void processBatch(List<OvertimeImportRow> rows, Long taskId,
                                  Consumer<FileTaskError> errorCollector) {
            // 预加载参照数据
            Map<Integer, Staff> staffMap = new HashMap<>();
            Map<String, Overtime> overtimeConfigCache = new HashMap<>();
            Map<Integer, Salary> salaryCache = new HashMap<>();

            List<StaffOvertime> validList = new ArrayList<>();
            for (OvertimeImportRow row : rows) {
                String rowData = JSON.toJSONString(row);
                int rowNum = row.getRowNum() == null ? 0 : row.getRowNum();
                if (row.getStaffId() == null) {
                    errorCollector.accept(buildError(taskId, rowNum, rowData, "员工id不能为空"));
                    continue;
                }
                if (row.getOvertimeDate() == null) {
                    errorCollector.accept(buildError(taskId, rowNum, rowData, "加班日期不能为空"));
                    continue;
                }
                if (row.getMorStartTime() == null || row.getMorEndTime() == null
                        || row.getAftStartTime() == null || row.getAftEndTime() == null) {
                    errorCollector.accept(buildError(taskId, rowNum, rowData, "上下班时间不能为空"));
                    continue;
                }
                try {
                    Staff staff = staffMap.computeIfAbsent(row.getStaffId(),
                            id -> staffMapper.selectById(id));
                    if (staff == null) {
                        errorCollector.accept(buildError(taskId, rowNum, rowData, "员工不存在"));
                        continue;
                    }
                    StaffOvertime entity = new StaffOvertime()
                            .setStaffId(row.getStaffId())
                            .setMorStartTime(toSqlTimestamp(row.getMorStartTime()))
                            .setMorEndTime(toSqlTimestamp(row.getMorEndTime()))
                            .setAftStartTime(toSqlTimestamp(row.getAftStartTime()))
                            .setAftEndTime(toSqlTimestamp(row.getAftEndTime()))
                            .setOvertimeDate(toSqlDate(row.getOvertimeDate()));
                    // 加班类型由日期分类得出（无人工指定）；时长仍按起止时间折算
                    OvertimeEnum type = OvertimeUtil.resolveType(entity, datetimeUtil::isHoliday);
                    String configKey = staff.getDeptId() + "_" + type.getCode();
                    Overtime config = overtimeConfigCache.computeIfAbsent(configKey,
                            k -> overtimeMapper.selectOne(new QueryWrapper<Overtime>()
                                    .eq("type_num", type).eq("dept_id", staff.getDeptId())));
                    Salary salary = salaryCache.computeIfAbsent(row.getStaffId(),
                            sid -> salaryMapper.selectList(new QueryWrapper<Salary>()
                                    .eq("staff_id", sid).orderByDesc("month"))
                                    .stream().findFirst().orElse(null));
                    Map<String, Object> result = OvertimeUtil.calculate(entity, staff, config,
                            salary, datetimeUtil::isHoliday);
                    entity.setTypeNum((OvertimeEnum) result.get("typeNum"))
                            .setStatus((OvertimeStatusEnum) result.get("status"))
                            .setTotalOvertime((BigDecimal) result.get("totalOvertime"))
                            .setOvertimeSalary((BigDecimal) result.get("overtimeSalary"));
                    validList.add(entity);
                } catch (Exception e) {
                    errorCollector.accept(buildError(taskId, rowNum, rowData, e.getMessage()));
                }
            }
            for (StaffOvertime entity : validList) {
                saveOrUpdateByStaffAndDate(entity);
            }
        }

        private FileTaskError buildError(Long taskId, int rowNum, String rawData, String message) {
            return new FileTaskError()
                    .setTaskId(taskId).setRowNum(rowNum)
                    .setRawData(rawData).setErrorMessage(message);
        }

        /** 只保留时分秒，日期部分统一压到 1970-01-01，与前端 HH:mm 展示口径一致 */
        private Timestamp toSqlTimestamp(java.util.Date date) {
            if (date == null) return null;
            Calendar calendar = Calendar.getInstance();
            calendar.setTime(date);
            return Timestamp.valueOf(LocalDateTime.of(1970, 1, 1,
                    calendar.get(Calendar.HOUR_OF_DAY), calendar.get(Calendar.MINUTE), calendar.get(Calendar.SECOND)));
        }

        private Date toSqlDate(java.util.Date date) {
            return date == null ? null : new Date(date.getTime());
        }
    }

    class OvertimeExportProcessor implements ExportProcessor<OvertimeMonthVO> {

        @Override
        public Class<OvertimeMonthVO> getRowClass() {
            return OvertimeMonthVO.class;
        }

        @Override
        public IPage<OvertimeMonthVO> queryPage(int current, int pageSize, String queryParamsJson) {
            Map<String, String> params = JSON.parseObject(queryParamsJson, Map.class);
            String month = params.get("month");

            IPage<OvertimeMonthVO> page = new Page<>(current, pageSize);
            List<OvertimeMonthVO> list = staffOvertimeMapper.queryOvertimeMonthVO();
            for (OvertimeMonthVO vo : list) {
                vo.setOvertimeTimes(staffOvertimeMapper.countTimes(vo.getStaffId(),
                        OvertimeStatusEnum.OVERTIME.getCode(), month));
                vo.setTimeOffDays(staffOvertimeMapper.countTimes(vo.getStaffId(),
                        OvertimeStatusEnum.TIME_OFF.getCode(), month));
            }
            int from = (current - 1) * pageSize;
            int to = Math.min(from + pageSize, list.size());
            if (from >= list.size()) {
                page.setRecords(Collections.emptyList());
            } else {
                page.setRecords(list.subList(from, to));
            }
            page.setTotal(list.size());
            return page;
        }
    }

}






