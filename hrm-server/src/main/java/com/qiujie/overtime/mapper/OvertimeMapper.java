package com.qiujie.overtime.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.qiujie.overtime.entity.Overtime;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;

/**
 * <p>
 * 加班表 Mapper 接口
 * </p>
 *
 * @author qiujie
 * @since 2022-03-28
 */

public interface OvertimeMapper extends BaseMapper<Overtime> {

    /**
     * 按「部门 + 加班类型」写入设置：存在则覆盖，不存在则新增。
     * 依赖唯一索引 uk_overtime_dept_type，避免「先 update 失败再 save」在并发或连点时插入重复行。
     */
    @Insert("INSERT INTO att_overtime (dept_id, type_num, salary_multiple, bonus, count_type, is_time_off, remark, is_deleted) "
            + "VALUES (#{overtime.deptId}, #{overtime.typeNum.code}, #{overtime.salaryMultiple}, #{overtime.bonus}, "
            + "#{overtime.countType}, #{overtime.timeOffFlag}, #{overtime.remark}, 0) "
            + "ON DUPLICATE KEY UPDATE salary_multiple = VALUES(salary_multiple), bonus = VALUES(bonus), "
            + "count_type = VALUES(count_type), is_time_off = VALUES(is_time_off), "
            + "remark = VALUES(remark), is_deleted = 0, update_time = CURRENT_TIMESTAMP")
    int upsert(@Param("overtime") Overtime overtime);

}
