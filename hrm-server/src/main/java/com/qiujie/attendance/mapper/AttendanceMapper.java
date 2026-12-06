package com.qiujie.attendance.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.qiujie.attendance.entity.Attendance;
import com.qiujie.attendance.vo.AttendanceLeaveDateVO;
import com.qiujie.attendance.vo.AttendanceMonthSummaryVO;
import com.qiujie.attendance.vo.AttendanceMonthVO;
import com.qiujie.attendance.vo.StaffAttendanceVO;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.sql.Date;
import java.util.Collection;
import java.util.List;

public interface AttendanceMapper extends BaseMapper<Attendance> {

    @Select("select * from att_attendance where is_deleted = 0 and staff_id = #{id} and attendance_date = #{day}")
    Attendance queryByStaffIdAndDate(@Param("id") Integer id, @Param("day") Date day);

    @Select("select ss.id staff_id,ss.dept_id,ss.code,ss.name,ss.phone,ss.address,sd.name dept_name from sys_staff ss inner join sys_dept sd on ss.dept_id = sd.id " +
            "where ss.is_deleted = 0 and ss.name like concat('%',#{name},'%')")
    IPage<StaffAttendanceVO> listStaffAttendanceVO(IPage<StaffAttendanceVO> config, @Param("name") String name);

    @Select("select ss.id staff_id,ss.dept_id,ss.code,ss.name,ss.phone,ss.address,sd.name dept_name from sys_staff ss inner join sys_dept sd on ss.dept_id = sd.id " +
            "where ss.is_deleted = 0 and ss.dept_id = #{deptId} and ss.name like concat('%',#{name},'%')")
    IPage<StaffAttendanceVO> listStaffDeptAttendanceVO(IPage<StaffAttendanceVO> config, @Param("name") String name, @Param("deptId") Integer deptId);

    @Select("select ss.id staff_id,ss.dept_id,ss.code,ss.name,ss.phone,ss.address,sd.name dept_name from sys_staff ss inner join sys_dept sd on ss.dept_id = sd.id where ss.is_deleted = 0")
    IPage<AttendanceMonthVO> queryAttendanceMonthVOPage(IPage<AttendanceMonthVO> page);

    @Select("<script><![CDATA[select count(*) from att_attendance where is_deleted = 0 and staff_id = #{id} and status = #{status} and attendance_date >= #{start} and attendance_date < #{end}]]></script>")
    Integer countTimes(@Param("id") Integer id, @Param("status") Integer status,
                       @Param("start") Date start, @Param("end") Date end);

    @Select("<script><![CDATA[select attendance_date from att_attendance where is_deleted = 0 and staff_id = #{id} and status=#{status} and attendance_date >= #{start} and attendance_date < #{end}]]></script>")
    List<Date> queryLeaveDate(@Param("id") Integer id, @Param("status") Integer status,
                              @Param("start") Date start, @Param("end") Date end);

    @Select({
            "<script>",
            "select * from att_attendance",
            "where is_deleted = 0",
            "and staff_id in",
            "<foreach collection='staffIds' item='staffId' open='(' separator=',' close=')'>",
            "#{staffId}",
            "</foreach>",
            "and attendance_date in",
            "<foreach collection='dates' item='date' open='(' separator=',' close=')'>",
            "#{date}",
            "</foreach>",
            "</script>"
    })
    List<Attendance> queryByStaffIdsAndDates(@Param("staffIds") Collection<Integer> staffIds,
                                             @Param("dates") Collection<Date> dates);

