package com.qiujie.attendance.vo;

import lombok.Data;

import java.sql.Date;

/**
 * 带日期的休假考勤行，用于按工作日折算休假天数。
 *
 * @author qiujie
 */
@Data
public class AttendanceLeaveDateVO {

    private Integer staffId;

    private Date attendanceDate;
}
