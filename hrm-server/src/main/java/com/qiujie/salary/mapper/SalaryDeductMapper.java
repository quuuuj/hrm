package com.qiujie.salary.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.qiujie.salary.entity.SalaryDeduct;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;

/**
 * <p>
 * 工资扣除表 Mapper 接口
 * </p>
 *
 * @author qiujie
 * @since 2022-03-27
 */


public interface SalaryDeductMapper extends BaseMapper<SalaryDeduct> {

    /**
     * 按「部门 + 扣款类型」写入设置：存在则覆盖，不存在则新增。
     * 依赖唯一索引 uk_salary_deduct_dept_type，避免「先 update 失败再 save」在并发或连点时插入重复行。
     */
    @Insert("INSERT INTO sal_salary_deduct (dept_id, type_num, deduct, remark, is_deleted) "
            + "VALUES (#{deduct.deptId}, #{deduct.typeNum.code}, #{deduct.deduct}, #{deduct.remark}, 0) "
            + "ON DUPLICATE KEY UPDATE deduct = VALUES(deduct), remark = VALUES(remark), "
            + "is_deleted = 0, update_time = CURRENT_TIMESTAMP")
    int upsert(@Param("deduct") SalaryDeduct salaryDeduct);

}