    /**
     * 按 (staff_id, attendance_date) 唯一键幂等写入。
     * 冲突时覆盖打卡时间与状态，并把逻辑删除的行恢复为未删除。
     */
    @Insert("<script>" +
            "INSERT INTO att_attendance " +
            "(staff_id, mor_start_time, mor_end_time, aft_start_time, aft_end_time, attendance_date, status, is_deleted) VALUES " +
            "<foreach collection='list' item='item' separator=','>" +
            "(#{item.staffId}, #{item.morStartTime}, #{item.morEndTime}, #{item.aftStartTime}, " +
            "#{item.aftEndTime}, #{item.attendanceDate}, #{item.status.code}, 0)" +
            "</foreach> " +
            "ON DUPLICATE KEY UPDATE " +
            "mor_start_time = VALUES(mor_start_time), " +
            "mor_end_time = VALUES(mor_end_time), " +
            "aft_start_time = VALUES(aft_start_time), " +
            "aft_end_time = VALUES(aft_end_time), " +
            "status = VALUES(status), " +
            "is_deleted = 0" +
            "</script>")
    int upsertBatch(@Param("list") List<Attendance> list);

    /**
     * 单行幂等写入，语义与 {@link #upsertBatch} 一致。
     * 例外是未传的时间与备注用 COALESCE 保留原值——等价于原先「只更新非空字段」的行为，
     * 避免修改状态时把已有打卡时间冲成 NULL。
     */
    @Insert("INSERT INTO att_attendance " +
            "(staff_id, mor_start_time, mor_end_time, aft_start_time, aft_end_time, attendance_date, status, remark, is_deleted) " +
            "VALUES (#{item.staffId}, #{item.morStartTime}, #{item.morEndTime}, #{item.aftStartTime}, " +
            "#{item.aftEndTime}, #{item.attendanceDate}, #{item.status.code}, #{item.remark}, 0) " +
            "ON DUPLICATE KEY UPDATE " +
            "mor_start_time = COALESCE(VALUES(mor_start_time), mor_start_time), " +
            "mor_end_time = COALESCE(VALUES(mor_end_time), mor_end_time), " +
            "aft_start_time = COALESCE(VALUES(aft_start_time), aft_start_time), " +
            "aft_end_time = COALESCE(VALUES(aft_end_time), aft_end_time), " +
            "status = VALUES(status), " +
            "remark = COALESCE(VALUES(remark), remark), " +
            "is_deleted = 0")
    int upsert(@Param("item") Attendance item);

    @Select({
            "<script>",
            "<![CDATA[select staff_id as staffId, " +
            "sum(case when status = 1 then 1 else 0 end) as lateTimes, " +
            "sum(case when status = 2 then 1 else 0 end) as leaveEarlyTimes, " +
            "sum(case when status = 3 then 1 else 0 end) as absenteeismTimes, " +
            "sum(case when status = 5 then 1 else 0 end) as timeOffDays " +
            "from att_attendance " +
            "where is_deleted = 0 and attendance_date >= #{start} and attendance_date < #{end} ]]>",
            "and staff_id in ",
            "<foreach collection='staffIds' item='staffId' open='(' separator=',' close=')'>",
            "#{staffId}",
            "</foreach> " +
            "group by staff_id",
            "</script>"
    })
    List<AttendanceMonthSummaryVO> queryMonthSummaryByStaffIds(@Param("start") Date start, @Param("end") Date end,
                                                                @Param("staffIds") Collection<Integer> staffIds);

    /**
     * 查询一批员工的休假日期。是否计入天数由调用方按工作日判定——
     * 法定节假日与周末不扣、补班日要扣，SQL 里无法判断，只能取回日期在 Java 侧用统一口径过滤。
     */
    @Select({
            "<script>",
            "select staff_id as staffId, attendance_date as attendanceDate from att_attendance",
            "where is_deleted = 0 and status = #{status}",
            "and attendance_date &gt;= #{start} and attendance_date &lt; #{end}",
            "and staff_id in",
            "<foreach collection='staffIds' item='staffId' open='(' separator=',' close=')'>",
            "#{staffId}",
            "</foreach>",
            "</script>"
    })
    List<AttendanceLeaveDateVO> queryLeaveDatesByStaffIds(@Param("start") Date start, @Param("end") Date end,
                                                          @Param("status") Integer status,
                                                          @Param("staffIds") Collection<Integer> staffIds);
}
