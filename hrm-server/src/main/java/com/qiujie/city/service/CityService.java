package com.qiujie.city.service;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import jakarta.servlet.http.HttpServletResponse;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.qiujie.city.dto.CityImportRow;
import com.qiujie.common.dto.Response;
import com.qiujie.common.dto.ResponseDTO;
import com.qiujie.common.enums.BusinessStatusEnum;
import com.qiujie.city.entity.City;
import com.qiujie.city.mapper.CityMapper;
import com.qiujie.security.ServiceException;
import com.qiujie.util.EasyExcelUtil;


/**
 * <p>
 * 服务类
 * </p>
 *
 * @author qiujie
 * @since 2022-03-23
 */
@Service
public class CityService extends ServiceImpl<CityMapper, City> {

    /** 单次导入最多回报的错误条数 */
    private static final int MAX_ERROR_DETAILS = 10;

    /** 社保基数上限 = 平均月工资 × 3，下限 = 平均月工资 × 0.6；与前端自动计算一致 */
    private static final BigDecimal UPPER_FACTOR = new BigDecimal("3");
    private static final BigDecimal LOWER_FACTOR = new BigDecimal("0.6");

    public ResponseDTO add(City city) {
        String error = validate(city, null);
        if (error != null) {
            return Response.error(error);
        }
        fillBaseLimits(city);
        if (save(city)) {
            return Response.success();
        }
        return Response.error();
    }

    public ResponseDTO delete(Integer id) {
        long referenced = getBaseMapper().countActiveInsurance(id);
        if (referenced > 0) {
            return Response.error("该城市已被 " + referenced + " 名员工参保，不能删除");
        }
        if (removeById(id)) {
            return Response.success();
        }
        return Response.error();
    }

    @Transactional(rollbackFor = Exception.class)
    public ResponseDTO deleteBatch(List<Integer> ids) {
        for (Integer id : ids) {
            long referenced = getBaseMapper().countActiveInsurance(id);
            if (referenced > 0) {
                City city = getById(id);
                return Response.error("「" + (city == null ? id : city.getName()) + "」已被 "
                        + referenced + " 名员工参保，不能删除");
            }
        }
        if (removeBatchByIds(ids)) {
            return Response.success();
        }
        return Response.error();
    }


    public ResponseDTO edit(City city) {
        if (city.getId() == null) {
            return Response.error("城市id不能为空");
        }
        String error = validate(city, city.getId());
        if (error != null) {
            return Response.error(error);
        }
        fillBaseLimits(city);
        if (updateById(city)) {
            return Response.success();
        }
        return Response.error();
    }


    public ResponseDTO query(Integer id) {
        City city = getById(id);
        if (city != null) {
            return Response.success(city);
        }
        return Response.error();
    }

    public ResponseDTO queryAll() {
        List<City> list = list();
        return Response.success(list);
    }


    public ResponseDTO list(Integer current, Integer size, String name) {
        IPage<City> config = new Page<>(current, size);
        QueryWrapper<City> wrapper = null;
        if (StringUtils.hasText(name)) {
            wrapper = new QueryWrapper<>();
            wrapper.like("name", name);
        }
        IPage<City> page = page(config, wrapper);
        // 将响应数据填充到map中
        Map map = new HashMap();
        map.put("pages", page.getPages());
        map.put("total", page.getTotal());
        map.put("list", page.getRecords());
        return Response.success(map);
    }

    /**
     * 数据导出：字段与导入表头一致，导出的文件改完可直接导回。
     *
     * @param response
     * @return
     */
    public void export(HttpServletResponse response,String filename) throws IOException {
        List<City> list = list();
        EasyExcelUtil.write(response, list, filename, City.class);
    }

