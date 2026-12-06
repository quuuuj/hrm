package com.qiujie.leave.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.qiujie.leave.entity.StaffLeave;
import com.qiujie.leave.vo.StaffLeaveVO;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * <p>
 * Mapper 接口
 * </p>
 *
 * @author qiujie
 * @since 2022-04-05
 */
public interface StaffLeaveMapper extends BaseMapper<StaffLeave> {


    @Select("select * from att_staff_leave where is_deleted = 0 and staff_id = #{id} order by create_time desc")
    IPage<StaffLeave> listStaffLeaveByStaffId(IPage<StaffLeave> config, @Param("id") Integer id);

    /**
     * 查询组任务以及个人任务
     *
     * @param config
     * @param name
     * @param deptId
     * @param ids
     * @return
     */
    @Select("<script> " +
                "select asl.*,ss.code,ss.name ,ss.phone,sd.name dept_name from att_staff_leave asl inner join sys_staff ss on asl.staff_id = ss.id " +
                "inner join sys_dept sd on ss.dept_id = sd.id " +
                "where asl.is_deleted = 0 and asl.status in (0,4) " +
                "<if test= 'name != null'>" +
                    "and ss.name like concat('%',#{name},'%')" +
                "</if>" +
                "<if test= 'deptId != null'>" +
                    "and ss.dept_id = #{deptId}" +
                "</if>" +
                "<choose>" +
                    "<when test='ids != null and ids.size > 0' >" +
                        "and asl.id in <foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach> " +
                    "</when> " +
                    "<otherwise>" +
                        "and 1 != 1" +
                    "</otherwise>" +
                "</choose>" +
            "</script>")
    IPage<StaffLeaveVO> listStaffLeaveVO(IPage<StaffLeaveVO> config, @Param("name") String name, @Param("deptId") Integer deptId, @Param("ids") List<Integer> ids);

    /**
     * 查询全部请假记录（含员工姓名、部门、电话），用于导出。
     *
     * <p>导出不做分页，也不按审批台的流程任务过滤：审批台只展示待处理与审核中的单据，
     * 而导出是归档用途，需覆盖已通过、已驳回、已撤销的记录。查询不取员工工号，
     * 导出文件不包含该列。</p>
     *
     * <p>员工与部门用左连接：员工被物理删除时姓名列为空，但记录仍留在导出结果中，
     * 不会因为关联不上而静默丢行。</p>
     *
     * @return 请假记录列表，按申请时间倒序
     */
    @Select("select asl.*, ss.name, ss.phone, sd.name dept_name from att_staff_leave asl " +
            "left join sys_staff ss on asl.staff_id = ss.id " +
            "left join sys_dept sd on ss.dept_id = sd.id " +
            "where asl.is_deleted = 0 order by asl.create_time desc")
    List<StaffLeaveVO> listAllStaffLeaveVO();

}
