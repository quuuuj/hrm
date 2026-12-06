package com.qiujie.attendance.service;
import com.qiujie.filetask.service.FileUploadService;
import com.qiujie.filetask.spi.ExportProcessor;

import cn.hutool.core.util.StrUtil;
import com.alibaba.excel.EasyExcel;
import com.alibaba.excel.ExcelWriter;
import com.alibaba.excel.write.metadata.WriteSheet;
import com.alibaba.fastjson.JSON;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.qiujie.filetask.enums.TaskModuleEnum;
import com.qiujie.attendance.batch.AttendanceImportProcessor;
import com.qiujie.filetask.entity.FileTask;
import com.qiujie.filetask.service.FileTaskService;
import com.qiujie.common.dto.Response;
import com.qiujie.common.dto.ResponseDTO;
import com.qiujie.attendance.entity.Attendance;
import com.qiujie.attendance.enums.AttendanceStatusEnum;
import com.qiujie.attendance.mapper.AttendanceMapper;
import com.qiujie.util.DatetimeUtil;
import com.qiujie.util.EnumUtil;
import com.qiujie.staff.service.SecurityUtil;
import com.qiujie.attendance.vo.AttendanceLeaveDateVO;
import com.qiujie.attendance.vo.AttendanceMonthSummaryVO;
import com.qiujie.attendance.vo.AttendanceMonthVO;
import com.qiujie.attendance.vo.StaffAttendanceVO;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.sql.Date;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import cn.hutool.core.date.DateTime;
import cn.hutool.core.date.DateUtil;

@Service
public class AttendanceService extends ServiceImpl<AttendanceMapper, Attendance> {

    /** 查询与导出共用的月份格式 yyyyMM */
    private static final Pattern MONTH_PATTERN = Pattern.compile("^\\d{6}$");

    @Autowired
    private AttendanceMapper attendanceMapper;

    @Autowired
    private DatetimeUtil datetimeUtil;

    @Autowired
    private FileTaskService fileTaskService;

    @Autowired
    private FileUploadService fileUploadService;

    @Autowired
    private SecurityUtil securityUtil;

    @Autowired
    private AttendanceImportProcessor importProcessor;

    public ResponseDTO add(Attendance attendance) {
        String invalid = validateAttendance(attendance);
        if (invalid != null) {
            return Response.error(invalid);
        }
        if (save(attendance)) {
            return Response.success();
        }
        return Response.error();
    }

    public ResponseDTO delete(Integer id) {
        if (removeById(id)) {
            return Response.success();
        }
        return Response.error();
    }

    @Transactional(rollbackFor = Exception.class)
    public ResponseDTO deleteBatch(List<Integer> ids) {
        if (removeBatchByIds(ids)) {
            return Response.success();
        }
        return Response.error();
    }

    public ResponseDTO edit(Attendance attendance) {
        // updateById 默认忽略 null 字段，不会把状态改空，这里不做必填校验，避免影响局部更新
        if (updateById(attendance)) {
            return Response.success();
        }
        return Response.error();
    }

    public ResponseDTO query(Integer id) {
        Attendance attendance = getById(id);
        if (attendance != null) {
            return Response.success(attendance);
        }
        return Response.error();
    }

