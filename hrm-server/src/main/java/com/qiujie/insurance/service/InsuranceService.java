package com.qiujie.insurance.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.qiujie.city.entity.City;
import com.qiujie.city.mapper.CityMapper;
import com.qiujie.common.dto.Response;
import com.qiujie.common.dto.ResponseDTO;
import com.qiujie.common.enums.BusinessStatusEnum;
import com.qiujie.insurance.dto.InsuranceImportRow;
import com.qiujie.insurance.entity.Insurance;
import com.qiujie.insurance.mapper.InsuranceMapper;
import com.qiujie.insurance.util.InsuranceUtil;
import com.qiujie.insurance.vo.StaffInsuranceVO;
import com.qiujie.security.ServiceException;
import com.qiujie.staff.entity.Staff;
import com.qiujie.staff.mapper.StaffMapper;
import com.qiujie.util.EasyExcelUtil;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * <p>
 * 服务类
 * </p>
 *
 * @author qiujie
 * @since 2022-03-23
 */
@Service
public class InsuranceService extends ServiceImpl<InsuranceMapper, Insurance> {

    /** 单次导入最多回报的错误条数，避免整表报错时响应体过长 */
    private static final int MAX_ERROR_DETAILS = 10;

    @Autowired
    private InsuranceMapper insuranceMapper;

    @Autowired
    private CityMapper cityMapper;

    @Autowired
    private StaffMapper staffMapper;

    public ResponseDTO query(Integer id) {
        Insurance insurance = getById(id);
        if (insurance != null) {
            return Response.success(insurance);
        }
        return Response.error();
    }


    public ResponseDTO list(Integer current, Integer size,  String name, Integer deptId) {
        if(name == null){
            name = "";
        }
        IPage<StaffInsuranceVO> config = new Page<>(current, size);
        IPage<StaffInsuranceVO> page;
        if(deptId == null) {
            page = this.insuranceMapper.listStaffInsuranceVO(config, name);
        }else{
            page = this.insuranceMapper.listStaffDeptInsuranceVO(config, name,deptId);
        }
        // 将响应数据填充到map中
        Map map = new HashMap();
        map.put("pages", page.getPages());
        map.put("total", page.getTotal());
        map.put("list", page.getRecords());
        return Response.success(map);
    }

    /**
     * 数据导出
     *
     * @param response
     * @return
     */
    public void export(HttpServletResponse response,String filename) throws IOException {
        List<StaffInsuranceVO> list = this.insuranceMapper.queryStaffInsuranceVO();
        EasyExcelUtil.write(response, list, filename, StaffInsuranceVO.class);
    }

    /**
     * 数据导入：按表头名读取，逐行校验，合法行幂等写入。
     * <p>
     * 与「全部成功或全部失败」不同，单行有问题只跳过该行并把行号回报给用户——
     * 五险一金动辄几十上百人，因一行填错就要求整表重填不现实。因此本方法不加事务
     * 在失败时回滚：部分写入是预期结果，响应里会给出成功与失败条数。
     * </p>
     */
    public ResponseDTO imp(MultipartFile file) {
        List<InsuranceImportRow> rows;
        try {
            rows = EasyExcelUtil.readWithHeadCheck(file.getInputStream(),
                    InsuranceImportRow.class, InsuranceImportRow.REQUIRED_HEADS);
        } catch (IllegalArgumentException e) {
            throw new ServiceException(BusinessStatusEnum.DATA_IMPORT_ERROR.getCode(), "导入失败：" + e.getMessage());
        } catch (IOException e) {
            throw new ServiceException(BusinessStatusEnum.FILE_READ_ERROR.getCode(), "导入失败：文件读取失败");
        }

        // 预取城市与员工，避免逐行查库
        Map<String, City> cityByName = cityMapper.selectList(null).stream()
                .collect(Collectors.toMap(City::getName, item -> item, (left, right) -> left));
        Map<String, Staff> staffByCode = loadStaff(rows);

        int successCount = 0;
        List<String> errors = new ArrayList<>();
        String firstError = null;
        Set<Integer> seenStaffIds = new HashSet<>();
        for (InsuranceImportRow row : rows) {
            int rowNum = row.getRowNum() == null ? 0 : row.getRowNum();
            Insurance insurance = new Insurance();
            String error = toInsurance(row, cityByName, staffByCode, seenStaffIds, insurance);
            if (error != null) {
                if (firstError == null) {
                    firstError = error;
                }
                errors.add("第 " + rowNum + " 行：" + error);
                continue;
            }
            try {
                this.insuranceMapper.upsert(insurance);
                successCount++;
            } catch (RuntimeException e) {
                if (firstError == null) {
                    firstError = "写入失败";
                }
                errors.add("第 " + rowNum + " 行：写入失败");
            }
        }

        if (successCount == 0 && errors.isEmpty()) {
            throw new ServiceException(BusinessStatusEnum.DATA_IMPORT_ERROR.getCode(),
                    "导入失败：表格中没有可导入的数据");
        }
        if (successCount == 0) {
            throw new ServiceException(BusinessStatusEnum.DATA_IMPORT_ERROR.getCode(),
                    "导入失败：" + firstError + (errors.size() > 1 ? "（共 " + errors.size() + " 行有误）" : ""));
        }
        Map<String, Object> result = new HashMap<>();
        result.put("successCount", successCount);
        result.put("failedCount", errors.size());
        result.put("errors", errors.size() > MAX_ERROR_DETAILS ? errors.subList(0, MAX_ERROR_DETAILS) : errors);
        return Response.success(result);
    }

