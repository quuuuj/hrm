package com.qiujie.leave.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.qiujie.leave.entity.Leave;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;

/**
 * <p>
 * 请假表 Mapper 接口
 * </p>
 *
 * @author qiujie
 * @since 2022-03-27
 */

public interface LeaveMapper extends BaseMapper<Leave> {

    /**
     * 按「部门 + 假期类型」写入设置：存在则覆盖，不存在则新增。
     * 依赖唯一索引 uk_leave_dept_type，避免「先 update 失败再 save」在并发或连点时插入重复行。
     */
    @Insert("INSERT INTO att_leave (dept_id, type_num, days, status, remark, is_deleted) "
            + "VALUES (#{leave.deptId}, #{leave.typeNum.code}, #{leave.days}, #{leave.status}, "
            + "#{leave.remark}, 0) "
            + "ON DUPLICATE KEY UPDATE days = VALUES(days), status = VALUES(status), "
            + "remark = VALUES(remark), is_deleted = 0, update_time = CURRENT_TIMESTAMP")
    int upsert(@Param("leave") Leave leave);

}