    public ResponseDTO list(Integer current, Integer size, String name, Integer deptId, String month) {
        if (month == null) {
            month = DateUtil.format(new java.util.Date(), "yyyyMM");
        }
        if (!MONTH_PATTERN.matcher(month).matches()) {
            return Response.error("月份格式不正确，应为 yyyyMM");
        }
        IPage<StaffAttendanceVO> config = new Page<>(current, size);
        if (name == null) {
            name = "";
        }
        IPage<StaffAttendanceVO> page;
        if (deptId == null) {
            page = this.attendanceMapper.listStaffAttendanceVO(config, name);
        } else {
            page = this.attendanceMapper.listStaffDeptAttendanceVO(config, name, deptId);
        }
        List<StaffAttendanceVO> staffDeptVOList = page.getRecords();
        String[] monthDayList = this.datetimeUtil.getMonthDayList(month);

        // 批量加载：一次 SQL 查所有员工 x 所有日期
        List<Integer> staffIds = staffDeptVOList.stream().map(StaffAttendanceVO::getStaffId).collect(Collectors.toList());
        List<Date> dates = new ArrayList<>();
        for (String day : monthDayList) {
            dates.add(DateUtil.parse(day, "yyyyMMdd").toSqlDate());
        }
        Map<String, Attendance> attendanceMap = new HashMap<>();
        if (!staffIds.isEmpty() && !dates.isEmpty()) {
            List<Attendance> attendances = this.attendanceMapper.queryByStaffIdsAndDates(staffIds, dates);
            for (Attendance a : attendances) {
                attendanceMap.put(a.getStaffId() + "_" + DateUtil.format(a.getAttendanceDate(), "yyyyMMdd"), a);
            }
        }

        for (StaffAttendanceVO staffDeptVO : staffDeptVOList) {
            List<HashMap<String, Object>> list = new ArrayList<>();
            for (String day : monthDayList) {
                HashMap<String, Object> map = new HashMap<>();
                Attendance attendance = attendanceMap.get(staffDeptVO.getStaffId() + "_" + day);
                if (attendance == null) {
                    Date date = DateUtil.parse(day, "yyyyMMdd").toSqlDate();
                    AttendanceStatusEnum status = defaultStatus(date);
                    map.put("message", status.getMessage());
                    map.put("tagType", status.getTagType());
                    map.put("attendanceDate", date);
                } else {
                    // 状态为空的历史脏数据不能拖垮整页：退化为「无记录」的兜底显示
                    AttendanceStatusEnum status = attendance.getStatus() == null
                            ? defaultStatus(attendance.getAttendanceDate())
                            : attendance.getStatus();
                    map.put("message", status.getMessage());
                    map.put("tagType", status.getTagType());
                    map.put("attendanceDate", attendance.getAttendanceDate());
                }
                list.add(map);
            }
            staffDeptVO.setAttendanceList(list);
        }
        Map<String, Object> map = new HashMap<>();
        map.put("pages", page.getPages());
        map.put("total", page.getTotal());
        map.put("list", staffDeptVOList);
        map.put("dayNum", monthDayList.length);
        map.put("month", month);
        return Response.success(map);
    }

    public void export(HttpServletResponse response, String month, String filename) throws IOException {
        // 文件接口不能抛异常让错误分发接管（会被改写成 200+1200），失败分支直接写状态码与 JSON 体
        if (month == null || !MONTH_PATTERN.matcher(month).matches()) {
            writeErrorResponse(response, HttpServletResponse.SC_BAD_REQUEST, "月份格式不正确，应为 yyyyMM");
            return;
        }
        if (StrUtil.isBlank(filename)) {
            writeErrorResponse(response, HttpServletResponse.SC_BAD_REQUEST, "文件名不能为空");
            return;
        }
        response.setContentType("application/vnd.ms-excel;charset=utf-8");
        response.setHeader("Content-Disposition",
                "attachment;filename=" + java.net.URLEncoder.encode(filename, java.nio.charset.StandardCharsets.UTF_8) + ".xlsx");
        DateTime dt = DateUtil.parse(month, "yyyyMM");
        Date exportStart = dt.toSqlDate();
        Date exportEnd = DateUtil.offsetMonth(dt, 1).toSqlDate();
        ExcelWriter excelWriter = EasyExcel.write(response.getOutputStream(), AttendanceMonthVO.class).build();
        WriteSheet writeSheet = EasyExcel.writerSheet("attendance").build();
        try {
            int pageSize = 500;
            int current = 1;
            IPage<AttendanceMonthVO> page;
            do {
                page = new Page<>(current, pageSize);
                page = this.attendanceMapper.queryAttendanceMonthVOPage(page);
                List<AttendanceMonthVO> list = page.getRecords();
                if (list.isEmpty()) {
                    break;
                }
                List<Integer> staffIds = list.stream()
                        .map(AttendanceMonthVO::getStaffId)
                        .collect(Collectors.toList());
                Map<Integer, AttendanceMonthSummaryVO> summaryMap = new HashMap<>();
                if (!staffIds.isEmpty()) {
                    summaryMap = this.attendanceMapper.queryMonthSummaryByStaffIds(exportStart, exportEnd, staffIds).stream()
                            .collect(Collectors.toMap(AttendanceMonthSummaryVO::getStaffId, item -> item));
                    fillLeaveDays(exportStart, exportEnd, staffIds, summaryMap);
                }
                for (AttendanceMonthVO vo : list) {
                    AttendanceMonthSummaryVO summary = summaryMap.get(vo.getStaffId());
                    vo.setLateTimes(summary == null ? 0 : valueOrZero(summary.getLateTimes()));
                    vo.setLeaveEarlyTimes(summary == null ? 0 : valueOrZero(summary.getLeaveEarlyTimes()));
                    vo.setAbsenteeismTimes(summary == null ? 0 : valueOrZero(summary.getAbsenteeismTimes()));
                    vo.setLeaveDays(summary == null ? 0 : valueOrZero(summary.getLeaveDays()));
                    vo.setTimeOffDays(summary == null ? 0 : valueOrZero(summary.getTimeOffDays()));
                }
                excelWriter.write(list, writeSheet);
                current++;
            } while (current <= page.getPages());
        } finally {
            excelWriter.finish();
        }
    }