    /**
     * 为员工设置社保：同一员工只保留一行，已有记录（含逻辑删除的）由 upsert 覆盖。
     * <p>
     * 缴费额一律由服务端按参保城市比例与录入基数重算，不信任前端传来的金额。
     * </p>
     */
    public ResponseDTO setInsurance(Insurance insurance) {
        String error = prepare(insurance);
        if (error != null) {
            return Response.error(error);
        }
        this.insuranceMapper.upsert(insurance);
        return Response.success(BusinessStatusEnum.SUCCESS);
    }

    public ResponseDTO queryByStaffId(Integer id) {
        // 用 list 取首行而不是 getOne：线上库在补唯一索引之前可能存在历史重复行，
        // getOne 遇到两行会直接抛异常，列表页与薪资弹窗都会失效
        List<Insurance> list = list(new QueryWrapper<Insurance>().eq("staff_id", id).orderByAsc("id"));
        if (list.isEmpty()) {
            return Response.error();
        }
        return Response.success(list.get(0));
    }

    /**
     * 写入前的公共校验：员工与城市必须存在，基数与比例必须合法，缴费额按城市配置重算。
     *
     * @return 第一条不满足的规则，通过返回 null（此时入参已被补全与重算）
     */
    private String prepare(Insurance insurance) {
        if (insurance == null || insurance.getStaffId() == null) {
            return "员工不能为空";
        }
        if (staffMapper.selectById(insurance.getStaffId()) == null) {
            return "员工不存在";
        }
        if (insurance.getCityId() == null) {
            return "参保城市不能为空";
        }
        City city = cityMapper.selectById(insurance.getCityId());
        if (city == null) {
            return "参保城市不存在";
        }
        String error = InsuranceUtil.validate(insurance, city);
        if (error != null) {
            return error;
        }
        InsuranceUtil.applyPayroll(insurance, city);
        return null;
    }

    /** 预取导入行涉及的员工，按工号索引；工号由系统生成且唯一 */
    private Map<String, Staff> loadStaff(List<InsuranceImportRow> rows) {
        Set<String> codes = new HashSet<>();
        for (InsuranceImportRow row : rows) {
            String code = trimToNull(row.getCode());
            if (code != null) {
                codes.add(code);
            }
        }
        if (codes.isEmpty()) {
            return new HashMap<>();
        }
        return staffMapper.selectList(new QueryWrapper<Staff>().in("code", codes)).stream()
                .collect(Collectors.toMap(Staff::getCode, item -> item, (left, right) -> left));
    }

    /**
     * 行级校验与转换。
     *
     * @return 错误原因，通过时返回 null 并填充 {@code insurance}
     */
    private String toInsurance(InsuranceImportRow row, Map<String, City> cityByName,
                               Map<String, Staff> staffByCode, Set<Integer> seenStaffIds,
                               Insurance insurance) {
        String code = trimToNull(row.getCode());
        if (code == null) {
            return "员工工号不能为空";
        }
        Staff staff = staffByCode.get(code);
        if (staff == null) {
            return "员工不存在（工号=" + code + "）";
        }
        Integer staffId = staff.getId();
        // 只在整行校验通过后才登记，否则一行有别的错也会把该员工占住，
        // 后面同员工的正确行会被误报成「重复出现」
        if (seenStaffIds.contains(staffId)) {
            return "同一员工在文件中重复出现";
        }
        String cityName = trimToNull(row.getCityName());
        City city = cityName == null ? null : cityByName.get(cityName);
        if (city == null) {
            return "参保城市不存在：" + (cityName == null ? "（空）" : cityName);
        }
        BigDecimal socialBase = parseDecimal(row.getSocialBase());
        if (socialBase == null) {
            return "社保基数不能为空且必须是数字";
        }
        BigDecimal houseBase = parseDecimal(row.getHouseBase());
        if (houseBase == null) {
            return "公积金基数不能为空且必须是数字";
        }
        BigDecimal perHouseRate = parseDecimal(row.getPerHouseRate());
        if (perHouseRate == null) {
            return "公积金个人缴纳比例不能为空且必须是数字";
        }
        BigDecimal comHouseRate = parseDecimal(row.getComHouseRate());
        if (comHouseRate == null) {
            return "公积金企业缴纳比例不能为空且必须是数字";
        }
        BigDecimal comInjuryRate = parseDecimal(row.getComInjuryRate());
        if (comInjuryRate == null) {
            // 工伤比例允许留空，缺省按城市推荐值 0.019 处理
            comInjuryRate = new BigDecimal("0.019");
        }

        insurance.setStaffId(staffId);
        insurance.setCityId(city.getId());
        insurance.setSocialBase(socialBase);
        insurance.setHouseBase(houseBase);
        insurance.setPerHouseRate(perHouseRate);
        insurance.setComHouseRate(comHouseRate);
        insurance.setComInjuryRate(comInjuryRate);
        insurance.setSocialRemark(trimToNull(row.getSocialRemark()));
        insurance.setHouseRemark(trimToNull(row.getHouseRemark()));

        String error = InsuranceUtil.validate(insurance, city);
        if (error != null) {
            return error;
        }
        InsuranceUtil.applyPayroll(insurance, city);
        seenStaffIds.add(staffId);
        return null;
    }

    private static BigDecimal parseDecimal(String value) {
        String text = trimToNull(value);
        if (text == null) {
            return null;
        }
        try {
            return new BigDecimal(text);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String trimToNull(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        return value.trim();
    }
}
