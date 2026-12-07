package com.qiujie.insurance.controller;

import com.qiujie.insurance.service.InsuranceService;
import com.qiujie.insurance.entity.Insurance;

import com.qiujie.common.dto.ResponseDTO;
import io.swagger.v3.oas.annotations.Operation;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;


/**
 * <p>
 * 前端控制器
 * </p>
 *
 * @author qiujie
 * @since 2022-03-23
 */
@RestController
@RequestMapping("/insurance")
public class InsuranceController {
    @Autowired
    private InsuranceService insuranceService;

    @Operation(summary = "查询")
    @GetMapping("/{id}")
    @PreAuthorize("hasAnyAuthority('money:insurance:list','money:insurance:search','money:insurance:set','money:salary:list','money:salary:search','money:salary:set')")
    public ResponseDTO query(@PathVariable Integer id) {
        return this.insuranceService.query(id);
    }

    @Operation(summary = "查询")
    @GetMapping("/staff/{id}")
    @PreAuthorize("hasAnyAuthority('money:insurance:list','money:insurance:search','money:insurance:set','money:salary:list','money:salary:search','money:salary:set')")
    public ResponseDTO queryByStaffId(@PathVariable Integer id) {
        return this.insuranceService.queryByStaffId(id);
    }

    @Operation(summary = "多条件分页查询")
    @GetMapping
    @PreAuthorize("hasAnyAuthority('money:insurance:list','money:insurance:search')")
    public ResponseDTO list(@RequestParam(defaultValue = "1") Integer current, @RequestParam(defaultValue = "10") Integer size, String name, Integer deptId){
        return this.insuranceService.list(current, size, name,deptId);
    }

    @Operation(summary = "数据导出接口")
    @GetMapping("/export/{filename}")
    @PreAuthorize("hasAnyAuthority('money:insurance:export')")
    public void export(HttpServletResponse response,@PathVariable  String filename) throws IOException {
         this.insuranceService.export(response,filename);
    }

    @Operation(summary = "数据导入接口")
    @PostMapping("/import")
    @PreAuthorize("hasAnyAuthority('money:insurance:import')")
    public ResponseDTO imp(MultipartFile file) throws IOException {
        return this.insuranceService.imp(file);
    }

    @Operation(summary = "为员工设置社保")
    @PostMapping("/set")
    @PreAuthorize("hasAnyAuthority('money:insurance:set')")
    public ResponseDTO setInsurance(@RequestBody Insurance insurance) {
        return this.insuranceService.setInsurance(insurance);
    }
}

