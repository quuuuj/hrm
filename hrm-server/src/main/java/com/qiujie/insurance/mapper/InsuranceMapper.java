package com.qiujie.insurance.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.qiujie.insurance.entity.Insurance;
import com.qiujie.insurance.vo.StaffInsuranceVO;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * <p>
 * Mapper 接口
 * </p>
 *
 * @author qiujie
 * @since 2022-03-23
 */
public interface InsuranceMapper extends BaseMapper<Insurance> {

    /** 列表与导出共用的列：员工基本信息 + 参保城市名 + 社保配置 */
    String COLUMNS = "ss.id staff_id,ss.code,ss.name,ss.phone,ss.address,sd.name dept_name," +
            "sc.name city_name," +
            "si.id insurance_id,si.city_id,si.social_base,si.per_social_pay,si.com_injury_rate,si.com_social_pay," +
            "si.social_remark,si.house_base,si.per_house_rate,si.per_house_pay,si.com_house_rate,si.com_house_pay,si.house_remark ";

    /**
     * 员工左连接五险一金：未设置社保的员工同样列出（社保字段为 null），便于管理员补录。
     * 连接条件带 {@code si.is_deleted = 0}，已停缴（逻辑删除）的记录不参与展示与薪资扣款。
     */
    String FROM_STAFF = "from (sys_staff ss left join sys_dept sd on ss.dept_id = sd.id) " +
            "left join soc_insurance si on si.staff_id = ss.id and si.is_deleted = 0 " +
            "left join soc_city sc on sc.id = si.city_id ";

    @Select("select " + COLUMNS + FROM_STAFF +
            "where ss.is_deleted = 0 and ss.name like concat('%',#{name},'%')")
    IPage<StaffInsuranceVO> listStaffInsuranceVO(IPage<StaffInsuranceVO> config, @Param("name") String name);

    @Select("select " + COLUMNS + FROM_STAFF +
            "where ss.is_deleted = 0 and ss.dept_id = #{deptId} and ss.name like concat('%',#{name},'%')")
    IPage<StaffInsuranceVO> listStaffDeptInsuranceVO(IPage<StaffInsuranceVO> config, @Param("name") String name,
                                                     @Param("deptId") Integer deptId);

    @Select("select " + COLUMNS + FROM_STAFF + "where ss.is_deleted = 0")
    List<StaffInsuranceVO> queryStaffInsuranceVO();

    /**
     * 按 staff_id 唯一键幂等写入。
     * <p>
     * 冲突时覆盖全部配置列，并把逻辑删除的行恢复为未删除——与考勤 upsert 的语义一致。
     * 由 {@code uk_insurance_staff} 保证同一员工只有一行，避免列表与查询出现重复数据。
     * </p>
     */
    @Insert("INSERT INTO soc_insurance " +
            "(city_id, staff_id, house_base, per_house_rate, per_house_pay, com_house_rate, com_house_pay, " +
            "social_base, com_social_pay, per_social_pay, com_injury_rate, social_remark, house_remark, is_deleted) " +
            "VALUES (#{item.cityId}, #{item.staffId}, #{item.houseBase}, #{item.perHouseRate}, " +
            "#{item.perHousePay}, #{item.comHouseRate}, #{item.comHousePay}, #{item.socialBase}, " +
            "#{item.comSocialPay}, #{item.perSocialPay}, #{item.comInjuryRate}, #{item.socialRemark}, " +
            "#{item.houseRemark}, 0) " +
            "ON DUPLICATE KEY UPDATE " +
            "city_id = VALUES(city_id), " +
            "house_base = VALUES(house_base), " +
            "per_house_rate = VALUES(per_house_rate), " +
            "per_house_pay = VALUES(per_house_pay), " +
            "com_house_rate = VALUES(com_house_rate), " +
            "com_house_pay = VALUES(com_house_pay), " +
            "social_base = VALUES(social_base), " +
            "com_social_pay = VALUES(com_social_pay), " +
            "per_social_pay = VALUES(per_social_pay), " +
            "com_injury_rate = VALUES(com_injury_rate), " +
            "social_remark = VALUES(social_remark), " +
            "house_remark = VALUES(house_remark), " +
            "is_deleted = 0")
    int upsert(@Param("item") Insurance item);

}