    // ==================== 异步导入入口 ====================
    // 通过三阶段上传完成后创建异步导入任务
    public ResponseDTO createImportTask(String uploadId) {
        String mergedKey = fileUploadService.completeUpload(uploadId, getCurrentOperatorId());
        FileTask task = fileTaskService.submitImport(TaskModuleEnum.ATTENDANCE, "attendance_import.xlsx",
                mergedKey, null, getCurrentOperatorId(), importProcessor);
        return Response.success("导入任务已创建", task);
    }

    // ==================== 异步导出入口 ====================
    public ResponseDTO createExportTask(String month, String filename) {
        if (!StrUtil.isNotBlank(month)) {
            month = DateUtil.format(new java.util.Date(), "yyyyMM");
        }
        if (!MONTH_PATTERN.matcher(month).matches()) {
            return Response.error("月份格式不正确，应为 yyyyMM");
        }
        String exportName = StrUtil.isNotBlank(filename) ? filename : month + "_attendance_report.xlsx";
        if (!exportName.toLowerCase().endsWith(".xlsx")) {
            exportName = exportName + ".xlsx";
        }
        Map<String, Object> queryParams = new HashMap<>();
        queryParams.put("month", month);
        FileTask task = fileTaskService.submitExport(TaskModuleEnum.ATTENDANCE, exportName,
                JSON.toJSONString(queryParams), getCurrentOperatorId(), new AttendanceExportProcessor());
        return Response.success("导出任务已创建", task);
    }

    public ResponseDTO setAttendance(Attendance attendance) {
        String invalid = validateAttendance(attendance);
        if (invalid != null) {
            return Response.error(invalid);
        }
        // 幂等 upsert：逻辑删除过的同键行由 SQL 恢复，不会因唯一键冲突失败
        this.attendanceMapper.upsert(attendance);
        return Response.success();
    }

    public ResponseDTO queryAll() {
        List<Map<String, Object>> enumList = EnumUtil.getEnumList(AttendanceStatusEnum.class);
        for (Map<String, Object> map : enumList) {
            for (AttendanceStatusEnum attendanceStatusEnum : AttendanceStatusEnum.values()) {
                if (map.get("code") == attendanceStatusEnum.getCode()) {
                    map.put("tagType", attendanceStatusEnum.getTagType());
                }
            }
        }
        return Response.success(enumList);
    }

    public ResponseDTO queryByStaffIdAndDate(Integer id, String date) {
        if (id == null || StrUtil.isBlank(date)) {
            return Response.error("员工与日期不能为空");
        }
        Date sqlDate;
        try {
            sqlDate = DateUtil.parse(date.replace("-", ""), "yyyyMMdd").toSqlDate();
        } catch (Exception e) {
            return Response.error("日期格式不正确，应为 yyyy-MM-dd");
        }
        Attendance attendance = this.attendanceMapper.queryByStaffIdAndDate(id, sqlDate);
        if (attendance != null) {
            return Response.success(attendance);
        }
        return Response.error();
    }

    private int valueOrZero(Integer value) {
        return value == null ? 0 : value;
    }

    /**
     * 休假天数按工作日折算：法定节假日与周末不计，补班日（周末上班）计入。
     * 判定口径与请假额度折算、审批写入考勤保持同一套（DatetimeUtil.isWorkday）。
     */
    private void fillLeaveDays(Date start, Date end, List<Integer> staffIds,
                               Map<Integer, AttendanceMonthSummaryVO> summaryMap) {
        Map<Integer, Integer> leaveDays = new HashMap<>();
        for (AttendanceLeaveDateVO row : this.attendanceMapper.queryLeaveDatesByStaffIds(
                start, end, AttendanceStatusEnum.LEAVE.getCode(), staffIds)) {
            if (this.datetimeUtil.isWorkday(row.getAttendanceDate())) {
                leaveDays.merge(row.getStaffId(), 1, Integer::sum);
            }
        }
        leaveDays.forEach((staffId, days) -> {
            AttendanceMonthSummaryVO summary = summaryMap.get(staffId);
            if (summary != null) {
                summary.setLeaveDays(days);
            }
        });
    }

