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
     * <p>
     * {@code bonus} 列是 {@code NOT NULL DEFAULT 0}，但默认值只在「插入时省略该列」生效：
     * 前端未填奖金时这里会显式传 Null，MySQL 直接以 1068/1048 拒绝，且连带整条保存失败。
     * 因此写入前用 {@code COALESCE} 兜底为 0——「没填奖金」就是要 0，而不是拒绝保存。
     * </p>
     */
    @Insert("INSERT INTO att_overtime (dept_id, type_num, salary_multiple, bonus, count_type, is_time_off, remark, is_deleted) "
            + "VALUES (#{overtime.deptId}, #{overtime.typeNum.code}, #{overtime.salaryMultiple}, "
            + "COALESCE(#{overtime.bonus}, 0), "
            + "#{overtime.countType}, #{overtime.timeOffFlag}, #{overtime.remark}, 0) "
            + "ON DUPLICATE KEY UPDATE salary_multiple = VALUES(salary_multiple), bonus = VALUES(bonus), "
            + "count_type = VALUES(count_type), is_time_off = VALUES(is_time_off), "
            + "remark = VALUES(remark), is_deleted = 0, update_time = CURRENT_TIMESTAMP")
    int upsert(@Param("overtime") Overtime overtime);

}