    /**
     * 数据导入：按表头名读取，逐行校验，合法行写入。
     * <p>
     * 单行有问题只跳过该行并回报行号，不整表回滚——城市是低频配置表，
     * 但一次录入多个城市时因一行写错就全部重来同样不合理。基数上下限由月工资推导，不接受文件值。
     * </p>
     */
    public ResponseDTO imp(MultipartFile file) {
        List<CityImportRow> rows;
        try {
            rows = EasyExcelUtil.readWithHeadCheck(file.getInputStream(),
                    CityImportRow.class, CityImportRow.REQUIRED_HEADS);
        } catch (IllegalArgumentException e) {
            throw new ServiceException(BusinessStatusEnum.DATA_IMPORT_ERROR.getCode(), "导入失败：" + e.getMessage());
        } catch (IOException e) {
            throw new ServiceException(BusinessStatusEnum.FILE_READ_ERROR.getCode(), "导入失败：文件读取失败");
        }

        int successCount = 0;
        List<String> errors = new ArrayList<>();
        String firstError = null;
        for (CityImportRow row : rows) {
            int rowNum = row.getRowNum() == null ? 0 : row.getRowNum();
            City city = new City();
            String error = toCity(row, city);
            if (error != null) {
                if (firstError == null) {
                    firstError = error;
                }
                errors.add("第 " + rowNum + " 行：" + error);
                continue;
            }
            try {
                save(city);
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

    /** 行级校验与转换，返回错误原因，通过时返回 null */
    private String toCity(CityImportRow row, City city) {
        city.setName(trimToNull(row.getName()));
        city.setAverageSalary(parseDecimal(row.getAverageSalary()));
        city.setLowerSalary(parseDecimal(row.getLowerSalary()));
        city.setPerPensionRate(parseDecimal(row.getPerPensionRate()));
        city.setComPensionRate(parseDecimal(row.getComPensionRate()));
        city.setPerMedicalRate(parseDecimal(row.getPerMedicalRate()));
        city.setComMedicalRate(parseDecimal(row.getComMedicalRate()));
        city.setPerUnemploymentRate(parseDecimal(row.getPerUnemploymentRate()));
        city.setComUnemploymentRate(parseDecimal(row.getComUnemploymentRate()));
        city.setComMaternityRate(parseDecimal(row.getComMaternityRate()));
        city.setRemark(trimToNull(row.getRemark()));
        String error = validate(city, null);
        if (error != null) {
            return error;
        }
        fillBaseLimits(city);
        return null;
    }

    /**
     * 新增与编辑共用的校验：城市名必填且不与已有城市重名，月工资与各项比例必填且取值合法。
     *
     * @param excludeId 编辑时传自身 id，新增传 null
     * @return 第一条不满足的规则，通过返回 null
     */
    private String validate(City city, Integer excludeId) {
        if (!StringUtils.hasText(city.getName())) {
            return "城市名称不能为空";
        }
        if (city.getName().trim().length() > 20) {
            return "城市名称超过 20 个字符";
        }
        city.setName(city.getName().trim());
        if (getBaseMapper().countByName(city.getName(), excludeId) > 0) {
            return "已存在名为「" + city.getName() + "」的城市";
        }
        if (city.getAverageSalary() == null) {
            return "职工上年度平均月工资不能为空";
        }
        if (city.getLowerSalary() == null) {
            return "职工上年度最低月工资不能为空";
        }
        if (city.getAverageSalary().signum() < 0 || city.getLowerSalary().signum() < 0) {
            return "月工资不能为负数";
        }
        if (city.getAverageSalary().compareTo(city.getLowerSalary()) < 0) {
            return "平均月工资不能低于最低月工资";
        }
        Map<String, BigDecimal> rates = new HashMap<>();
        rates.put("养老保险个人缴费比例", city.getPerPensionRate());
        rates.put("养老保险企业缴费比例", city.getComPensionRate());
        rates.put("医疗保险个人缴费比例", city.getPerMedicalRate());
        rates.put("医疗保险企业缴费比例", city.getComMedicalRate());
        rates.put("失业保险个人缴费比例", city.getPerUnemploymentRate());
        rates.put("失业保险企业缴费比例", city.getComUnemploymentRate());
        rates.put("生育保险企业缴费比例", city.getComMaternityRate());
        for (Map.Entry<String, BigDecimal> entry : rates.entrySet()) {
            if (entry.getValue() == null) {
                return entry.getKey() + "不能为空";
            }
            if (entry.getValue().signum() < 0 || entry.getValue().compareTo(BigDecimal.ONE) > 0) {
                return entry.getKey() + "应在 0 ~ 1 之间";
            }
        }
        return null;
    }

    /**
     * 由月工资推导基数上下限：社保上限 = 平均 × 3，社保下限 = 平均 × 0.6，
     * 公积金上限 = 平均 × 3，公积金下限 = 最低月工资。与前端弹窗的自动计算保持一致。
     */
    private void fillBaseLimits(City city) {
        BigDecimal average = city.getAverageSalary();
        city.setSocUpperLimit(average.multiply(UPPER_FACTOR).setScale(3, RoundingMode.HALF_UP));
        city.setSocLowerLimit(average.multiply(LOWER_FACTOR).setScale(3, RoundingMode.HALF_UP));
        city.setHouUpperLimit(average.multiply(UPPER_FACTOR).setScale(3, RoundingMode.HALF_UP));
        city.setHouLowerLimit(city.getLowerSalary());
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