    /** 没有考勤记录时的兜底状态：周末与节假日显示休假，其余显示正常 */
    private AttendanceStatusEnum defaultStatus(Date date) {
        return DateUtil.isWeekend(date) || this.datetimeUtil.isHoliday(date)
                ? AttendanceStatusEnum.LEAVE
                : AttendanceStatusEnum.NORMAL;
    }

    /** 写入、更新考勤时状态不能为空：空状态会让列表矩阵取不到 message 而整体报错 */
    private String validateAttendance(Attendance attendance) {
        if (attendance == null || attendance.getStaffId() == null) {
            return "员工不能为空";
        }
        if (attendance.getAttendanceDate() == null) {
            return "考勤日期不能为空";
        }
        if (attendance.getStatus() == null) {
            return "考勤状态不能为空";
        }
        return null;
    }

    private void writeErrorResponse(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json;charset=utf-8");
        response.getWriter().write(JSON.toJSONString(Response.error(message)));
    }

    private Integer getCurrentOperatorId() {
        return securityUtil.getCurrentOperatorId();
    }

    // ==================== 异步导出处理器（供 FileTaskEngine 回调） ====================
    private class AttendanceExportProcessor implements ExportProcessor<AttendanceMonthVO> {

        @Override
        public Class<AttendanceMonthVO> getRowClass() {
            return AttendanceMonthVO.class;
        }

        @Override
        public IPage<AttendanceMonthVO> queryPage(int current, int pageSize, String queryParamsJson) {
            String month = parseMonth(queryParamsJson);
            DateTime dt = DateUtil.parse(month, "yyyyMM");
            Date rangeStart = dt.toSqlDate();
            Date rangeEnd = DateUtil.offsetMonth(dt, 1).toSqlDate();
            IPage<AttendanceMonthVO> page = new Page<>(current, pageSize);
            page = AttendanceService.this.attendanceMapper.queryAttendanceMonthVOPage(page);
            List<AttendanceMonthVO> list = page.getRecords();
            if (!list.isEmpty()) {
                List<Integer> staffIds = list.stream()
                        .map(AttendanceMonthVO::getStaffId)
                        .collect(Collectors.toList());
                Map<Integer, AttendanceMonthSummaryVO> summaryMap = AttendanceService.this.attendanceMapper
                        .queryMonthSummaryByStaffIds(rangeStart, rangeEnd, staffIds).stream()
                        .collect(Collectors.toMap(AttendanceMonthSummaryVO::getStaffId, item -> item));
                fillLeaveDays(rangeStart, rangeEnd, staffIds, summaryMap);
                for (AttendanceMonthVO vo : list) {
                    AttendanceMonthSummaryVO summary = summaryMap.get(vo.getStaffId());
                    vo.setLateTimes(summary == null ? 0 : valueOrZero(summary.getLateTimes()));
                    vo.setLeaveEarlyTimes(summary == null ? 0 : valueOrZero(summary.getLeaveEarlyTimes()));
                    vo.setAbsenteeismTimes(summary == null ? 0 : valueOrZero(summary.getAbsenteeismTimes()));
                    vo.setLeaveDays(summary == null ? 0 : valueOrZero(summary.getLeaveDays()));
                    vo.setTimeOffDays(summary == null ? 0 : valueOrZero(summary.getTimeOffDays()));
                }
            }
            return page;
        }

        private String parseMonth(String queryParamsJson) {
            String month = null;
            if (queryParamsJson != null && !queryParamsJson.isEmpty()) {
                try {
                    Map<String, Object> params = JSON.parseObject(queryParamsJson, Map.class);
                    Object value = params.get("month");
                    month = value == null ? null : value.toString();
                } catch (Exception e) {
                    // 参数 JSON 坏掉时退回当月，不让整个导出任务失败
                }
            }
            if (month == null || !MONTH_PATTERN.matcher(month).matches()) {
                return DateUtil.format(new java.util.Date(), "yyyyMM");
            }
            return month;
        }
    }
}
