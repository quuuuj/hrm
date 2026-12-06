package com.qiujie.overtime.controller;


import com.qiujie.common.dto.Response;
import com.qiujie.common.dto.ResponseDTO;
import com.qiujie.overtime.entity.StaffOvertime;
import com.qiujie.overtime.service.StaffOvertimeService;
import com.qiujie.staff.service.SecurityUtil;
import io.swagger.v3.oas.annotations.Operation;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;


/**
 *
 * @author qiujie
 * @since 2024-03-20
 */
@RestController
@RequestMapping("/staff-overtime")
public class StaffOvertimeController {
    @Autowired
    private StaffOvertimeService staffOvertimeService;

    @Autowired
    private SecurityUtil securityUtil;

    @Operation(summary = "新增")
    @PostMapping
    @PreAuthorize("hasAnyAuthority('performance:overtime:add')")
    public ResponseDTO add(@RequestBody StaffOvertime staffOvertime) {
        return this.staffOvertimeService.add(staffOvertime);
    }

    @Operation(summary = "逻辑删除")
    @DeleteMapping("/{id}")
    @PreAuthorize("hasAnyAuthority('performance:overtime:delete')")
    public ResponseDTO delete(@PathVariable Integer id) {
        return this.staffOvertimeService.delete(id);
    }

    @Operation(summary = "批量逻辑删除")
    @DeleteMapping("/batch/{ids}")
    @PreAuthorize("hasAnyAuthority('performance:overtime:delete')")
    public ResponseDTO deleteBatch(@PathVariable List<Integer> ids) {
        return this.staffOvertimeService.deleteBatch(ids);
    }

    @Operation(summary = "编辑更新")
    @PutMapping
    @PreAuthorize("hasAnyAuthority('performance:overtime:edit')")
    public ResponseDTO edit(@RequestBody StaffOvertime staffOvertime) {
        return this.staffOvertimeService.edit(staffOvertime);
    }

    @Operation(summary = "查询")
    @GetMapping("/{id}")
    @PreAuthorize("hasAnyAuthority('performance:overtime:query')")
    public ResponseDTO query(@PathVariable Integer id) {
        return this.staffOvertimeService.query(id);
    }

    @Operation(summary = "分页条件查询")
    @GetMapping
    @PreAuthorize("hasAnyAuthority('performance:overtime:list','performance:overtime:search')")
    public ResponseDTO list(@RequestParam(defaultValue = "1") Integer current, @RequestParam(defaultValue = "10") Integer size, String name, Integer deptId,String month) {
        return this.staffOvertimeService.list(current, size, name,deptId ,month);
    }

    @Operation(summary = "异步导入")
    @PostMapping("/import/task")
    @PreAuthorize("hasAnyAuthority('performance:overtime:import')")
    public ResponseDTO createImportTask(@RequestParam String uploadId) {
        return this.staffOvertimeService.createImportTask(uploadId);
    }

    @Operation(summary = "异步导出")
    @GetMapping("/export/task")
    @PreAuthorize("hasAnyAuthority('performance:overtime:export')")
    public ResponseDTO createExportTask(@RequestParam String month, @RequestParam String filename) {
        return this.staffOvertimeService.createExportTask(month, filename);
    }

    @Operation(summary = "查询")
    @GetMapping("/{id}/{date}")
    @PreAuthorize("hasAnyAuthority('performance:overtime:query')")
    public ResponseDTO queryByStaffIdAndDate(@PathVariable Integer id,@PathVariable String date) {
        return this.staffOvertimeService.queryByStaffIdAndDate(id,date);
    }


    @Operation(summary = "设置加班")
    @PostMapping("/set")
    @PreAuthorize("hasAnyAuthority('performance:overtime:set')")
    public ResponseDTO setOvertime(@RequestBody StaffOvertime staffOvertime) {
        return this.staffOvertimeService.setOvertime(staffOvertime);
    }

    @Operation(summary = "查询调休天数（本人可查，管理员可查他人）")
    @GetMapping("/time/off/{id}")
    public ResponseDTO queryTimeOffDaysByStaffId(@PathVariable Integer id) {
        // 调休余额是员工个人数据：本人可直接查，查他人需加班模块的查看权限
        Integer currentStaffId = securityUtil.getCurrentOperatorId();
        boolean self = currentStaffId != null && currentStaffId.equals(id);
        if (!self && !securityUtil.hasAuthority("performance:overtime:list")) {
            return Response.error(1300, "无权限查看他人调休余额");
        }
        return this.staffOvertimeService.queryTimeOffDaysByStaffId(id);
    }

}

