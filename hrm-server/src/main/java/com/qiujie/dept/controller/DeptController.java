package com.qiujie.dept.controller;

import com.qiujie.dept.entity.Dept;
import com.qiujie.common.dto.ResponseDTO;
import com.qiujie.dept.service.DeptService;
import io.swagger.v3.oas.annotations.Operation;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;


/**
 * <p>
 * 前端控制器
 * </p>
 *
 * @author qiujie
 * @since 2022-03-07
 */
@RestController
@RequestMapping("/dept")
public class DeptController {
    @Autowired
    private DeptService deptService;

    @Operation(summary = "新增")
    @PostMapping
    @PreAuthorize("hasAnyAuthority('system:dept:add')")
    public ResponseDTO add(@RequestBody Dept dept) {
        return this.deptService.add(dept);
    }

    @Operation(summary = "逻辑删除")
    @DeleteMapping("/{id}")
    @PreAuthorize("hasAnyAuthority('system:dept:delete')")
    public ResponseDTO delete(@PathVariable Integer id) {
        return this.deptService.delete(id);
    }

    @Operation(summary = "批量逻辑删除")
    @DeleteMapping("/batch/{ids}")
    @PreAuthorize("hasAnyAuthority('system:dept:delete')")
    public ResponseDTO deleteBatch(@PathVariable List<Integer> ids) {
        return this.deptService.deleteBatch(ids);
    }

    @Operation(summary = "编辑更新")
    @PutMapping
    @PreAuthorize("hasAnyAuthority('system:dept:edit')")
    public ResponseDTO edit(@RequestBody Dept dept) {
        return this.deptService.edit(dept);
    }

    @Operation(summary = "查询")
    @GetMapping("/{id}")
    public ResponseDTO query(@PathVariable Integer id) {
        return this.deptService.query(id);
    }

    @Operation(summary = "查询所有")
    @GetMapping("/all")
    public ResponseDTO queryAll(){
        return this.deptService.queryAll();
    }

    @Operation(summary = "条件查询")
    @GetMapping
    @PreAuthorize("hasAnyAuthority('system:dept:list','system:dept:search')")
    public ResponseDTO list(@RequestParam(defaultValue = "1") Integer current, @RequestParam(defaultValue = "10") Integer size, String name) {
        return this.deptService.list(current, size, name);
    }

}

